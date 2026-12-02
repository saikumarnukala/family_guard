package family.guard

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class DeviceStore(context: Context) {
    private val prefs = context.getSharedPreferences("familyguard", Context.MODE_PRIVATE)
    private val alias = "familyguard-device-token"
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    var token: String
        get() = runCatching {
            val saved = prefs.getString("token", null) ?: return ""
            val parts = saved.split(":")
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
            String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8)
        }.getOrDefault("")
        set(value) {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
            val ciphertext = Base64.encodeToString(cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
            prefs.edit { putString("token", "$iv:$ciphertext") }
        }
    var server: String
        get() = prefs.getString("server", "") ?: ""
        set(value) { prefs.edit { putString("server", value) } }
    var role: String
        get() = prefs.getString("role", "parent") ?: "parent"
        set(value) { prefs.edit { putString("role", value) } }
    var name: String
        get() = prefs.getString("name", "") ?: ""
        set(value) { prefs.edit { putString("name", value) } }
    var autoReconnect: Boolean
        get() = prefs.getBoolean("autoReconnect", true)
        set(value) { prefs.edit { putBoolean("autoReconnect", value) } }
    fun clear() { prefs.edit { clear() } }
}
