# NEXORA command reference

NEXORA commands are parsed by the shared Rust command engine. Arguments may use single or double quotes; backslash escapes the next character. NEXORA does not evaluate pipes, redirects, substitutions, or shell scripts.

## Session and navigation

| Command | Description |
|---|---|
| `help` | Show built-in commands |
| `version` | Show NEXORA version |
| `clear` / `cls` | Clear the terminal display |
| `exit` / `quit` | Exit the interactive terminal |
| `pwd` | Print the current directory |
| `ls [path]` / `dir [path]` | List directory entries |
| `cd [path]` | Change directory; no argument selects the user home directory |
| `history` | Show saved commands |
| `!N` | Recall the Nth entry displayed by `history` |
| `complete [prefix]` | List built-ins and executable names matching a prefix |

History is stored in the user's application data directory and limited to 500 entries.

## System information

| Command | Description |
|---|---|
| `sysinfo` | Show NEXORA version, OS, architecture, family, and current directory |
| `whoami` | Print the current account name from the platform environment |
| `hostname` | Print the computer name when available |
| `env` | List environment variables |
| `env NAME` | Print one environment variable |
| `which PROGRAM` | Locate a program in PATH |

Environment output may contain secrets supplied by the operating system or applications. Review it before sharing terminal output.

## Files and directories

| Command | Description |
|---|---|
| `mkdir DIRECTORY` | Create a directory and any missing parent directories |
| `touch FILE` | Create an empty file if it does not exist; existing contents are preserved |
| `cat FILE` | Print a UTF-8 text file |
| `cp SOURCE DESTINATION` | Copy a file |
| `mv SOURCE DESTINATION` | Move or rename a file |
| `stat PATH` | Show file or directory metadata |
| `tree [DIRECTORY]` | Display a sorted directory tree; does not follow symbolic links |

These commands operate on the filesystem permissions of the current user. NEXORA does not silently elevate privileges.

## External programs and QEMU

Unknown command names are launched directly as operating-system processes, with each parsed argument passed separately. They are not sent through a shell.

| Command | Description |
|---|---|
| `qemu-check` | Check the desktop QEMU installation |
| `qemu-version` | Show the detected QEMU version |
| `qemu-install` | Download and verify the Ubuntu cloud disk used by the QEMU workflow |
| `qemu-start DISK` | Start a disk image through the QEMU integration |

QEMU support depends on the host platform and the installed QEMU tools. See [QEMU_PC_INTEGRATION.md](QEMU_PC_INTEGRATION.md).

## Examples

```text
nexora> sysinfo
nexora> whoami
nexora> env HOME
nexora> which cargo
nexora> mkdir "My Projects"
nexora> cd "My Projects"
nexora> touch notes.txt
nexora> cat notes.txt
nexora> cp notes.txt notes-backup.txt
nexora> stat notes-backup.txt
nexora> tree
nexora> history
```
