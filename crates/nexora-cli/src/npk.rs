//! NPK v2 local package manager.
//!
//! Packages are ZIP archives containing nexora-package.json and payload/.
//! Installation is unprivileged and confined to the NEXORA prefix.

use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::env;
use std::fs::{self, File, OpenOptions};
use std::io::{Read, Write};
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, ZipWriter};
use std::path::{Component, Path, PathBuf};
use zip::ZipArchive;

const MAX_ARCHIVE_BYTES: u64 = 64 * 1024 * 1024;
const MAX_EXPANDED_BYTES: u64 = 256 * 1024 * 1024;
const MAX_ENTRIES: usize = 2048;
const MANIFEST: &str = "nexora-package.json";

#[derive(Debug, Clone, Serialize, Deserialize)]
#[rustfmt::skip]
pub struct PackageManifest {
    pub schema_version: u32,
    pub name: String,
    pub version: String,
    pub description: String,
    #[serde(default = "default_package_type")]
    pub package_type: String,
    #[serde(default = "default_target")]
    pub target: String,
    #[serde(default)]
    pub executables: Vec<String>,
}

#[rustfmt::skip]
fn default_package_type() -> String { "program".to_string() }
#[rustfmt::skip]
fn default_target() -> String { "any".to_string() }

#[derive(Debug, Clone, Serialize, Deserialize)]
#[rustfmt::skip]
struct InstalledPackage {
    manifest: PackageManifest,
    files: Vec<String>,
    installed_at: String,
}

#[derive(Debug, Default, Serialize, Deserialize)]
#[rustfmt::skip]
struct Registry {
    schema_version: u32,
    packages: BTreeMap<String, InstalledPackage>,
}

#[rustfmt::skip]
fn prefix() -> PathBuf {
    if let Some(path) = env::var_os("NEXORA_PREFIX") {
        return PathBuf::from(path);
    }
    if let Some(path) = env::var_os("NEXORA_HOME") {
        return PathBuf::from(path).join("prefix");
    }
    #[cfg(windows)]
    {
        env::var_os("LOCALAPPDATA")
            .map(PathBuf::from)
            .unwrap_or_else(env::temp_dir)
            .join("NEXORA")
            .join("prefix")
    }
    #[cfg(not(windows))]
    {
        env::var_os("HOME")
            .map(PathBuf::from)
            .unwrap_or_else(env::temp_dir)
            .join(".local")
            .join("share")
            .join("nexora")
            .join("prefix")
    }
}

#[rustfmt::skip]
fn registry_path() -> PathBuf { prefix().join("var/lib/npk/installed.json") }

#[rustfmt::skip]
fn load_registry() -> Result<Registry, String> {
    let path = registry_path();
    if !path.exists() {
        return Ok(Registry { schema_version: 2, packages: BTreeMap::new() });
    }
    let bytes = fs::read(&path).map_err(|e| format!("cannot read package registry: {e}"))?;
    serde_json::from_slice(&bytes).map_err(|e| format!("invalid package registry: {e}"))
}

#[rustfmt::skip]
fn save_registry(registry: &Registry) -> Result<(), String> {
    let path = registry_path();
    let parent = path.parent().ok_or("invalid registry path")?;
    fs::create_dir_all(parent).map_err(|e| format!("cannot create registry: {e}"))?;
    let temp = parent.join("installed.json.tmp");
    let bytes = serde_json::to_vec_pretty(registry).map_err(|e| e.to_string())?;
    fs::write(&temp, bytes).map_err(|e| format!("cannot write registry: {e}"))?;
    fs::rename(&temp, &path).map_err(|e| format!("cannot update registry: {e}"))
}

#[rustfmt::skip]
fn target_matches(target: &str) -> bool {
    match target {
        "any" => true,
        "linux-x86_64" => env::consts::OS == "linux" && env::consts::ARCH == "x86_64",
        "linux-aarch64" => env::consts::OS == "linux" && env::consts::ARCH == "aarch64",
        "android-aarch64" => env::consts::OS == "android" && env::consts::ARCH == "aarch64",
        // WASI packages require the NEXORA WASM runtime, which is not wired in yet.
        "wasm32-wasip1" => false,
        _ => false,
    }
}

