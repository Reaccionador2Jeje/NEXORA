package dev.atdev.nexora

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.zip.ZipInputStream

/** App-sandboxed bootstrap workspace; this is not the full NEXORA Linux userspace. */
class NexoraMobileRuntime(private val context: Context) {
    val root = File(context.filesDir, "nexora-runtime").apply { mkdirs() }
    val home = File(root, "home").apply { mkdirs() }
    val prefix = File(root, "prefix").apply { mkdirs() }
    private val packages = File(prefix, "packages").apply { mkdirs() }
    private val cache = File(root, "cache").apply { mkdirs() }
    private var cwd = home

    data class Result(val lines: List<String>, val exitCode: Int = 0)

    fun execute(line: String): Result {
        val args = tokenize(line)
        if (args.isEmpty()) return Result(emptyList())
        val command = args[0].lowercase(Locale.ROOT)
        val rest = args.drop(1)
        return try {
            when (command) {
                "help" -> Result(listOf(
                    "NEXORA bootstrap workspace (not a full Linux shell)",
                    "help, runtime, pwd, ls [path], cd [path], mkdir <path>, touch <file>, cat <file>, echo <text>, whoami, uname, env",
                    "npk list | npk install <file.npk> | npk info <name> | npk remove <name>",
                    "npk login | npk logout | npk publish <directory|GitHub-URL>"
                ))
                "runtime" -> Result(listOf(
                    "NEXORA Android workspace: active",
                    "Android: ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})",
                    "Architecture: ${System.getProperty("os.arch") ?: "unknown"}",
                    "Home: ${home.absolutePath}",
                    "Prefix: ${prefix.absolutePath}",
                    "Linux userspace: AArch64/musl build in progress; native ELF execution is not enabled yet"
                ))
                "pwd" -> Result(listOf(cwd.absolutePath))
                "ls", "dir" -> {
                    require(rest.size <= 1) { "usage: ls [path]" }
                    val target = resolve(rest.firstOrNull() ?: ".")
                    require(target.isDirectory) { "not a directory: ${target.path}" }
                    val entries = target.listFiles()?.sortedBy { it.name.lowercase(Locale.ROOT) }.orEmpty()
                    Result(if (entries.isEmpty()) listOf("(empty)") else entries.map { it.name + if (it.isDirectory) "/" else "" })
                }
                "cd" -> {
                    require(rest.size <= 1) { "usage: cd [path]" }
                    val target = resolve(rest.firstOrNull() ?: "~")
                    require(target.isDirectory) { "directory not found: ${target.path}" }
                    cwd = target
                    Result(emptyList())
                }
                "mkdir" -> {
                    require(rest.size == 1) { "usage: mkdir <path>" }
                    val target = resolve(rest[0])
                    require(target.mkdirs() || target.isDirectory) { "cannot create directory: ${target.path}" }
                    Result(emptyList())
                }
                "touch" -> {
                    require(rest.size == 1) { "usage: touch <file>" }
                    val target = resolve(rest[0])
                    target.parentFile?.mkdirs()
                    if (!target.exists()) target.createNewFile()
                    Result(emptyList())
                }
                "cat" -> {
                    require(rest.size == 1) { "usage: cat <file>" }
                    val target = resolve(rest[0])
                    require(target.isFile) { "file not found: ${target.path}" }
                    Result(target.readLines(Charsets.UTF_8))
                }
                "echo" -> Result(listOf(rest.joinToString(" ")))
                "whoami" -> Result(listOf("nexora"))
                "uname" -> Result(listOf("Linux Android-host ${System.getProperty("os.version") ?: "unknown-kernel"} (host kernel; not NEXORA userspace)"))
                "env" -> Result(listOf(
                    "NEXORA_HOME=${home.absolutePath}",
                    "NEXORA_PREFIX=${prefix.absolutePath}",
                    "NEXORA_RUNTIME=android"
                ))
                "pkg", "npk" -> packageCommand(rest)
                else -> Result(listOf("nex: command not found: $command (run 'help')"), 127)
            }
        } catch (error: Exception) {
            Result(listOf("nex: ${error.message ?: "operation failed"}"), 1)
        }
    }

