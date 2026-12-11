mod qemu;
mod npk;

use std::collections::BTreeSet;
use std::env;
use std::fs::{self, File, OpenOptions};
use std::io::{self, BufRead, Write};
use std::path::PathBuf;
use std::process::{self, Command as ProcessCommand};

use nexora_core::{parse_command, Command, VERSION};

const HISTORY_LIMIT: usize = 500;

fn main() {
    let args: Vec<String> = env::args().skip(1).collect();

    if args.iter().any(|arg| arg == "--version" || arg == "-V") {
        println!("NEXORA {VERSION}");
        return;
    }

    if args.iter().any(|arg| arg == "--help" || arg == "-h") {
        print_help();
        return;
    }

    if !args.is_empty() {
        let line = args.join(" ");
        if let Err(error) = execute_line(&line) {
            eprintln!("nex: {error}");
            process::exit(1);
        }
        return;
    }

    println!("NEXORA {VERSION}");
    println!("Your Terminal. Your Universe.");
    println!("Persistent history: enabled. Type 'help' for commands.\n");
    interactive_loop();
}

fn interactive_loop() {
    let stdin = io::stdin();
    let mut line = String::new();
    let mut history = load_history();

    loop {
        let current_dir = env::current_dir()
            .map(|path| path.display().to_string())
            .unwrap_or_else(|_| "?".to_string());

        print!("nexora:{current_dir}> ");
        if io::stdout().flush().is_err() {
            break;
        }

        line.clear();
        match stdin.read_line(&mut line) {
            Ok(0) => {
                println!();
                break;
            }
            Ok(_) => {}
            Err(error) => {
                eprintln!("nex: input error: {error}");
                break;
            }
        }

        let entered = line.trim();
        if entered.is_empty() {
            continue;
        }

        // !N recalls the Nth command shown by the history command.
        let command_line = if let Some(index) = entered.strip_prefix('!') {
            match index.parse::<usize>() {
                Ok(number) if number > 0 && number <= history.len() => {
                    let recalled = history[number - 1].clone();
                    println!("{recalled}");
                    recalled
                }
                _ => {
                    eprintln!("nex: history entry not found: {entered}");
                    continue;
                }
            }
        } else {
            entered.to_string()
        };

        if history.last() != Some(&command_line) {
            history.push(command_line.clone());
            if history.len() > HISTORY_LIMIT {
                history.remove(0);
            }
            if let Err(error) = append_history(&command_line) {
                eprintln!("nex: could not save history: {error}");
            }
        }

        match parse_command(&command_line) {
            Ok(Some(Command::Exit)) => break,
            Ok(Some(command)) => {
                if let Err(error) = execute(command, &history) {
                    eprintln!("nex: {error}");
                }
            }
            Ok(None) => {}
            Err(error) => eprintln!("nex: {error}"),
        }
    }
}

fn execute_line(line: &str) -> Result<(), String> {
    if let Some(command) = parse_command(line)? {
        if command == Command::Exit {
            return Ok(());
        }
        execute(command, &[])?;
    }
    Ok(())
}

