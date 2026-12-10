package it.smartparking.android.remote

import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.util.Base64

/**
 * Verifica Ed25519 dei pacchetti zone (BouncyCastle: l'API di piattaforma per Ed25519 non è
 * disponibile su tutte le versioni di Android supportate).
 */
object ZonePackVerifier {
    /** Prefisso DER di una SubjectPublicKeyInfo Ed25519 (OID 1.3.101.112). */
    private val SPKI_PREFIX = byteArrayOf(0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00)

    fun verify(publicKeyX509Base64: String, content: String, signatureBase64: String): Boolean = runCatching {
        val spki = Base64.getDecoder().decode(publicKeyX509Base64)
        require(spki.size == 44 && spki.copyOfRange(0, 12).contentEquals(SPKI_PREFIX)) { "chiave non Ed25519" }
        val signer = Ed25519Signer()
        signer.init(false, Ed25519PublicKeyParameters(spki, 12))
        val data = content.toByteArray(Charsets.UTF_8)
        signer.update(data, 0, data.size)
        signer.verifySignature(Base64.getDecoder().decode(signatureBase64))
    }.getOrDefault(false)
}