#[rustfmt::skip]
fn valid_name(name: &str) -> bool {
    !name.is_empty() && name.len() <= 64 &&
        name.bytes().all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'-' || b == b'_' || b == b'.') &&
        name.as_bytes()[0].is_ascii_alphanumeric()
}

#[rustfmt::skip]
fn safe_relative(path: &str) -> Result<PathBuf, String> {
    let p = Path::new(path);
    if p.as_os_str().is_empty() || p.is_absolute() ||
        p.components().any(|c| !matches!(c, Component::Normal(_))) {
        return Err(format!("unsafe package path: {path}"));
    }
    Ok(p.to_path_buf())
}

#[rustfmt::skip]
fn parse_package(path: &Path) -> Result<(PackageManifest, Vec<(PathBuf, Vec<u8>, u32)>), String> {
    let metadata = fs::metadata(path).map_err(|e| format!("cannot inspect {}: {e}", path.display()))?;
    if metadata.len() > MAX_ARCHIVE_BYTES {
        return Err("NPK archive exceeds the 64 MiB limit".to_string());
    }
    let file = File::open(path).map_err(|e| format!("cannot open {}: {e}", path.display()))?;
    let mut archive = ZipArchive::new(file).map_err(|e| format!("invalid NPK ZIP archive: {e}"))?;
    if archive.len() > MAX_ENTRIES {
        return Err("NPK archive contains too many entries".to_string());
    }

    let mut manifest: Option<PackageManifest> = None;
    let mut payload = Vec::new();
    let mut expanded = 0u64;

    for i in 0..archive.len() {
        let mut entry = archive.by_index(i).map_err(|e| e.to_string())?;
        if entry.is_dir() { continue; }
        let name = entry.name().to_string();
        if name == MANIFEST {
            if manifest.is_some() { return Err("duplicate package manifest".to_string()); }
            let mut bytes = Vec::new();
            entry.take(1024 * 1024).read_to_end(&mut bytes).map_err(|e| e.to_string())?;
            manifest = Some(serde_json::from_slice(&bytes).map_err(|e| format!("invalid package manifest: {e}"))?);
            continue;
        }
        let relative = name.strip_prefix("payload/").ok_or_else(|| format!("unexpected archive entry: {name}"))?;
        let relative = safe_relative(relative)?;
        let mode = entry.unix_mode().unwrap_or(0o644);
        if mode & 0o170000 == 0o120000 {
            return Err(format!("symbolic links are not allowed in NPK packages: {name}"));
        }
        expanded = expanded.saturating_add(entry.size());
        if expanded > MAX_EXPANDED_BYTES {
            return Err("expanded NPK payload exceeds 256 MiB".to_string());
        }
        let mut bytes = Vec::with_capacity(entry.size().min(8 * 1024 * 1024) as usize);
        entry.take(MAX_EXPANDED_BYTES + 1).read_to_end(&mut bytes).map_err(|e| e.to_string())?;
        payload.push((relative, bytes, mode));
    }

    let manifest = manifest.ok_or_else(|| format!("missing {MANIFEST}"))?;
    if manifest.schema_version != 2 { return Err("only NPK schema_version 2 is supported by this installer".to_string()); }
    if !valid_name(&manifest.name) { return Err("invalid package name".to_string()); }
    if manifest.version.trim().is_empty() || manifest.version.len() > 64 { return Err("invalid package version".to_string()); }
    if manifest.description.trim().is_empty() { return Err("package description is required".to_string()); }
    if !matches!(manifest.package_type.as_str(), "program" | "library" | "data") {
        return Err("package_type must be program, library, or data".to_string());
    }
    if !matches!(manifest.target.as_str(), "any" | "linux-x86_64" | "linux-aarch64" | "android-aarch64" | "wasm32-wasip1") {
        return Err(format!("unsupported package target: {}", manifest.target));
    }
    if !target_matches(&manifest.target) {
        return Err(format!("package target '{}' does not match this runtime ({}/{})", manifest.target, env::consts::OS, env::consts::ARCH));
    }
    for executable in &manifest.executables {
        let executable = safe_relative(executable)?;
        if !payload.iter().any(|(path, _, _)| *path == executable) {
            return Err(format!("declared executable is missing from payload: {}", executable.display()));
        }
    }
    if manifest.package_type == "program" && manifest.executables.is_empty() {
        return Err("program packages must declare at least one executable".to_string());
    }
    if manifest.package_type != "program" && !manifest.executables.is_empty() {
        return Err("only program packages may declare executables".to_string());
    }
    Ok((manifest, payload))
}