fn execute(command: Command, history: &[String]) -> Result<(), String> {
    match command {
        Command::Help => print_help(),
        Command::Version => println!("NEXORA {VERSION}"),
        Command::Clear => print!("\x1B[2J\x1B[H"),
        Command::Exit => {}
        Command::History => {
            if history.is_empty() {
                println!("No commands in this session yet.");
            } else {
                for (index, entry) in history.iter().enumerate() {
                    println!("{:>4}  {}", index + 1, entry);
                }
            }
        }
        Command::Complete(prefix) => print_completions(&prefix),
        Command::Echo(parts) => println!("{}", parts.join(" ")),
        Command::SysInfo => {
            println!("NEXORA {VERSION}");
            println!("OS: {} ({})", env::consts::OS, env::consts::ARCH);
            println!("Family: {}", env::consts::FAMILY);
            println!(
                "Current directory: {}",
                env::current_dir().unwrap_or_default().display()
            );
            println!("Shell: NEXORA Rust CLI");
        }
        Command::WhoAmI => {
            let user = env::var("USER")
                .or_else(|_| env::var("USERNAME"))
                .unwrap_or_else(|_| "unknown".to_string());
            println!("{user}");
        }
        Command::Hostname => {
            let host = env::var("HOSTNAME")
                .or_else(|_| env::var("COMPUTERNAME"))
                .or_else(|_| fs::read_to_string("/etc/hostname").map(|s| s.trim().to_string()))
                .unwrap_or_else(|_| "unknown".to_string());
            println!("{host}");
        }
        Command::ShowEnv(name) => {
            if let Some(name) = name {
                match env::var(&name) {
                    Ok(value) => println!("{value}"),
                    Err(_) => {
                        return Err(format!(
                            "environment variable '{name}' is not set or is not valid Unicode"
                        ))
                    }
                }
            } else {
                let mut vars: Vec<_> = env::vars().collect();
                vars.sort_by(|a, b| a.0.cmp(&b.0));
                for (key, value) in vars {
                    println!("{key}={value}");
                }
            }
        }
        Command::Which(program) => {
            let found = find_program(&program);
            match found {
                Some(path) => println!("{}", path.display()),
                None => return Err(format!("'{program}' was not found in PATH")),
            }
        }
        Command::MakeDirectory(path) => {
            fs::create_dir_all(&path)
                .map_err(|error| format!("cannot create '{}': {error}", path.display()))?;
        }
        Command::Touch(path) => {
            OpenOptions::new()
                .create(true)
                .append(true)
                .open(&path)
                .map_err(|error| format!("cannot create '{}': {error}", path.display()))?;
        }
        Command::Cat(path) => {
            let contents = fs::read_to_string(&path)
                .map_err(|error| format!("cannot read '{}': {error}", path.display()))?;
            print!("{contents}");
            if !contents.ends_with('\n') {
                println!();
            }
        }
        Command::CopyFile {
            source,
            destination,
        } => {
            fs::copy(&source, &destination).map_err(|error| {
                format!(
                    "cannot copy '{}' to '{}': {error}",
                    source.display(),
                    destination.display()
                )
            })?;
        }
        Command::MoveFile {
            source,
            destination,
        } => {
            fs::rename(&source, &destination).map_err(|error| {
                format!(
                    "cannot move '{}' to '{}': {error}",
                    source.display(),
                    destination.display()
                )
            })?;
        }
        Command::Stat(path) => {
            let metadata = fs::metadata(&path)
                .map_err(|error| format!("cannot inspect '{}': {error}", path.display()))?;
            let kind = if metadata.is_dir() {
                "directory"
            } else if metadata.is_file() {
                "file"
            } else {
                "other"
            };
            println!("Path: {}", path.display());
            println!("Type: {kind}");
            println!("Size: {} bytes", metadata.len());
            println!("Read-only: {}", metadata.permissions().readonly());
            if let Ok(modified) = metadata.modified() {
                println!("Modified: {modified:?}");
            }
        }
        Command::Tree(path) => {
            let root = path.unwrap_or_else(|| env::current_dir().unwrap_or_default());
            print_tree(&root)?;
        }
        Command::QemuCheck => match qemu::check() {
            Ok(details) => println!("QEMU desktop runtime available\n{details}"),
            Err(error) => return Err(error),
        },
        Command::QemuVersion => println!("{}", qemu::version()?),
        Command::QemuInstall => {
            let disk = qemu::install_ubuntu()?;
            println!("Start it with: qemu-start \"{}\"", disk.display());
        }
        Command::QemuStart(disk) => qemu::start(&disk)?,
        Command::Pwd => {
            let path = env::current_dir().map_err(|error| error.to_string())?;
            println!("{}", path.display());
        }
        Command::List(path) => {
            let directory = path.unwrap_or_else(|| env::current_dir().unwrap_or_default());
            let mut entries = fs::read_dir(&directory)
                .map_err(|error| format!("cannot read '{}': {error}", directory.display()))?
                .map(|entry| entry.map_err(|error| error.to_string()))
                .collect::<Result<Vec<_>, _>>()?;

            entries.sort_by_key(|entry| entry.file_name().to_string_lossy().to_lowercase());

            for entry in entries {
                let kind = if entry.file_type().map(|kind| kind.is_dir()).unwrap_or(false) {
                    " [dir]"
                } else {
                    ""
                };
                println!("{}{kind}", entry.file_name().to_string_lossy());
            }
        }
        Command::ChangeDirectory(path) => {
            let target = match path {
                Some(path) => path,
                None => env::var_os("HOME")
                    .or_else(|| env::var_os("USERPROFILE"))
                    .map(PathBuf::from)
                    .ok_or_else(|| "home directory is not available".to_string())?,
            };
            env::set_current_dir(&target)
                .map_err(|error| format!("cannot change to '{}': {error}", target.display()))?;
        }
        Command::External { program, args } if program == "npk" => npk::run(&args)?,
        Command::External { program, args } => {
            let status = ProcessCommand::new(&program)
                .args(&args)
                .status()
                .map_err(|error| format!("could not launch '{program}': {error}"))?;

            if !status.success() {
                eprintln!("nex: program '{program}' exited with {status}");
            }
        }
    }

    Ok(())
}

