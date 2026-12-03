//! Shared command model and parser for NEXORA.

use std::path::PathBuf;

pub const VERSION: &str = env!("CARGO_PKG_VERSION");

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Command {
    Help,
    Version,
    Clear,
    Exit,
    History,
    Complete(String),
    Echo(Vec<String>),
    Pwd,
    List(Option<PathBuf>),
    ChangeDirectory(Option<PathBuf>),
    QemuCheck,
    QemuVersion,
    QemuInstall,
    QemuStart(PathBuf),
    SysInfo,
    WhoAmI,
    Hostname,
    ShowEnv(Option<String>),
    Which(String),
    MakeDirectory(PathBuf),
    Touch(PathBuf),
    Cat(PathBuf),
    CopyFile {
        source: PathBuf,
        destination: PathBuf,
    },
    MoveFile {
        source: PathBuf,
        destination: PathBuf,
    },
    Stat(PathBuf),
    Tree(Option<PathBuf>),
    External {
        program: String,
        args: Vec<String>,
    },
}

/// Parse one prompt line into a command.
///
/// Supports single- and double-quoted arguments and backslash escaping.
/// Shell operators are ordinary argument characters; this parser never
/// evaluates a command line as shell code.
pub fn parse_command(input: &str) -> Result<Option<Command>, String> {
    let args = tokenize(input)?;
    if args.is_empty() {
        return Ok(None);
    }

    let name = args[0].to_ascii_lowercase();
    let rest = &args[1..];

    let command = match name.as_str() {
        "help" | "--help" | "-h" => Command::Help,
        "version" | "--version" | "-v" => Command::Version,
        "clear" | "cls" => Command::Clear,
        "exit" | "quit" => Command::Exit,
        "history" | "hist" => {
            if !rest.is_empty() {
                return Err("usage: history".to_string());
            }
            Command::History
        }
        "complete" | "suggest" => {
            if rest.len() > 1 {
                return Err("usage: complete [prefix]".to_string());
            }
            Command::Complete(rest.first().cloned().unwrap_or_default())
        }
        "echo" => Command::Echo(rest.to_vec()),
        "sysinfo" | "system-info" => {
            if !rest.is_empty() {
                return Err("usage: sysinfo".to_string());
            }
            Command::SysInfo
        }
        "whoami" => {
            if !rest.is_empty() {
                return Err("usage: whoami".to_string());
            }
            Command::WhoAmI
        }
        "hostname" => {
            if !rest.is_empty() {
                return Err("usage: hostname".to_string());
            }
            Command::Hostname
        }
        "env" => {
            if rest.len() > 1 {
                return Err("usage: env [NAME]".to_string());
            }
            Command::ShowEnv(rest.first().cloned())
        }
        "which" => {
            if rest.len() != 1 {
                return Err("usage: which <program>".to_string());
            }
            Command::Which(rest[0].clone())
        }
        "mkdir" => {
            if rest.len() != 1 {
                return Err("usage: mkdir <directory>".to_string());
            }
            Command::MakeDirectory(PathBuf::from(&rest[0]))
        }
        "touch" => {
            if rest.len() != 1 {
                return Err("usage: touch <file>".to_string());
            }
            Command::Touch(PathBuf::from(&rest[0]))
        }
        "cat" => {
            if rest.len() != 1 {
                return Err("usage: cat <file>".to_string());
            }
            Command::Cat(PathBuf::from(&rest[0]))
        }
        "cp" | "copy" => {
            if rest.len() != 2 {
                return Err("usage: cp <source> <destination>".to_string());
            }
            Command::CopyFile {
                source: PathBuf::from(&rest[0]),
                destination: PathBuf::from(&rest[1]),
            }
        }
        "mv" | "move" => {
            if rest.len() != 2 {
                return Err("usage: mv <source> <destination>".to_string());
            }
            Command::MoveFile {
                source: PathBuf::from(&rest[0]),
                destination: PathBuf::from(&rest[1]),
            }
        }
        "stat" => {
            if rest.len() != 1 {
                return Err("usage: stat <path>".to_string());
            }
            Command::Stat(PathBuf::from(&rest[0]))
        }
        "tree" => {
            if rest.len() > 1 {
                return Err("usage: tree [directory]".to_string());
            }
            Command::Tree(rest.first().map(PathBuf::from))
        }
        "pwd" => Command::Pwd,
        "qemu-check" => {
            if !rest.is_empty() {
                return Err("usage: qemu-check".to_string());
            }
            Command::QemuCheck
        }
        "qemu-install" => {
            if !rest.is_empty() {
                return Err("usage: qemu-install".to_string());
            }
            Command::QemuInstall
        }
        "qemu-version" => {
            if !rest.is_empty() {
                return Err("usage: qemu-version".to_string());
            }
            Command::QemuVersion
        }
        "qemu-start" => {
            if rest.len() != 1 {
                return Err("usage: qemu-start <disk.qcow2>".to_string());
            }
            Command::QemuStart(PathBuf::from(&rest[0]))
        }
        "ls" | "dir" => {
            if rest.len() > 1 {
                return Err("usage: ls [path]".to_string());
            }
            Command::List(rest.first().map(PathBuf::from))
        }
        "cd" => {
            if rest.len() > 1 {
                return Err("usage: cd [path]".to_string());
            }
            Command::ChangeDirectory(rest.first().map(PathBuf::from))
        }
        _ => Command::External {
            program: args[0].clone(),
            args: rest.to_vec(),
        },
    };

    Ok(Some(command))
}

