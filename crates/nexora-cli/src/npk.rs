use reqwest::blocking::Client;
use serde_json::{json, Value};
use std::{env, fs::{self, File}, io::{Read, Write}, path::{Path, PathBuf}, process::Command, thread, time::Duration};

const CLIENT_ID: &str = "Ov23liJt3CgvQ3U3ITNl";
const REPOSITORY: &str = "Reaccionador2Jeje/NEXORA";
const API: &str = "https://api.github.com";

fn client() -> Result<Client, String> { Client::builder().user_agent("NEXORA-NPK/0.1").build().map_err(|e| e.to_string()) }
fn token_path() -> Result<PathBuf, String> {
    let home = env::var_os("HOME").or_else(|| env::var_os("USERPROFILE")).map(PathBuf::from).ok_or("home directory unavailable")?;
    Ok(home.join(".config").join("nexora").join("github-token"))
}
fn load_token() -> Result<String, String> {
    let token = fs::read_to_string(token_path()?).map_err(|_| "not logged in; run npk login first".to_string())?;
    let token = token.trim().to_string();
    if token.is_empty() { return Err("saved GitHub token is empty".into()); }
    Ok(token)
}
fn save_token(token: &str) -> Result<(), String> {
    let path = token_path()?;
    fs::create_dir_all(path.parent().ok_or("invalid token path")?).map_err(|e| e.to_string())?;
    fs::write(&path, token).map_err(|e| e.to_string())?;
    #[cfg(unix)] { use std::os::unix::fs::PermissionsExt; fs::set_permissions(&path, fs::Permissions::from_mode(0o600)).map_err(|e| e.to_string())?; }
    Ok(())
}
pub fn run(args: &[String]) -> Result<(), String> {
    match args.first().map(String::as_str) {
        Some("login") if args.len() == 1 => login(),
        Some("logout") if args.len() == 1 => { let p=token_path()?; if p.exists(){fs::remove_file(p).map_err(|e|e.to_string())?;} println!("GitHub session removed."); Ok(()) },
        Some("publish") if args.len() == 2 => publish(&args[1]),
        _ => { println!("NPK publisher\n  npk login\n  npk logout\n  npk publish <directory|Git-URL>\nPackage directory: nexora-package.json + payload/"); Ok(()) }
    }
}
fn login() -> Result<(), String> {
    let http=client()?;
    let r:Value=http.post("https://github.com/login/device/code").header("Accept","application/json").form(&[("client_id",CLIENT_ID),("scope","repo,workflow")]).send().map_err(|e|e.to_string())?.error_for_status().map_err(|e|e.to_string())?.json().map_err(|e|e.to_string())?;
    let device=r["device_code"].as_str().ok_or("GitHub did not return device_code")?;
    let code=r["user_code"].as_str().ok_or("GitHub did not return user_code")?;
    let uri=r["verification_uri"].as_str().unwrap_or("https://github.com/login/device");
    let interval=r["interval"].as_u64().unwrap_or(5); let expires=r["expires_in"].as_u64().unwrap_or(900);
    println!("Open: {uri}\nEnter code: {code}\nWaiting for GitHub authorization...");
    let mut elapsed=0;
    while elapsed<expires {
        thread::sleep(Duration::from_secs(interval)); elapsed+=interval;
        let v:Value=http.post("https://github.com/login/oauth/access_token").header("Accept","application/json")
            .form(&[("client_id",CLIENT_ID),("device_code",device),("grant_type","urn:ietf:params:oauth:grant-type:device_code")])
            .send().map_err(|e|e.to_string())?.json().map_err(|e|e.to_string())?;
        if let Some(token)=v["access_token"].as_str(){save_token(token)?;println!("GitHub connected; token saved locally.");return Ok(());}
        match v["error"].as_str().unwrap_or("") {
            "authorization_pending"=>continue, "slow_down"=>thread::sleep(Duration::from_secs(5)),
            "expired_token"=>return Err("device code expired; run npk login again".into()),
            "access_denied"=>return Err("GitHub authorization denied".into()),
            other=>return Err(format!("GitHub OAuth error: {other}")),
        }
    }
    Err("device code expired; run npk login again".into())
}
fn publish(source:&str)->Result<(),String>{
    let from_git=source.starts_with("https://")||source.starts_with("http://");
    let temp=env::temp_dir().join(format!("nexora-npk-{}",std::process::id()));
    let root=if from_git {
        if temp.exists(){fs::remove_dir_all(&temp).map_err(|e|e.to_string())?;}
        let status=Command::new("git").args(["clone","--depth","1",source,temp.to_str().ok_or("invalid temp path")?]).status().map_err(|e|format!("Git is required for repository publishing: {e}"))?;
        if !status.success(){return Err("git clone failed".into());} temp.clone()
    } else {PathBuf::from(source)};
    let manifest:Value=serde_json::from_slice(&fs::read(root.join("nexora-package.json")).map_err(|e|format!("cannot read package manifest: {e}"))?).map_err(|e|format!("invalid manifest: {e}"))?;
    let name=manifest["name"].as_str().ok_or("manifest.name is required")?;
    let version=manifest["version"].as_str().ok_or("manifest.version is required")?;
    let desc=manifest["description"].as_str().ok_or("manifest.description is required")?;
    if manifest["type"].as_str().unwrap_or("data")!="data"{return Err("NPK v1 only accepts data packages".into());}
    if name.is_empty()||name.len()>64||!name.bytes().all(|c|c.is_ascii_lowercase()||c.is_ascii_digit()||b"+.-".contains(&c))||!version.contains('.')||desc.trim().is_empty()||desc.len()>500{return Err("invalid package name, version, or description".into());}
    if !root.join("payload").is_dir(){return Err("package directory must contain payload/".into());}
    let archive=env::temp_dir().join(format!("{name}-{version}.npk")); create_archive(&root,&archive)?;
    let bytes=fs::read(&archive).map_err(|e|e.to_string())?; if bytes.is_empty()||bytes.len()>64*1024*1024{return Err("NPK archive must be <=64 MiB".into());}
    let token=load_token()?; let http=client()?;
    let path=format!("npk-repository/packages/{name}/{version}/{name}.npk");
    let url=format!("{API}/repos/{REPOSITORY}/contents/{path}");
    let response=http.put(url).bearer_auth(&token).header("Accept","application/vnd.github+json")
        .json(&json!({"message":format!("Add NPK package {name} {version}"),"content":base64_encode(&bytes),"branch":"main"}))
        .send().map_err(|e|e.to_string())?;
    if !response.status().is_success(){return Err(format!("GitHub upload failed ({}): {}",response.status(),response.text().unwrap_or_default()));}
    let dispatch=format!("{API}/repos/{REPOSITORY}/actions/workflows/npk-tigris-publish.yml/dispatches");
    let result=http.post(dispatch).bearer_auth(&token).header("Accept","application/vnd.github+json")
        .json(&json!({"ref":"main","inputs":{"package_path":path}})).send().map_err(|e|e.to_string())?;
    if result.status().as_u16()!=204{return Err(format!("Upload committed, but workflow dispatch failed ({}): {}",result.status(),result.text().unwrap_or_default()));}
    println!("Uploaded {name} {version}: {path}");
    println!("Tigris publication workflow started. Check GitHub Actions for validation.");
    let _=fs::remove_file(archive); if from_git{let _=fs::remove_dir_all(root);} Ok(())
}
fn create_archive(root:&Path,out:&Path)->Result<(),String>{
    let file=File::create(out).map_err(|e|e.to_string())?; let mut zip=zip::ZipWriter::new(file);
    let opts=zip::write::SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated);
    zip.start_file("nexora-package.json",opts).map_err(|e|e.to_string())?;
    zip.write_all(&fs::read(root.join("nexora-package.json")).map_err(|e|e.to_string())?).map_err(|e|e.to_string())?;
    add_dir(&mut zip,&root.join("payload"),"payload",opts)?; zip.finish().map_err(|e|e.to_string())?; Ok(())
}
fn add_dir(zip:&mut zip::ZipWriter<File>,dir:&Path,prefix:&str,opts:zip::write::SimpleFileOptions)->Result<(),String>{
    for e in fs::read_dir(dir).map_err(|e|e.to_string())?{let e=e.map_err(|e|e.to_string())?;let p=e.path();let n=format!("{prefix}/{}",e.file_name().to_string_lossy());
        if p.is_dir(){zip.add_directory(format!("{n}/"),opts).map_err(|e|e.to_string())?;add_dir(zip,&p,&n,opts)?;}
        else if p.is_file(){zip.start_file(n,opts).map_err(|e|e.to_string())?;zip.write_all(&fs::read(p).map_err(|e|e.to_string())?).map_err(|e|e.to_string())?;}
    } Ok(())
}
fn base64_encode(b:&[u8])->String{
    const T:&[u8]=b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut o=String::new();for c in b.chunks(3){let a=c[0]as u32;let d=if c.len()>1{c[1]as u32}else{0};let e=if c.len()>2{c[2]as u32}else{0};let n=(a<<16)|(d<<8)|e;
    o.push(T[((n>>18)&63)as usize]as char);o.push(T[((n>>12)&63)as usize]as char);o.push(if c.len()>1{T[((n>>6)&63)as usize]as char}else{'='});o.push(if c.len()>2{T[(n&63)as usize]as char}else{'='});}o
}