fn print_completions(prefix: &str) {
    let mut candidates = BTreeSet::new();
    let builtins = [
        "help",
        "version",
        "clear",
        "exit",
        "history",
        "complete",
        "echo",
        "pwd",
        "ls",
        "cd",
        "qemu-check",
        "qemu-install",
        "qemu-version",
        "qemu-start",
        "sysinfo",
        "whoami",
        "hostname",
        "env",
        "which",
        "mkdir",
        "touch",
        "cat",
        "cp",
        "mv",
        "stat",
        "tree",
        "npk",
    ];

    for command in builtins {
        if command.starts_with(prefix) {
            candidates.insert(command.to_string());
        }
    }

    if let Some(paths) = env::var_os("PATH") {
        for directory in env::split_paths(&paths) {
            let entries = match fs::read_dir(directory) {
                Ok(entries) => entries,
                Err(_) => continue,
            };

            for entry in entries.flatten() {
                let path = entry.path();
                if !path.is_file() {
                    continue;
                }

                let filename = entry.file_name().to_string_lossy().to_string();
                let stem = path.file_stem().unwrap_or_default().to_string_lossy();

                if filename.starts_with(prefix) || stem.starts_with(prefix) {
                    candidates.insert(filename);
                }
            }
        }
    }

    if candidates.is_empty() {
        println!("No commands found for '{prefix}'.");
    } else {
        for candidate in candidates {
            println!("{candidate}");
        }
    }
}

fn print_tree(root: &std::path::Path) -> Result<(), String> {
    if !root.is_dir() {
        return Err(format!("'{}' is not a directory", root.display()));
    }
    println!("{}", root.display());
    print_tree_entries(root, "");
    Ok(())
}

fn print_tree_entries(directory: &std::path::Path, prefix: &str) {
    let mut entries = match fs::read_dir(directory) {
        Ok(entries) => entries.filter_map(Result::ok).collect::<Vec<_>>(),
        Err(error) => {
            println!("{prefix}[cannot read directory: {error}]");
            return;
        }
    };
    entries.sort_by_key(|entry| entry.file_name().to_string_lossy().to_lowercase());
    let count = entries.len();
    for (index, entry) in entries.into_iter().enumerate() {
        let last = index + 1 == count;
        println!(
            "{prefix}{}{}",
            if last { "└── " } else { "├── " },
            entry.file_name().to_string_lossy()
        );
        if entry.file_type().map(|kind| kind.is_dir()).unwrap_or(false) {
            let child_prefix = format!("{prefix}{}", if last { "    " } else { "│   " });
            print_tree_entries(&entry.path(), &child_prefix);
        }
    }
}

