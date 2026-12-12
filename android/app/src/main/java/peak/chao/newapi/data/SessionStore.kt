package peak.chao.newapi.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Only the refresh credential is persisted. Its authenticated data binds the full server path. */
class SessionStore(context: Context) {
    private val prefs = context.getSharedPreferences("gateway", Context.MODE_PRIVATE)
    val address get() = prefs.getString("server", null)
    private val key: SecretKey get() {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("new-api.session", null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance("AES", "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder("new-api.session", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        return generator.generateKey()
    }

    @Synchronized fun select(server: Server) {
        if (!prefs.edit().clear().putString("server", server.address).commit()) throw ApiError(Problem.STORAGE)
    }

    @Synchronized fun save(server: Server, renewal: Renewal?) {
        if (address != server.address) return
        val editor = prefs.edit().remove("session")
        if (renewal != null) {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD(server.address.toByteArray())
            val data = JSONObject().put("sid", renewal.sid).put("cookie", renewal.cookie).toString()
            editor.putString("session", (cipher.iv + cipher.doFinal(data.toByteArray())).toByteString().base64())
        }
        if (!editor.commit()) throw ApiError(Problem.STORAGE)
    }

    @Synchronized fun load(server: Server): Renewal? {
        if (address != server.address) return null
        val encoded = prefs.getString("session", null) ?: return null
        return try {
            val bytes = requireNotNull(encoded.decodeBase64()).toByteArray()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
            cipher.updateAAD(server.address.toByteArray())
            val json = JSONObject(String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8))
            Renewal(json.getString("sid"), json.getString("cookie"))
        } catch (_: Exception) {
            save(server, null)
            null
        }
    }
}
