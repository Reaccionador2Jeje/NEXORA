use reqwest::blocking::Client;
use serde_json::{json, Value};
use std::env;
use std::fs::{self, File};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::thread;
use std::time::Duration;

const CLIENT_ID: &str = "Ov23liJt3CgvQ3U3ITNl";
const REPOSITORY: &str = "Reaccionador2Jeje/NEXORA";
const API: &str = "https://api.github.com";

fn client() -> Result<Client, String> {
    Client::builder()
        .user_agent("NEXORA-NPK/0.1")
        .build()
        .map_err(|error| error.to_string())
}

fn token_path() -> Result<PathBuf, String> {
    let home = env::var_os("HOME")
        .or_else(|| env::var_os("USERPROFILE"))
        .map(PathBuf::from)
        .ok_or("home directory unavailable")?;
    Ok(home.join(".config").join("nexora").join("github-token"))
}

fn load_token() -> Result<String, String> {
    let token = fs::read_to_string(token_path()?)
        .map_err(|_| "not logged in; run npk login first".to_string())?;
    let token = token.trim().to_string();
    if token.is_empty() {
        return Err("saved GitHub token is empty".into());
    }
    Ok(token)
}

fn save_token(token: &str) -> Result<(), String> {
    let path = token_path()?;
    fs::create_dir_all(path.parent().ok_or("invalid token path")?)
        .map_err(|error| error.to_string())?;
    fs::write(&path, token).map_err(|error| error.to_string())?;

    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        fs::set_permissions(&path, fs::Permissions::from_mode(0o600))
            .map_err(|error| error.to_string())?;
    }

    Ok(())
}

pub fn run(args: &[String]) -> Result<(), String> {
    match args.first().map(String::as_str) {
        Some("login") if args.len() == 1 => login(),
        Some("logout") if args.len() == 1 => {
            let path = token_path()?;
            if path.exists() {
                fs::remove_file(path).map_err(|error| error.to_string())?;
            }
            println!("GitHub session removed.");
            Ok(())
        }
        Some("publish") if args.len() == 2 => publish(&args[1]),
        _ => {
            println!(
                "NPK publisher\n  npk login\n  npk logout\n  npk publish <directory|Git-URL>\nPackage directory: nexora-package.json + payload/"
            );
            Ok(())
        }
    }
}

fn login() -> Result<(), String> {
    let http = client()?;
    let response: Value = http
        .post("https://github.com/login/device/code")
        .header("Accept", "application/json")
        .form(&[("client_id", CLIENT_ID), ("scope", "repo")])
        .send()
        .map_err(|error| error.to_string())?
        .error_for_status()
        .map_err(|error| error.to_string())?
        .json()
        .map_err(|error| error.to_string())?;

    let device_code = response["device_code"]
        .as_str()
        .ok_or("GitHub did not return device_code")?;
    let user_code = response["user_code"]
        .as_str()
        .ok_or("GitHub did not return user_code")?;
    let verification_uri = response["verification_uri"]
        .as_str()
        .unwrap_or("https://github.com/login/device");
    let interval = response["interval"].as_u64().unwrap_or(5);
    let expires_in = response["expires_in"].as_u64().unwrap_or(900);

    println!(
        "Open: {verification_uri}\nEnter code: {user_code}\nWaiting for GitHub authorization..."
    );

    let mut elapsed = 0;
    while elapsed < expires_in {
        thread::sleep(Duration::from_secs(interval));
        elapsed += interval;

        let result: Value = http
            .post("https://github.com/login/oauth/access_token")
            .header("Accept", "application/json")
            .form(&[
                ("client_id", CLIENT_ID),
                ("device_code", device_code),
                (
                    "grant_type",
                    "urn:ietf:params:oauth:grant-type:device_code",
                ),
            ])
            .send()
            .map_err(|error| error.to_string())?
            .json()
            .map_err(|error| error.to_string())?;

        if let Some(token) = result["access_token"].as_str() {
            save_token(token)?;
            println!("GitHub connected; token saved locally.");
            return Ok(());
        }

        match result["error"].as_str().unwrap_or("") {
            "authorization_pending" => continue,
            "slow_down" => thread::sleep(Duration::from_secs(5)),
            "expired_token" => {
                return Err("device code expired; run npk login again".into());
            }
            "access_denied" => return Err("GitHub authorization denied".into()),
            other => return Err(format!("GitHub OAuth error: {other}")),
        }
    }

    Err("device code expired; run npk login again".into())
}

