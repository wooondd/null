package it.smartparking.android

import it.smartparking.android.remote.ZonePackVerifier
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** La firma prodotta dal backend (JDK, Ed25519) deve essere verificata dall'app (BouncyCastle). */
class ZonePackVerifierTest {
    private val kp = KeyPairGenerator.getInstance("Ed25519").genKeyPair()
    private val pub = Base64.getEncoder().encodeToString(kp.public.encoded)
    private fun sign(s: String) = Base64.getEncoder().encodeToString(
        Signature.getInstance("Ed25519").apply { initSign(kp.private); update(s.toByteArray()) }.sign(),
    )

    @Test fun acceptsValidSignature() {
        val content = """{"packId":"P1","zones":[]}"""
        assertTrue(ZonePackVerifier.verify(pub, content, sign(content)))
    }

    @Test fun rejectsTamperedContentWrongKeyAndGarbage() {
        val content = """{"packId":"P1","centsPerHour":120}"""
        val sig = sign(content)
        assertFalse(ZonePackVerifier.verify(pub, content.replace("120", "1"), sig))
        val other = Base64.getEncoder().encodeToString(KeyPairGenerator.getInstance("Ed25519").genKeyPair().public.encoded)
        assertFalse(ZonePackVerifier.verify(other, content, sig))
        assertFalse(ZonePackVerifier.verify("non-base64!", content, sig))
        assertFalse(ZonePackVerifier.verify(pub, content, "AAAA"))
    }
}
