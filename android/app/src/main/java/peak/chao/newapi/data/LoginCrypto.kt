package peak.chao.newapi.data

import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import java.security.KeyFactory
import java.security.SecureRandom
import java.security.interfaces.RSAPublicKey
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

/** Matches the web client's RSA-OAEP and long-password v2 envelope. */
internal fun encryptedPassword(password: String, pem: String, kid: String): String {
    val der = pem.removePrefix("-----BEGIN PUBLIC KEY-----").substringBefore("-----END PUBLIC KEY-----")
        .decodeBase64()?.toByteArray() ?: throw ApiError(Problem.RESPONSE)
    val publicKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(der)) as RSAPublicKey
    if (publicKey.modulus.bitLength() !in 2048..8192 || kid.isBlank()) throw ApiError(Problem.RESPONSE)
    val bytes = password.toByteArray()
    val hybrid = bytes.size > publicKey.modulus.bitLength() / 8 - 66
    val label = if (hybrid) "password-v2".toByteArray() else byteArrayOf()
    val rsa = Cipher.getInstance("RSA/ECB/OAEPPadding")
    rsa.init(Cipher.ENCRYPT_MODE, publicKey, OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified(label)))
    if (!hybrid) return rsa.doFinal(bytes).toByteString().base64()
    val random = SecureRandom()
    val secret = ByteArray(32).also(random::nextBytes)
    val nonce = ByteArray(12).also(random::nextBytes)
    val aes = Cipher.getInstance("AES/GCM/NoPadding")
    aes.init(Cipher.ENCRYPT_MODE, SecretKeySpec(secret, "AES"), GCMParameterSpec(128, nonce))
    aes.updateAAD("password-v2:$kid".toByteArray())
    return listOf("v2", rsa.doFinal(secret).toByteString().base64(), nonce.toByteString().base64(),
        aes.doFinal(bytes).toByteString().base64()).joinToString(".")
}
