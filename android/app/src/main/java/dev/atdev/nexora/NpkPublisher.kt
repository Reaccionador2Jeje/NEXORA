package dev.atdev.nexora

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** GitHub OAuth Device Flow and NPK upload. Tigris credentials never leave GitHub Actions. */
internal class NpkPublisher(private val context: Context, private val root: File) {
    companion object {
        private const val CLIENT_ID = "Ov23liJt3CgvQ3U3ITNl"
        private const val OWNER = "Reaccionador2Jeje"
        private const val REPO = "NEXORA"
        private const val API = "https://api.github.com"
        private const val ALIAS = "nexora-github-oauth"
    }

    fun login(): List<String> {
        val request = JSONObject().put("client_id", CLIENT_ID).put("scope", "repo,workflow")
        val device = postJson("https://github.com/login/device/code", request, null)
        val deviceCode = device.getString("device_code")
        val userCode = device.getString("user_code")
        val verify = device.optString("verification_uri", "https://github.com/login/device")
        val interval = device.optInt("interval", 5)
        val expires = device.optInt("expires_in", 900)
        val lines = mutableListOf("Open: $verify", "Enter code: $userCode", "Waiting for GitHub authorization...")
        var elapsed = 0
        while (elapsed < expires) {
            Thread.sleep(interval * 1000L)
            elapsed += interval
            val poll = JSONObject().put("client_id", CLIENT_ID).put("device_code", deviceCode)
                .put("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
            val result = postJson("https://github.com/login/oauth/access_token", poll, null)
            if (result.has("access_token")) {
                saveToken(result.getString("access_token"))
                lines += "GitHub connected. Token encrypted with Android Keystore."
                return lines
            }
            when (result.optString("error")) {
                "authorization_pending" -> Unit
                "slow_down" -> Thread.sleep(5000)
                "expired_token" -> error("Device code expired; run npk login again")
                "access_denied" -> error("GitHub authorization denied")
                else -> error("GitHub OAuth error: ${result.optString("error")}")
            }
        }
        error("Device code expired; run npk login again")
    }

    fun logout(): List<String> {
        context.getSharedPreferences("nexora_npk", Context.MODE_PRIVATE).edit().remove("token").apply()
        return listOf("GitHub session removed.")
    }

    fun publish(source: String): List<String> {
        val token = loadToken()
        val packageDir = if (source.startsWith("https://github.com/")) {
            val parts = source.removeSuffix(".git").trimEnd('/').removePrefix("https://github.com/").split("/")
            require(parts.size == 2 && parts.all { it.matches(Regex("[A-Za-z0-9_.-]+")) }) { "Use a GitHub repository URL: https://github.com/owner/repo" }
            val zip = requestBytes("$API/repos/${parts[0]}/${parts[1]}/zipball", token)
            val stage = File(root, "cache/npk-git-${System.nanoTime()}").apply { mkdirs() }
            unzipRepository(zip, stage)
            stage.listFiles()?.firstOrNull { it.isDirectory } ?: error("GitHub archive is empty")
        } else resolve(source)
        val manifestFile = File(packageDir, "nexora-package.json")
        require(manifestFile.isFile) { "Package directory must contain nexora-package.json" }
        val manifest = JSONObject(manifestFile.readText())
        val name = manifest.getString("name")
        val version = manifest.getString("version")
        require(name.matches(Regex("[a-z0-9][a-z0-9+.-]{1,63}"))) { "Invalid package name" }
        require(version.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+(?:[-+][0-9A-Za-z.-]+)?"))) { "Invalid package version" }
        require(manifest.optString("description").isNotBlank() && manifest.optString("description").length <= 500) { "Invalid package description" }
        require(manifest.optString("type", "data") == "data") { "NPK v1 accepts data packages only" }
        require(File(packageDir, "payload").isDirectory) { "Package directory must contain payload/" }
        val archive = zipPackage(packageDir)
        require(archive.size in 1..(64 * 1024 * 1024)) { "NPK archive must be <=64 MiB" }
        val path = "npk-repository/packages/$name/$version/$name.npk"
        val body = JSONObject().put("message", "Add NPK package $name $version")
            .put("content", Base64.encodeToString(archive, Base64.NO_WRAP)).put("branch", "main")
        val uploaded = requestJson("$API/repos/$OWNER/$REPO/contents/$path", "PUT", body, token)
        val dispatch = JSONObject().put("ref", "main").put("inputs", JSONObject().put("package_path", path))
        requestJson("$API/repos/$OWNER/$REPO/actions/workflows/npk-tigris-publish.yml/dispatches", "POST", dispatch, token, expected = 204)
        return listOf("Uploaded $name $version to GitHub.", "Tigris publication workflow dispatched.", "Check GitHub Actions for validation and publication status.")
    }

    private fun resolve(path: String): File {
        val target = if (path.startsWith("/")) File(path).canonicalFile else File(root, path).canonicalFile
        require(target.path == root.canonicalPath || target.path.startsWith(root.canonicalPath + File.separator)) {
            "Package directory must be inside the NEXORA workspace"
        }
        return target
    }

    private fun zipPackage(dir: File): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("nexora-package.json"))
            zip.write(File(dir, "nexora-package.json").readBytes())
            zip.closeEntry()
            addDirectory(zip, File(dir, "payload"), "payload")
        }
        return output.toByteArray()
    }

    private fun addDirectory(zip: ZipOutputStream, dir: File, prefix: String) {
        dir.listFiles()?.sortedBy { it.name }?.forEach { file ->
            val name = "$prefix/${file.name}"
            if (file.isDirectory) {
                zip.putNextEntry(ZipEntry("$name/")); zip.closeEntry()
                addDirectory(zip, file, name)
            } else if (file.isFile) {
                zip.putNextEntry(ZipEntry(name)); file.inputStream().use { it.copyTo(zip) }; zip.closeEntry()
            }
        }
    }

    private fun unzipRepository(bytes: ByteArray, destination: File) {
        java.util.zip.ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val out = File(destination, entry.name).canonicalFile
                require(out.path.startsWith(destination.canonicalPath + File.separator)) { "Unsafe path in GitHub archive" }
                if (entry.isDirectory) out.mkdirs() else {
                    out.parentFile?.mkdirs()
                    out.outputStream().use { output -> zip.copyTo(output) }
                }
                zip.closeEntry()
            }
        }
    }

    private fun postJson(url: String, body: JSONObject, token: String?): JSONObject =
        requestJson(url, "POST", body, token)

    private fun requestJson(url: String, method: String, body: JSONObject, token: String?, expected: Int? = null): JSONObject {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 15000
        connection.readTimeout = 30000
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("Content-Type", "application/json")
        connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        if (token != null) connection.setRequestProperty("Authorization", "Bearer $token")
        connection.doOutput = true
        connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        val status = connection.responseCode
        if (expected != null) {
            if (status != expected) error("GitHub API returned HTTP $status: ${connection.errorStream?.bufferedReader()?.readText().orEmpty()}")
            return JSONObject()
        }
        val stream = if (status in 200..299) connection.inputStream else connection.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (status !in 200..299) error("GitHub API returned HTTP $status: $text")
        return JSONObject(text)
    }

    private fun requestBytes(url: String, token: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.setRequestProperty("Authorization", "Bearer $token")
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        c.connectTimeout = 15000; c.readTimeout = 60000
        if (c.responseCode !in 200..299) error("Could not download GitHub repository archive (HTTP ${c.responseCode})")
        return c.inputStream.use { it.readBytes() }
    }

    private fun key(): javax.crypto.SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return generator.generateKey()
    }
    private fun saveToken(token: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(token.toByteArray(Charsets.UTF_8))
        val packed = cipher.iv + encrypted
        context.getSharedPreferences("nexora_npk", Context.MODE_PRIVATE).edit()
            .putString("token", Base64.encodeToString(packed, Base64.NO_WRAP)).apply()
    }
    private fun loadToken(): String {
        val packed = Base64.decode(context.getSharedPreferences("nexora_npk", Context.MODE_PRIVATE).getString("token", null)
            ?: error("Not logged in; run npk login first"), Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), javax.crypto.spec.GCMParameterSpec(128, packed.copyOfRange(0, 12)))
        return String(cipher.doFinal(packed.copyOfRange(12, packed.size)), Charsets.UTF_8)
    }
}