fn tokenize(input: &str) -> Result<Vec<String>, String> {
    let mut result = Vec::new();
    let mut current = String::new();
    let mut quote: Option<char> = None;
    let mut escaped = false;
    let mut token_started = false;

    for ch in input.chars() {
        if escaped {
            current.push(ch);
            escaped = false;
            token_started = true;
            continue;
        }

        if ch == '\\' {
            escaped = true;
            token_started = true;
            continue;
        }

        match quote {
            Some(delimiter) if ch == delimiter => quote = None,
            Some(_) => current.push(ch),
            None if ch == '\'' || ch == '"' => {
                quote = Some(ch);
                token_started = true;
            }
            None if ch.is_whitespace() => {
                if token_started {
                    result.push(std::mem::take(&mut current));
                    token_started = false;
                }
            }
            None => {
                current.push(ch);
                token_started = true;
            }
        }
    }

    if escaped {
        current.push('\\');
    }
    if quote.is_some() {
        return Err("unclosed quote".to_string());
    }
    if token_started {
        result.push(current);
    }

    Ok(result)
}

#[cfg(test)]
mod tests {
    use super::{parse_command, Command};
    use std::path::PathBuf;

    #[test]
    fn parses_builtin_command() {
        assert_eq!(parse_command("pwd").unwrap(), Some(Command::Pwd));
    }

    #[test]
    fn parses_history() {
        assert_eq!(parse_command("history").unwrap(), Some(Command::History));
    }

    #[test]
    fn parses_completion_prefix() {
        assert_eq!(
            parse_command("complete pow").unwrap(),
            Some(Command::Complete("pow".to_string()))
        );
    }

    #[test]
    fn parses_empty_completion_prefix() {
        assert_eq!(
            parse_command("complete").unwrap(),
            Some(Command::Complete(String::new()))
        );
    }

    #[test]
    fn parses_quoted_echo_argument() {
        assert_eq!(
            parse_command("echo \"hello world\"").unwrap(),
            Some(Command::Echo(vec!["hello world".to_string()]))
        );
    }

    #[test]
    fn preserves_empty_quoted_argument() {
        assert_eq!(
            parse_command("echo \"\"").unwrap(),
            Some(Command::Echo(vec![String::new()]))
        );
    }

    #[test]
    fn parses_qemu_install_command() {
        assert_eq!(
            parse_command("qemu-install").unwrap(),
            Some(Command::QemuInstall)
        );
        assert!(parse_command("qemu-install extra").is_err());
    }

    #[test]
    fn parses_qemu_host_commands() {
        assert_eq!(
            parse_command("qemu-check").unwrap(),
            Some(Command::QemuCheck)
        );
        assert_eq!(
            parse_command("qemu-version").unwrap(),
            Some(Command::QemuVersion)
        );
    }

    #[test]
    fn parses_qemu_start_disk_path() {
        assert_eq!(
            parse_command("qemu-start ubuntu.qcow2").unwrap(),
            Some(Command::QemuStart(PathBuf::from("ubuntu.qcow2")))
        );
    }

    #[test]
    fn qemu_start_requires_exactly_one_disk_argument() {
        assert!(parse_command("qemu-start").is_err());
        assert!(parse_command("qemu-start disk.qcow2 extra").is_err());
    }

    #[test]
    fn qemu_diagnostics_reject_unexpected_arguments() {
        assert!(parse_command("qemu-check extra").is_err());
        assert!(parse_command("qemu-version extra").is_err());
    }

    #[test]
    fn parses_external_program_and_arguments() {
        assert_eq!(
            parse_command("git status").unwrap(),
            Some(Command::External {
                program: "git".to_string(),
                args: vec!["status".to_string()],
            })
        );
    }

    #[test]
    fn parses_filesystem_expansion_commands() {
        assert_eq!(
            parse_command("cp source.txt backup.txt").unwrap(),
            Some(Command::CopyFile {
                source: PathBuf::from("source.txt"),
                destination: PathBuf::from("backup.txt")
            })
        );
        assert_eq!(
            parse_command("mv old.txt new.txt").unwrap(),
            Some(Command::MoveFile {
                source: PathBuf::from("old.txt"),
                destination: PathBuf::from("new.txt")
            })
        );
        assert_eq!(
            parse_command("stat notes.txt").unwrap(),
            Some(Command::Stat(PathBuf::from("notes.txt")))
        );
        assert_eq!(parse_command("tree").unwrap(), Some(Command::Tree(None)));
        assert_eq!(
            parse_command("tree projects").unwrap(),
            Some(Command::Tree(Some(PathBuf::from("projects"))))
        );
    }

    #[test]
    fn validates_filesystem_expansion_arguments() {
        assert!(parse_command("cp only-one").is_err());
        assert!(parse_command("mv a b c").is_err());
        assert!(parse_command("stat").is_err());
        assert!(parse_command("tree a b").is_err());
    }

    #[test]
    fn rejects_unclosed_quotes() {
        assert!(parse_command("echo \"unfinished").is_err());
    }

    #[test]
    fn empty_line_has_no_command() {
        assert_eq!(parse_command("   ").unwrap(), None);
    }
}
