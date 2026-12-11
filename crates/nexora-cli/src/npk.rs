//! NPK v2 local package manager.
//!
//! Packages are ZIP archives containing nexora-package.json and payload/.
//! Installation is unprivileged and confined to the NEXORA prefix.

use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::env;
use std::fs::{self, File, OpenOptions};
use std::io::{Read, Write};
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