    private fun packageCommand(args: List<String>): Result {
        require(args.isNotEmpty()) { "usage: npk <list|install|info|remove|login|logout|publish>" }
        if (args[0].lowercase(Locale.ROOT) in setOf("login", "logout", "publish")) {
            val publisher = NpkPublisher(context, root)
            return when (args[0].lowercase(Locale.ROOT)) {
                "login" -> { require(args.size == 1) { "usage: npk login" }; Result(publisher.login()) }
                "logout" -> { require(args.size == 1) { "usage: npk logout" }; Result(publisher.logout()) }
                "publish" -> { require(args.size == 2) { "usage: npk publish <directory|GitHub-URL>" }; Result(publisher.publish(args[1])) }
                else -> error("unsupported NPK operation")
            }
        }
        return when (args[0].lowercase(Locale.ROOT)) {
            "list" -> {
                require(args.size == 1) { "usage: pkg list" }
                val installed = packages.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }.orEmpty()
                val rows = installed.flatMap { dir ->
                    dir.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }?.map { versionDir ->
                        val meta = metadata(versionDir)
                        "${meta.optString("name", dir.name)} ${meta.optString("version", versionDir.name)}"
                    }.orEmpty()
                }
                Result(if (rows.isEmpty()) listOf("No NPK packages installed.") else rows)
            }
            "install" -> {
                require(args.size == 2) { "usage: pkg install <file.npk>" }
                val archive = resolve(args[1])
                require(archive.isFile && archive.extension.equals("npk", true)) { "expected an existing .npk file inside the NEXORA workspace" }
                install(archive)
            }
            "info" -> {
                require(args.size == 2) { "usage: pkg info <name>" }
                val dir = File(packages, safeName(args[1]))
                val version = dir.listFiles()?.filter { it.isDirectory }?.maxByOrNull { it.name }
                    ?: error("package is not installed: ${args[1]}")
                val meta = metadata(version)
                Result(listOf(
                    "Name: ${meta.optString("name")}",
                    "Version: ${meta.optString("version")}",
                    "Description: ${meta.optString("description", "No description")}",
                    "Location: ${version.absolutePath}"
                ))
            }
            "remove", "uninstall" -> {
                require(args.size == 2) { "usage: pkg remove <name>" }
                val target = File(packages, safeName(args[1])).canonicalFile
                require(target.parentFile == packages.canonicalFile) { "invalid package name" }
                require(target.exists()) { "package is not installed: ${args[1]}" }
                target.deleteRecursively()
                Result(listOf("Removed ${args[1]}."))
            }
            else -> Result(listOf("usage: npk list | npk install <file.npk> | npk info <name> | npk remove <name> | npk login | npk publish <source>"), 2)
        }
    }

    private fun install(archive: File): Result {
        require(archive.length() in 1L..64L * 1024L * 1024L) { "NPK archive must be between 1 byte and 64 MiB" }
        val staging = File(cache, "npk-${System.nanoTime()}").apply { mkdirs() }
        try {
            var manifest: JSONObject? = null
            var entryCount = 0
            var expandedBytes = 0L
            val seen = mutableSetOf<String>()
            var payloadFiles = 0
            ZipInputStream(archive.inputStream().buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    entryCount += 1
                    require(entryCount <= 2048) { "package contains too many archive entries" }
                    val rawName = entry.name
                    val name = rawName.replace('\\\\', '/')
                    val parts = name.trimEnd('/').split('/')
                    require(name.isNotBlank() && !name.startsWith("/") &&
                        !name.startsWith("../") && parts.none { it.isBlank() || it == "." || it == ".." || it.contains(':') }) {
                        "unsafe path in package archive: $rawName"
                    }
                    require(seen.add(name)) { "duplicate package archive entry: $name" }
                    when {
                        name == "nexora-package.json" -> {
                            require(!entry.isDirectory) { "package manifest must be a file" }
                            val bytes = readEntryLimited(zip, 64 * 1024)
                            manifest = JSONObject(bytes.toString(Charsets.UTF_8))
                        }
                        name == "payload" || name == "payload/" -> Unit
                        name.startsWith("payload/") && entry.isDirectory -> {
                            val relative = name.removePrefix("payload/").trimEnd('/')
                            val directory = File(staging, relative).canonicalFile
                            require(directory.path.startsWith(staging.canonicalPath + File.separator)) { "payload directory escapes staging" }
                            directory.mkdirs()
                        }
                        name.startsWith("payload/") -> {
                            val relative = name.removePrefix("payload/")
                            require(relative.isNotBlank()) { "empty payload path" }
                            val output = File(staging, relative).canonicalFile
                            require(output.path.startsWith(staging.canonicalPath + File.separator)) { "payload path escapes staging" }
                            output.parentFile?.mkdirs()
                            val remaining = 256L * 1024L * 1024L - expandedBytes
                            val written = FileOutputStream(output).use { copyEntryLimited(zip, it, remaining) }
                            expandedBytes += written
                            payloadFiles += 1
                        }
                        else -> error("unsupported NPK entry outside manifest/payload: $name")
                    }
                    zip.closeEntry()
                }
            }
            val meta = manifest ?: error("missing nexora-package.json")
            require(meta.optString("type", "data") == "data") { "NPK v1 only installs data packages; executable packages are rejected" }
            val packageName = safeName(meta.getString("name"))
            val version = meta.getString("version")
            require(Regex("^[0-9]+\\.[0-9]+\\.[0-9]+(?:[-+][0-9A-Za-z.-]+)?$").matches(version)) { "invalid package version; expected MAJOR.MINOR.PATCH" }
            require(meta.optString("description").isNotBlank() && meta.optString("description").length <= 500) { "invalid package description" }
            val architecture = meta.optString("architecture", "any")
            require(architecture in setOf("any", "arm64", "x86_64")) { "unsupported package architecture: $architecture" }
            val payload = File(staging, "payload")
            require(payload.isDirectory && payloadFiles > 0) { "package archive has no payload files" }
            val parent = File(packages, packageName).apply { mkdirs() }
            val destination = File(parent, version).canonicalFile
            require(destination.parentFile == parent.canonicalFile) { "invalid install destination" }
            val backup = File(parent, "$version.previous")
            if (backup.exists()) backup.deleteRecursively()
            if (destination.exists()) require(destination.renameTo(backup)) { "could not preserve previous package version" }
            if (!payload.renameTo(destination)) {
                if (backup.exists()) backup.renameTo(destination)
                error("could not install package payload")
            }
            File(destination, "nexora-package.json").writeText(meta.toString(2), Charsets.UTF_8)
            backup.deleteRecursively()
            return Result(listOf(
                "Installed ${meta.getString("name")} $version (data package).",
                "Architecture: $architecture",
                "Payload files: $payloadFiles",
                "Location: ${destination.absolutePath}",
                "Note: package data is stored only; no scripts or binaries are executed."
            ))
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun copyEntryLimited(
        input: java.io.InputStream,
        output: java.io.OutputStream,
        limit: Long
    ): Long {
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= limit) { "expanded package exceeds the 64 MiB extraction limit" }
            output.write(buffer, 0, count)
        }
        return total
    }

    private fun readEntryLimited(input: java.io.InputStream, limit: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        var total = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= limit) { "package manifest exceeds the 64 KiB limit" }
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private fun metadata(directory: File): JSONObject {
        val file = File(directory, "nexora-package.json")
        return if (file.isFile) JSONObject(file.readText(Charsets.UTF_8)) else JSONObject()
    }

    private fun safeName(value: String): String {
        require(Regex("^[A-Za-z0-9][A-Za-z0-9._+-]{0,63}$").matches(value)) { "invalid package name" }
        return value
    }

    private fun resolve(path: String): File {
        val target = when {
            path == "~" -> home
            path.startsWith("~/") -> File(home, path.removePrefix("~/"))
            else -> File(cwd, path)
        }.canonicalFile
        val rootPath = root.canonicalPath
        require(target.path == rootPath || target.path.startsWith(rootPath + File.separator)) {
            "path is outside the NEXORA runtime workspace"
        }
        return target
    }

    private fun tokenize(line: String): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var escaped = false
        var started = false
        for (ch in line) {
            when {
                escaped -> { current.append(ch); escaped = false; started = true }
                ch == '\\' -> { escaped = true; started = true }
                quote != null && ch == quote -> quote = null
                quote != null -> current.append(ch)
                ch == '\'' || ch == '"' -> { quote = ch; started = true }
                ch.isWhitespace() -> if (started) {
                    result += current.toString()
                    current.clear()
                    started = false
                }
                else -> { current.append(ch); started = true }
            }
        }
        require(quote == null) { "unclosed quote" }
        if (escaped) current.append('\\')
        if (started) result += current.toString()
        return result
    }
}