fn publish(source: &str) -> Result<(), String> {
    let from_git = source.starts_with("https://") || source.starts_with("http://");
    let temporary_directory =
        env::temp_dir().join(format!("nexora-npk-{}", std::process::id()));

    let root = if from_git {
        if temporary_directory.exists() {
            fs::remove_dir_all(&temporary_directory).map_err(|error| error.to_string())?;
        }

        let status = Command::new("git")
            .args([
                "clone",
                "--depth",
                "1",
                source,
                temporary_directory
                    .to_str()
                    .ok_or("invalid temporary path")?,
            ])
            .status()
            .map_err(|error| format!("Git is required for repository publishing: {error}"))?;

        if !status.success() {
            return Err("git clone failed".into());
        }
        temporary_directory.clone()
    } else {
        PathBuf::from(source)
    };

    let manifest_path = root.join("nexora-package.json");
    let manifest: Value = serde_json::from_slice(
        &fs::read(&manifest_path)
            .map_err(|error| format!("cannot read package manifest: {error}"))?,
    )
    .map_err(|error| format!("invalid manifest: {error}"))?;

    let name = manifest["name"]
        .as_str()
        .ok_or("manifest.name is required")?;
    let version = manifest["version"]
        .as_str()
        .ok_or("manifest.version is required")?;
    let description = manifest["description"]
        .as_str()
        .ok_or("manifest.description is required")?;

    if manifest["type"].as_str().unwrap_or("data") != "data" {
        return Err("NPK v1 only accepts data packages".into());
    }

    if name.is_empty()
        || name.len() > 64
        || !name
            .bytes()
            .all(|byte| byte.is_ascii_lowercase() || byte.is_ascii_digit() || b"+.-".contains(&byte))
        || !version.contains('.')
        || description.trim().is_empty()
        || description.len() > 500
    {
        return Err("invalid package name, version, or description".into());
    }

    if !root.join("payload").is_dir() {
        return Err("package directory must contain payload/".into());
    }

    let archive = env::temp_dir().join(format!("{name}-{version}.npk"));
    create_archive(&root, &archive)?;
    let bytes = fs::read(&archive).map_err(|error| error.to_string())?;

    if bytes.is_empty() || bytes.len() > 64 * 1024 * 1024 {
        return Err("NPK archive must be <=64 MiB".into());
    }

    let token = load_token()?;
    let http = client()?;
    let repository_path = format!("npk-repository/packages/{name}/{version}/{name}.npk");
    let upload_url = format!("{API}/repos/{REPOSITORY}/contents/{repository_path}");

    let response = http
        .put(upload_url)
        .bearer_auth(&token)
        .header("Accept", "application/vnd.github+json")
        .json(&json!({
            "message": format!("Add NPK package {name} {version}"),
            "content": base64_encode(&bytes),
            "branch": "main"
        }))
        .send()
        .map_err(|error| error.to_string())?;

    if !response.status().is_success() {
        return Err(format!(
            "GitHub upload failed ({}): {}",
            response.status(),
            response.text().unwrap_or_default()
        ));
    }

    println!("Uploaded {name} {version}: {repository_path}");
    println!("GitHub Actions will publish it to Tigris automatically after the commit.");

    let _ = fs::remove_file(archive);
    if from_git {
        let _ = fs::remove_dir_all(root);
    }
    Ok(())
}

fn create_archive(root: &Path, output: &Path) -> Result<(), String> {
    let file = File::create(output).map_err(|error| error.to_string())?;
    let mut archive = zip::ZipWriter::new(file);
    let options = zip::write::SimpleFileOptions::default()
        .compression_method(zip::CompressionMethod::Deflated);

    archive
        .start_file("nexora-package.json", options)
        .map_err(|error| error.to_string())?;
    archive
        .write_all(
            &fs::read(root.join("nexora-package.json"))
                .map_err(|error| error.to_string())?,
        )
        .map_err(|error| error.to_string())?;

    add_directory(&mut archive, &root.join("payload"), "payload", options)?;
    archive.finish().map_err(|error| error.to_string())?;
    Ok(())
}

fn add_directory(
    archive: &mut zip::ZipWriter<File>,
    directory: &Path,
    prefix: &str,
    options: zip::write::SimpleFileOptions,
) -> Result<(), String> {
    for entry in fs::read_dir(directory).map_err(|error| error.to_string())? {
        let entry = entry.map_err(|error| error.to_string())?;
        let path = entry.path();
        let name = format!("{prefix}/{}", entry.file_name().to_string_lossy());

        if path.is_dir() {
            archive
                .add_directory(format!("{name}/"), options)
                .map_err(|error| error.to_string())?;
            add_directory(archive, &path, &name, options)?;
        } else if path.is_file() {
            archive
                .start_file(name, options)
                .map_err(|error| error.to_string())?;
            archive
                .write_all(&fs::read(path).map_err(|error| error.to_string())?)
                .map_err(|error| error.to_string())?;
        }
    }
    Ok(())
}

fn base64_encode(bytes: &[u8]) -> String {
    const TABLE: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut output = String::new();

    for chunk in bytes.chunks(3) {
        let first = chunk[0] as u32;
        let second = if chunk.len() > 1 {
            chunk[1] as u32
        } else {
            0
        };
        let third = if chunk.len() > 2 {
            chunk[2] as u32
        } else {
            0
        };
        let value = (first << 16) | (second << 8) | third;

        output.push(TABLE[((value >> 18) & 63) as usize] as char);
        output.push(TABLE[((value >> 12) & 63) as usize] as char);
        output.push(if chunk.len() > 1 {
            TABLE[((value >> 6) & 63) as usize] as char
        } else {
            '='
        });
        output.push(if chunk.len() > 2 {
            TABLE[(value & 63) as usize] as char
        } else {
            '='
        });
    }

    output
}
