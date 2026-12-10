package it.smartparking.backend

import it.smartparking.core.api.*

import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Cifratura applicativa dei dati personali (targa) con AES-256-GCM. */
class DataCipher(keyBase64: String) {
    private val key = SecretKeySpec(Base64.getDecoder().decode(keyBase64).also { require(it.size == 32) { "DATA_KEY deve essere di 32 byte" } }, "AES")
    private val random = SecureRandom()

    fun encrypt(plain: String): String {
        val iv = ByteArray(12).also(random::nextBytes)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv)) }
        return Base64.getEncoder().encodeToString(iv + c.doFinal(plain.toByteArray()))
    }

    fun decrypt(encoded: String): String {
        val b = Base64.getDecoder().decode(encoded)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, b, 0, 12)) }
        return String(c.doFinal(b, 12, b.size - 12))
    }

    /** Impronta deterministica (HMAC) per vincoli di unicità senza decifrare. */
    fun fingerprint(value: String): String {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key.encoded, "HmacSHA256")) }
        return Base64.getEncoder().encodeToString(mac.doFinal(value.toByteArray()))
    }
}

object Hashing {
    fun sha256(s: String): String = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(MessageDigest.getInstance("SHA-256").digest(s.toByteArray()))

    fun randomToken(bytes: Int = 32): String = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(ByteArray(bytes).also(SecureRandom()::nextBytes))
}

/**
 * Firma Ed25519 dei pacchetti zone: il dispositivo verifica l'origine prima di usarli.
 * Senza chiavi configurate ne genera una coppia effimera (solo sviluppo: vietato in produzione).
 */
class ZoneSigner(privateKeyB64: String?, publicKeyB64: String?) {
    private val privateKey: PrivateKey
    val publicKey: PublicKey

    init {
        val kf = KeyFactory.getInstance("Ed25519")
        if (privateKeyB64 != null && publicKeyB64 != null) {
            privateKey = kf.generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(privateKeyB64)))
            publicKey = kf.generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(publicKeyB64)))
        } else {
            val kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
            privateKey = kp.private
            publicKey = kp.public
        }
    }

    val publicKeyBase64: String get() = Base64.getEncoder().encodeToString(publicKey.encoded)
    val keyId: String = Hashing.sha256(publicKeyBase64).take(16)

    fun sign(content: String): String = Base64.getEncoder().encodeToString(
        Signature.getInstance("Ed25519").apply { initSign(privateKey); update(content.toByteArray()) }.sign(),
    )

    companion object {
        fun verify(publicKeyBase64: String, content: String, signatureBase64: String): Boolean {
            val pub = KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(publicKeyBase64)))
            return Signature.getInstance("Ed25519").apply { initVerify(pub); update(content.toByteArray()) }
                .verify(Base64.getDecoder().decode(signatureBase64))
        }
    }
}