fn find_program(program: &str) -> Option<PathBuf> {
    let candidate = PathBuf::from(program);
    if candidate.components().count() > 1 {
        return candidate.is_file().then_some(candidate);
    }

    let paths = env::var_os("PATH")?;
    for directory in env::split_paths(&paths) {
        let path = directory.join(program);
        if path.is_file() {
            return Some(path);
        }
        #[cfg(windows)]
        {
            for extension in [".exe", ".cmd", ".bat", ".com"] {
                let with_extension = directory.join(format!("{program}{extension}"));
                if with_extension.is_file() {
                    return Some(with_extension);
                }
            }
        }
    }
    None
}

fn history_file() -> Option<PathBuf> {
    #[cfg(windows)]
    let base = env::var_os("APPDATA").map(PathBuf::from);

    #[cfg(not(windows))]
    let base = env::var_os("XDG_DATA_HOME")
        .map(PathBuf::from)
        .or_else(|| env::var_os("HOME").map(|home| PathBuf::from(home).join(".local/share")));

    base.map(|directory| directory.join("nexora").join("history.txt"))
}

fn load_history() -> Vec<String> {
    let Some(path) = history_file() else {
        return Vec::new();
    };

    let Ok(file) = File::open(path) else {
        return Vec::new();
    };

    let mut entries: Vec<String> = io::BufReader::new(file)
        .lines()
        .map_while(Result::ok)
        .filter(|line| !line.trim().is_empty())
        .collect();

    if entries.len() > HISTORY_LIMIT {
        entries.drain(..entries.len() - HISTORY_LIMIT);
    }
    entries
}

fn append_history(entry: &str) -> io::Result<()> {
    let Some(path) = history_file() else {
        return Ok(());
    };

    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent)?;
    }

    let mut file = OpenOptions::new().create(true).append(true).open(path)?;
    writeln!(file, "{entry}")
}

fn print_help() {
    println!("NEXORA {VERSION} — Your Terminal. Your Universe.\n");
    println!("Built-in commands:");
    println!("  help                 Show this help");
    println!("  version              Show version information");
    println!("  clear                Clear the terminal");
    println!("  echo <text>          Print text");
    println!("  pwd                  Show the current directory");
    println!("  ls [path]            List directory contents");
    println!("  cd [path]            Change the current directory");
    println!("  history              Show saved command history");
    println!("  !N                   Run history entry number N");
    println!("  complete [prefix]    Suggest built-in and PATH commands");
    println!("  sysinfo              Show operating system and runtime information");
    println!("  whoami               Show the current user");
    println!("  hostname             Show the computer name");
    println!("  env [NAME]           List environment variables or show one value");
    println!("  which <program>      Find a program in PATH");
    println!("  mkdir <directory>    Create a directory");
    println!("  touch <file>         Create an empty file if it does not exist");
    println!("  cat <file>           Print a UTF-8 text file");
    println!("  cp <src> <dst>       Copy a file");
    println!("  mv <src> <dst>       Move or rename a file");
    println!("  stat <path>          Show filesystem metadata");
    println!("  tree [directory]     Display a directory tree");
    println!("  qemu-check           Detect and verify desktop QEMU");
    println!("  qemu-install         Download and verify Ubuntu 24.04 VM disk");
    println!("  qemu-version         Show desktop QEMU version");
    println!("  qemu-start <disk>    Boot an existing QCOW2 disk in the terminal");
    println!("  npk login            Authenticate with GitHub Device Flow");
    println!("  npk logout           Remove the saved GitHub session");
    println!("  npk publish <source> Publish a local package directory or Git repository");
    println!("  exit                 Close NEXORA");
    println!();
    println!("NPK packages are validated and published through GitHub Actions to Tigris.");
    println!("Other commands are launched as external programs.");
    println!("Tip: quote arguments that contain spaces.");
}

#[cfg(test)]
mod tests {
    use super::execute_line;

    #[test]
    fn executes_echo_without_error() {
        assert!(execute_line("echo NEXORA").is_ok());
    }

    #[test]
    fn reports_unknown_program() {
        assert!(execute_line("nexora-program-that-does-not-exist").is_err());
    }
}
