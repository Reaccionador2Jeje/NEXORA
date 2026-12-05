package dev.atdev.nexora

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class NpkRemotePackage(
    val name: String,
    val version: String,
    val description: String,
    val architecture: String,
    val url: String,
    val filename: String,
    val size: Long,
    val sha256: String
)

/** Read-only GitHub-backed NPK client. Downloads are never installed or executed. */
class NpkRepositoryClient(
    private val indexUrl: String = "https://nexora-npk-api.cristopheriguaran-7.workers.dev/api/v1/index"
) {
    fun listPackages(): List<NpkRemotePackage> {
        val connection = openHttps(indexUrl)
        try {
            connection.connectTimeout = 15000
            connection.readTimeout = 20000
            require(connection.responseCode == HttpURLConnection.HTTP_OK) { "catalog HTTP ${connection.responseCode}" }
            val root = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            require(root.optInt("schemaVersion") == 1) { "unsupported NPK catalog schema" }
            val array = root.getJSONArray("packages")
            return (0 until array.length()).map { index ->
                val item = array.getJSONObject(index)
                val artifact = item.getJSONObject("artifact")
                val artifactUrl = artifact.getString("url")
                validateArtifactUrl(artifactUrl)
                val filename = artifact.getString("filename")
                require(filename.matches(Regex("[A-Za-z0-9._+-]+\\.npk"))) { "invalid artifact filename" }
                val size = artifact.getLong("size")
                require(size in 1L..MAX_PACKAGE_SIZE) { "package size is outside the 64 MiB limit" }
                val hash = artifact.getString("sha256").lowercase()
                require(hash.matches(Regex("[a-f0-9]{64}"))) { "invalid SHA-256 metadata" }
                NpkRemotePackage(
                    name = item.getString("name"),
                    version = item.getString("version"),
                    description = item.getString("description"),
                    architecture = item.getString("architecture"),
                    url = artifactUrl,
                    filename = filename,
                    size = size,
                    sha256 = hash
                )
            }
        } finally {
            connection.disconnect()
        }
    }

    fun download(pkg: NpkRemotePackage, destinationDirectory: File): File {
        validateArtifactUrl(pkg.url)
        require(pkg.size in 1L..MAX_PACKAGE_SIZE)
        destinationDirectory.mkdirs()
        val destination = File(destinationDirectory, pkg.filename)
        val temporary = File(destinationDirectory, pkg.filename + ".part")
        val connection = openHttps(pkg.url)
        try {
            connection.connectTimeout = 20000
            connection.readTimeout = 30000
            connection.instanceFollowRedirects = true
            require(connection.responseCode == HttpURLConnection.HTTP_OK) { "artifact HTTP ${connection.responseCode}" }
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            connection.inputStream.use { input ->
                FileOutputStream(temporary).use { output ->
                    val buffer = ByteArray(16384)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= pkg.size && total <= MAX_PACKAGE_SIZE) { "download exceeds declared size" }
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                    output.fd.sync()
                }
            }
            require(total == pkg.size) { "size mismatch: expected ${pkg.size}, received $total" }
            val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
            require(actualHash == pkg.sha256) { "SHA-256 mismatch; package rejected" }
            if (destination.exists()) require(destination.delete()) { "cannot replace previous package" }
            require(temporary.renameTo(destination)) { "cannot finalize downloaded package" }
            return destination
        } catch (error: Exception) {
            temporary.delete()
            throw error
        } finally {
            connection.disconnect()
        }
    }

    private fun openHttps(address: String): HttpURLConnection {
        val url = URL(address)
        require(url.protocol == "https") { "HTTPS is required" }
        return (url.openConnection() as HttpURLConnection).apply {
            setRequestProperty("Accept", "application/json, application/octet-stream")
            setRequestProperty("User-Agent", "NEXORA-NPK/1")
        }
    }

    private fun validateArtifactUrl(address: String) {
        val url = URL(address)
        require(url.protocol == "https") { "artifact must use HTTPS" }
        require(url.host.lowercase() in ALLOWED_ARTIFACT_HOSTS) { "artifact host is not an approved GitHub Releases host" }
    }

    companion object {
        private const val MAX_PACKAGE_SIZE = 64L * 1024L * 1024L
        private val ALLOWED_ARTIFACT_HOSTS = setOf(
            "github.com",
            "release-assets.githubusercontent.com",
            "objects.githubusercontent.com"
        )
    }
}