#[rustfmt::skip]
pub fn run(args: &[String]) -> Result<(), String> {
    let Some(command) = args.first().map(String::as_str) else {
        print_help();
        return Ok(());
    };
    match command {
        "help" | "--help" | "-h" => print_help(),
        "root" => println!("{}", prefix().display()),
        "list" | "ls" => list_packages()?,
        "info" => {
            let name = required(args, 1, "npk info <name>")?;
            info(name)?;
        }
        "install" | "add" => {
            let file = required(args, 1, "npk install <package.npk>")?;
            install(Path::new(file))?;
        }
        "remove" | "uninstall" => {
            let name = required(args, 1, "npk remove <name>")?;
            remove(name)?;
        }
        "files" => {
            let name = required(args, 1, "npk files <name>")?;
            files(name)?;
        }
        "pack" => {
            let directory = required(args, 1, "npk pack <package-directory> [output.npk]")?;
            let output = args.get(2).map(PathBuf::from);
            pack(Path::new(directory), output.as_deref())?;
        }
        "verify" => {
            let file = required(args, 1, "npk verify <package.npk>")?;
            let (manifest, payload) = parse_package(Path::new(file))?;
            println!("NPK v2 package is structurally valid");
            println!("{} {} — {}", manifest.name, manifest.version, manifest.description);
            println!("Payload files: {}", payload.len());
            println!("Target: {}", manifest.target);
        }
        "search" => {
            println!("Local package search is ready; remote repository sync is the next NPK milestone.");
            if let Some(term) = args.get(1) { println!("Query: {term}"); }
        }
        "update" | "upgrade" => {
            println!("Repository metadata sync is not enabled yet. No packages were changed.");
        }
        _ => return Err(format!("unknown npk command: {command}\nRun 'npk help'.")),
    }
    Ok(())
}

#[rustfmt::skip]
fn required<'a>(args: &'a [String], index: usize, usage: &str) -> Result<&'a str, String> {
    args.get(index).map(String::as_str).ok_or_else(|| format!("usage: {usage}"))
}

#[rustfmt::skip]
fn collect_package_files(
    directory: &Path,
    current: &Path,
    files: &mut Vec<(PathBuf, PathBuf, u32)>,
    total: &mut u64,
) -> Result<(), String> {
    let entries = fs::read_dir(current)
        .map_err(|e| format!("cannot read {}: {e}", current.display()))?;
    let mut paths = entries
        .map(|entry| entry.map(|e| e.path()).map_err(|e| e.to_string()))
        .collect::<Result<Vec<_>, _>>()?;
    paths.sort();

    for path in paths {
        let metadata = fs::symlink_metadata(&path)
            .map_err(|e| format!("cannot inspect {}: {e}", path.display()))?;
        if metadata.file_type().is_symlink() {
            return Err(format!("symbolic links are not allowed: {}", path.display()));
        }
        if metadata.is_dir() {
            collect_package_files(directory, &path, files, total)?;
            continue;
        }
        if !metadata.is_file() {
            return Err(format!("unsupported filesystem entry: {}", path.display()));
        }

        let relative = path.strip_prefix(directory)
            .map_err(|_| "package file escaped its payload directory".to_string())?;
        let relative_text = relative.to_string_lossy().replace('\\', "/");
        safe_relative(&relative_text)?;
        *total = total.saturating_add(metadata.len());
        if *total > MAX_EXPANDED_BYTES {
            return Err("package payload exceeds the 256 MiB limit".to_string());
        }
        #[cfg(unix)]
        let mode = {
            use std::os::unix::fs::PermissionsExt;
            metadata.permissions().mode() & 0o777
        };
        #[cfg(not(unix))]
        let mode = 0o644;
        files.push((relative.to_path_buf(), path, mode));
        if files.len() > MAX_ENTRIES - 1 {
            return Err("package contains too many files".to_string());
        }
    }
    Ok(())
}

