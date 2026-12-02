package family.guard

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class UpdatePolicyTest {
    @Test fun onlyExactOfficialReleaseAssetsAreAccepted() {
        UpdatePolicy.validateAssetUrl("https://github.com/saikumarnukala/family_guard/releases/download/v0.3.0/familyguard.apk", "v0.3.0", "familyguard.apk")
        val rejected = listOf(
            "http://github.com/saikumarnukala/family_guard/releases/download/v0.3.0/familyguard.apk",
            "https://github.com.evil.example/saikumarnukala/family_guard/releases/download/v0.3.0/familyguard.apk",
            "https://github.com/another/repo/releases/download/v0.3.0/familyguard.apk",
            "https://github.com/saikumarnukala/family_guard/releases/download/v0.2.0/familyguard.apk",
            "https://user@github.com/saikumarnukala/family_guard/releases/download/v0.3.0/familyguard.apk",
            "https://github.com/saikumarnukala/family_guard/releases/download/v0.3.0/familyguard.apk?redirect=evil",
            "https://github.com:8443/saikumarnukala/family_guard/releases/download/v0.3.0/familyguard.apk"
        )
        for (url in rejected) assertThrows(IllegalArgumentException::class.java) { UpdatePolicy.validateAssetUrl(url, "v0.3.0", "familyguard.apk") }
    }
    @Test fun invalidAndMismatchedMetadataCannotAuthorizeAnUpdate() {
        val digest = "a".repeat(64)
        UpdatePolicy.validateManifest(3, "0.3.0", "v0.3.0", 29, 100, digest)
        assertThrows(IllegalArgumentException::class.java) { UpdatePolicy.validateManifest(3, "0.3.0", "v0.4.0", 29, 100, digest) }
        assertThrows(IllegalArgumentException::class.java) { UpdatePolicy.validateManifest(3, "0.3.0", "v0.3.0", 29, UpdatePolicy.MAX_APK_BYTES + 1, digest) }
        assertThrows(IllegalArgumentException::class.java) { UpdatePolicy.validateManifest(3, "0.3.0", "v0.3.0", 29, 100, "short") }
        assertThrows(IllegalArgumentException::class.java) { UpdatePolicy.validateManifest(0, "0.3.0", "v0.3.0", 29, 100, digest) }
    }
    @Test fun corruptedDownloadIsRejectedEvenWithTheRightFileName() {
        val file = File.createTempFile("familyguard-update", ".apk")
        try {
            file.writeText("abc")
            val hash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
            UpdatePolicy.verifyChecksum(file, hash)
            file.appendText("tampered")
            assertThrows(IllegalArgumentException::class.java) { UpdatePolicy.verifyChecksum(file, hash) }
        } finally { file.delete() }
    }
}
