package family.guard

import java.net.URI
import java.security.MessageDigest
import java.io.File

object UpdatePolicy {
    const val REPOSITORY = "saikumarnukala/family_guard"
    const val MAX_APK_BYTES = 200L * 1024 * 1024
    const val APK_NAME = "familyguard.apk"
    const val MANIFEST_NAME = "update.json"
    const val LATEST_URL = "https://api.github.com/repos/$REPOSITORY/releases/latest"

    fun validateAssetUrl(value: String, tag: String, fileName: String) {
        val uri = URI(value)
        require(tag.matches(Regex("v[0-9]+\\.[0-9]+\\.[0-9]+"))) { "Unsupported release tag" }
        require(uri.scheme == "https" && uri.host == "github.com" && uri.port == -1 && uri.rawUserInfo == null &&
            uri.rawQuery == null && uri.rawFragment == null &&
            uri.rawPath == "/$REPOSITORY/releases/download/$tag/$fileName") { "Update address is not an official FamilyGuard release" }
    }

    fun validateManifest(versionCode: Long, versionName: String, tag: String, minSdk: Int, size: Long, sha256: String) {
        require(versionCode > 0 && versionName.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+")) && tag == "v$versionName") { "Invalid update version" }
        require(minSdk >= 29 && size in 1..MAX_APK_BYTES && sha256.matches(Regex("[a-fA-F0-9]{64}"))) { "Invalid update metadata" }
    }

    fun verifyChecksum(file: File, expected: String) {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
        require(actual.equals(expected, ignoreCase = true)) { "Update checksum does not match. Download it again." }
    }
}