#[rustfmt::skip]
fn pack(directory: &Path, requested_output: Option<&Path>) -> Result<(), String> {
    let root = directory.canonicalize()
        .map_err(|e| format!("cannot open package directory {}: {e}", directory.display()))?;
    if !root.is_dir() {
        return Err("package source must be a directory".to_string());
    }
    let manifest_path = root.join(MANIFEST);
    let manifest_bytes = fs::read(&manifest_path)
        .map_err(|e| format!("cannot read {MANIFEST}: {e}"))?;
    if manifest_bytes.len() > 1024 * 1024 {
        return Err("package manifest exceeds the 1 MiB limit".to_string());
    }
    let manifest: PackageManifest = serde_json::from_slice(&manifest_bytes)
        .map_err(|e| format!("invalid package manifest: {e}"))?;
    if manifest.schema_version != 2 { return Err("pack only supports NPK schema_version 2".to_string()); }
    if !valid_name(&manifest.name) { return Err("invalid package name".to_string()); }
    if manifest.version.trim().is_empty() || manifest.version.len() > 64 { return Err("invalid package version".to_string()); }
    if manifest.description.trim().is_empty() { return Err("package description is required".to_string()); }
    if !matches!(manifest.package_type.as_str(), "program" | "library" | "data") {
        return Err("package_type must be program, library, or data".to_string());
    }
    if !matches!(manifest.target.as_str(), "any" | "linux-x86_64" | "linux-aarch64" | "android-aarch64" | "wasm32-wasip1") {
        return Err(format!("unsupported package target: {}", manifest.target));
    }

    let payload_root = root.join("payload");
    if !payload_root.is_dir() {
        return Err("package directory must contain a payload/ directory".to_string());
    }
    let mut files = Vec::new();
    let mut total = 0u64;
    collect_package_files(&payload_root, &payload_root, &mut files, &mut total)?;
    let relative_files = files.iter().map(|(relative, _, _)| relative.clone()).collect::<Vec<_>>();
    for executable in &manifest.executables {
        let safe = safe_relative(executable)?;
        if !relative_files.contains(&safe) {
            return Err(format!("declared executable is missing: {}", safe.display()));
        }
        let item = files.iter_mut().find(|(p, _, _)| *p == safe).expect("checked above");
        item.2 |= 0o111;
    }
    if manifest.package_type == "program" && manifest.executables.is_empty() {
        return Err("program packages must declare at least one executable".to_string());
    }
    if manifest.package_type != "program" && !manifest.executables.is_empty() {
        return Err("only program packages may declare executables".to_string());
    }

    let output = requested_output.map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from(format!("{}-{}.npk", manifest.name, manifest.version)));
    if output.extension().and_then(|ext| ext.to_str()) != Some("npk") {
        return Err("output filename must end in .npk".to_string());
    }
    let output_absolute = if output.is_absolute() {
        output.clone()
    } else {
        env::current_dir().map_err(|e| e.to_string())?.join(&output)
    };
    if output_absolute.starts_with(&root) {
        return Err("output archive cannot be created inside the source package directory".to_string());
    }
    if let Some(parent) = output_absolute.parent() {
        fs::create_dir_all(parent)
            .map_err(|e| format!("cannot create output directory {}: {e}", parent.display()))?;
    }

    let temporary = output_absolute.with_extension("npk.tmp");
    let file = File::create(&temporary)
        .map_err(|e| format!("cannot create {}: {e}", temporary.display()))?;
    let mut writer = ZipWriter::new(file);
    let options = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);
    writer.start_file(MANIFEST, options)
        .map_err(|e| format!("cannot write package manifest: {e}"))?;
    writer.write_all(&manifest_bytes)
        .map_err(|e| format!("cannot write package manifest: {e}"))?;

    for (relative, source, mode) in &files {
        let archive_path = format!("payload/{}", relative.to_string_lossy().replace('\\', "/"));
        let options = SimpleFileOptions::default()
            .compression_method(CompressionMethod::Deflated)
            .unix_permissions(*mode);
        writer.start_file(&archive_path, options)
            .map_err(|e| format!("cannot add {archive_path}: {e}"))?;
        let bytes = fs::read(source)
            .map_err(|e| format!("cannot read {}: {e}", source.display()))?;
        writer.write_all(&bytes)
            .map_err(|e| format!("cannot write {archive_path}: {e}"))?;
    }
    let file = writer.finish().map_err(|e| format!("cannot finish NPK archive: {e}"))?;
    file.sync_all().map_err(|e| format!("cannot flush NPK archive: {e}"))?;
    let size = fs::metadata(&temporary).map_err(|e| e.to_string())?.len();
    if size > MAX_ARCHIVE_BYTES {
        let _ = fs::remove_file(&temporary);
        return Err("built NPK archive exceeds the 64 MiB limit".to_string());
    }
    fs::rename(&temporary, &output_absolute)
        .map_err(|e| format!("cannot finalize {}: {e}", output_absolute.display()))?;

    println!("Built {} {} ({})", manifest.name, manifest.version, output_absolute.display());
    println!("Files: {} | Payload: {} bytes | Target: {}", files.len(), total, manifest.target);
    Ok(())
}

