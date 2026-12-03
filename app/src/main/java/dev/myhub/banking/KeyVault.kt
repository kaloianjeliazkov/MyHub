package dev.myhub.banking

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyFactory
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores the Enable Banking application private key (the .pem you downloaded when
 * registering the app) encrypted at rest with an AES key that lives in the Android
 * Keystore and never leaves it. Also signs the RS256 JWTs the API requires.
 */
class KeyVault(context: Context) {

    private val file = File(context.filesDir, "eb_private_key.bin")

    val hasKey: Boolean get() = file.exists()

    fun importPem(pem: String) {
        val der = pemToPkcs8(pem)
        // Validate before saving
        KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(der))
        val cipher = Cipher.getInstance(AES_MODE).apply { init(Cipher.ENCRYPT_MODE, wrappingKey()) }
        val encrypted = cipher.doFinal(der)
        file.writeBytes(byteArrayOf(cipher.iv.size.toByte()) + cipher.iv + encrypted)
        cachedToken = null
    }

    fun clear() {
        file.delete()
        cachedToken = null
    }

    private fun loadPrivateKey(): PrivateKey {
        check(hasKey) { "No private key imported yet" }
        val bytes = file.readBytes()
        val ivLen = bytes[0].toInt()
        val iv = bytes.copyOfRange(1, 1 + ivLen)
        val payload = bytes.copyOfRange(1 + ivLen, bytes.size)
        val cipher = Cipher.getInstance(AES_MODE).apply {
            init(Cipher.DECRYPT_MODE, wrappingKey(), GCMParameterSpec(128, iv))
        }
        val der = cipher.doFinal(payload)
        return KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(der))
    }

    // One token is reused for all requests until it's close to expiring (it's valid for an hour).
    private var cachedToken: String? = null
    private var cachedFor: String? = null
    private var cachedExp: Long = 0

    /** JWT per Enable Banking docs: RS256, kid = application id, iss/aud fixed, TTL ≤ 24h. */
    @Synchronized
    fun createJwt(appId: String, ttlSeconds: Long = 3600): String {
        val now = System.currentTimeMillis() / 1000
        cachedToken?.let { if (cachedFor == appId && cachedExp - now > 300) return it }
        val token = signJwt(appId, now, ttlSeconds)
        cachedToken = token
        cachedFor = appId
        cachedExp = now + ttlSeconds
        return token
    }

    private fun signJwt(appId: String, now: Long, ttlSeconds: Long): String {
        val header = """{"typ":"JWT","alg":"RS256","kid":"$appId"}"""
        val payload = """{"iss":"enablebanking.com","aud":"api.enablebanking.com","iat":$now,"exp":${now + ttlSeconds}}"""
        val enc = Base64.getUrlEncoder().withoutPadding()
        val signingInput = enc.encodeToString(header.toByteArray()) + "." + enc.encodeToString(payload.toByteArray())
        val sig = Signature.getInstance("SHA256withRSA").run {
            initSign(loadPrivateKey())
            update(signingInput.toByteArray())
            sign()
        }
        return signingInput + "." + enc.encodeToString(sig)
    }

    private fun wrappingKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
            generateKey()
        }
    }

    companion object {
        private const val ALIAS = "myhub_eb_wrapping_key"
        private const val AES_MODE = "AES/GCM/NoPadding"

        /** Accepts PKCS#8 ("BEGIN PRIVATE KEY") or PKCS#1 ("BEGIN RSA PRIVATE KEY"). */
        fun pemToPkcs8(pem: String): ByteArray {
            val isPkcs1 = pem.contains("BEGIN RSA PRIVATE KEY")
            require(pem.contains("PRIVATE KEY")) { "That doesn't look like a PEM private key" }
            val body = pem.lines()
                .filterNot { it.startsWith("-----") }
                .joinToString("")
                .replace("\\s".toRegex(), "")
            val der = Base64.getDecoder().decode(body)
            return if (isPkcs1) wrapPkcs1(der) else der
        }

        // PKCS#8 = SEQUENCE { INTEGER 0, SEQUENCE { OID rsaEncryption, NULL }, OCTET STRING pkcs1 }
        private fun wrapPkcs1(pkcs1: ByteArray): ByteArray {
            val version = byteArrayOf(0x02, 0x01, 0x00)
            val algId = byteArrayOf(
                0x30, 0x0D, 0x06, 0x09, 0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(),
                0x0D, 0x01, 0x01, 0x01, 0x05, 0x00,
            )
            val octet = tlv(0x04, pkcs1)
            return tlv(0x30, version + algId + octet)
        }

        private fun tlv(tag: Int, value: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(tag)
            val len = value.size
            when {
                len < 0x80 -> out.write(len)
                len <= 0xFF -> { out.write(0x81); out.write(len) }
                len <= 0xFFFF -> { out.write(0x82); out.write(len shr 8); out.write(len and 0xFF) }
                else -> { out.write(0x83); out.write(len shr 16); out.write((len shr 8) and 0xFF); out.write(len and 0xFF) }
            }
            out.write(value)
            return out.toByteArray()
        }
    }
}