#[rustfmt::skip]
fn install(path: &Path) -> Result<(), String> {
    let (manifest, payload) = parse_package(path)?;
    let mut registry = load_registry()?;
    if registry.packages.contains_key(&manifest.name) {
        return Err(format!("{} is already installed; remove it before replacing its version", manifest.name));
    }
    let root = prefix();
    let mut destinations = Vec::new();
    for (relative, _, _) in &payload {
        let destination = root.join(relative);
        if destination.exists() {
            return Err(format!("file conflict: {} already exists in the NEXORA prefix", destination.display()));
        }
        destinations.push((relative.clone(), destination));
    }

    let mut written = Vec::new();
    for ((relative, bytes, mode), (_, destination)) in payload.iter().zip(destinations.iter()) {
        if let Some(parent) = destination.parent() {
            fs::create_dir_all(parent).map_err(|e| format!("cannot create {}: {e}", parent.display()))?;
        }
        if let Err(error) = OpenOptions::new().write(true).create_new(true).open(destination)
            .and_then(|mut file| file.write_all(bytes)) {
            for path in &written { let _ = fs::remove_file(path); }
            return Err(format!("cannot install {}: {error}", destination.display()));
        }
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            if mode & 0o111 != 0 {
                let _ = fs::set_permissions(destination, fs::Permissions::from_mode(mode & 0o777));
            }
        }
        written.push(destination.clone());
        let _ = relative;
    }

    let executable_paths = manifest.executables.iter().map(|p| p.clone()).collect::<Vec<_>>();
    registry.packages.insert(manifest.name.clone(), InstalledPackage {
        manifest: manifest.clone(),
        files: payload.iter().map(|(p, _, _)| p.to_string_lossy().to_string()).collect(),
        installed_at: format!("{:?}", std::time::SystemTime::now()),
    });
    if let Err(error) = save_registry(&registry) {
        for path in &written { let _ = fs::remove_file(path); }
        return Err(error);
    }

    println!("Installed {} {}", manifest.name, manifest.version);
    for executable in executable_paths {
        let path = root.join(executable);
        println!("  executable: {}", path.display());
    }
    println!("NEXORA prefix: {}", root.display());
    Ok(())
}

#[rustfmt::skip]
fn list_packages() -> Result<(), String> {
    let registry = load_registry()?;
    if registry.packages.is_empty() {
        println!("No packages installed.");
        return Ok(());
    }
    for (name, package) in registry.packages {
        println!("{name} {} — {}", package.manifest.version, package.manifest.description);
    }
    Ok(())
}

#[rustfmt::skip]
fn info(name: &str) -> Result<(), String> {
    let registry = load_registry()?;
    let package = registry.packages.get(name).ok_or_else(|| format!("package not installed: {name}"))?;
    println!("Name: {}", package.manifest.name);
    println!("Version: {}", package.manifest.version);
    println!("Description: {}", package.manifest.description);
    println!("Type: {}", package.manifest.package_type);
    println!("Target: {}", package.manifest.target);
    println!("Files: {}", package.files.len());
    for executable in &package.manifest.executables { println!("Executable: {executable}"); }
    Ok(())
}

#[rustfmt::skip]
fn files(name: &str) -> Result<(), String> {
    let registry = load_registry()?;
    let package = registry.packages.get(name).ok_or_else(|| format!("package not installed: {name}"))?;
    for file in &package.files { println!("{file}"); }
    Ok(())
}

#[rustfmt::skip]
fn remove(name: &str) -> Result<(), String> {
    let mut registry = load_registry()?;
    let package = registry.packages.remove(name).ok_or_else(|| format!("package not installed: {name}"))?;
    let root = prefix();
    for file in &package.files {
        let relative = safe_relative(file)?;
        let path = root.join(relative);
        if path.is_file() { fs::remove_file(&path).map_err(|e| format!("cannot remove {}: {e}", path.display()))?; }
    }
    save_registry(&registry)?;
    println!("Removed {name}");
    Ok(())
}

#[rustfmt::skip]
pub fn find_installed_command(name: &str) -> Option<PathBuf> {
    if name.contains('/') || name.contains('\\') { return None; }
    let registry = load_registry().ok()?;
    for package in registry.packages.values() {
        for executable in &package.manifest.executables {
            if Path::new(executable).file_name().and_then(|s| s.to_str()) == Some(name) {
                let candidate = prefix().join(executable);
                if candidate.is_file() { return Some(candidate); }
            }
        }
    }
    None
}

#[rustfmt::skip]
fn print_help() {
    println!("NPK — NEXORA Package Manager");
    println!("Usage: npk <command>");
    println!();
    println!("  npk pack <dir> [file]   Build an NPK v2 archive from a package directory");
    println!("  npk install <file.npk>  Install a local NPK v2 package");
    println!("  npk verify <file.npk>   Validate a package without installing");
    println!("  npk remove <name>       Uninstall a package");
    println!("  npk list                List installed packages");
    println!("  npk info <name>         Show package information");
    println!("  npk files <name>        List files owned by a package");
    println!("  npk search <term>       Search package metadata");
    println!("  npk update              Refresh repository metadata (coming next)");
    println!("  npk upgrade             Upgrade installed packages (coming next)");
    println!("  npk root                Show the NEXORA installation prefix");
}


#[cfg(test)]
mod tests {
    use super::*;
    use std::time::{SystemTime, UNIX_EPOCH};

    fn temporary_directory(label: &str) -> PathBuf {
        let nonce = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let path =
            env::temp_dir().join(format!("nexora-npk-{label}-{}-{nonce}", std::process::id()));
        fs::create_dir_all(&path).unwrap();
        path
    }

    #[test]
    fn validates_package_names_and_paths() {
        assert!(valid_name("hello-nexora"));
        assert!(!valid_name("../hello"));
        assert!(!valid_name("Hello"));
        assert!(safe_relative("usr/local/bin/hello").is_ok());
        assert!(safe_relative("../outside").is_err());
        assert!(safe_relative("/etc/passwd").is_err());
    }

    #[test]
    fn builds_and_parses_a_package_archive() {
        let root = temporary_directory("pack");
        let package = root.join("hello");
        let payload = package.join("payload/usr/local/bin");
        fs::create_dir_all(&payload).unwrap();
        fs::write(
            package.join(MANIFEST),
            br#"{
                "schema_version": 2,
                "name": "hello-nexora",
                "version": "1.0.0",
                "description": "NEXORA package builder smoke test",
                "package_type": "program",
                "target": "any",
                "executables": ["usr/local/bin/hello-nexora"]
            }"#,
        )
        .unwrap();
        fs::write(
            payload.join("hello-nexora"),
            "#!/bin/sh\necho Hello from NEXORA\n",
        )
        .unwrap();

        let output = root.join("hello-nexora-1.0.0.npk");
        pack(&package, Some(&output)).unwrap();
        let (manifest, files) = parse_package(&output).unwrap();
        assert_eq!(manifest.name, "hello-nexora");
        assert_eq!(manifest.executables, vec!["usr/local/bin/hello-nexora"]);
        assert_eq!(files.len(), 1);
        assert_ne!(files[0].2 & 0o111, 0);

        let _ = fs::remove_dir_all(root);
    }
}
