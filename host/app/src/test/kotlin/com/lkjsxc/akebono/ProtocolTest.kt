package com.lkjsxc.akebono

import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec

class ProtocolTest {
    @Test fun signatureFormsConvertBothWays() {
        val pair = KeyPairGenerator.getInstance("EC").run { initialize(ECGenParameterSpec("secp256r1")); generateKeyPair() }
        repeat(500) { // Enough to meet short and high-bit integers.
            val text = "message $it".toByteArray()
            val der = Signature.getInstance("SHA256withECDSA").run { initSign(pair.private); update(text); sign() }
            val again = Protocol.rawToDer(Protocol.derToRaw(der))
            assertArrayEquals(der, again)
        }
    }

    @Test fun invitationWorksOnceAndExpires() {
        val secret = Protocol.unb64(Pairing.open(0))
        val proof = Protocol.b64(Protocol.pairProof(secret, "n", "viewer"))
        assertNull(Pairing.redeem(proof, "n", "someone else", 1))
        assertNull(Pairing.redeem(proof, "another nonce", "viewer", 1))
        assertEquals(Room.of(secret).topic, Pairing.room(1)!!.topic)
        val kept = Pairing.redeem(proof, "n", "viewer", 1)!!
        assertArrayEquals(Room.of(secret, "viewer").secret, kept.secret)
        assertNull(Pairing.room(1))
        assertNull(Pairing.redeem(proof, "n", "viewer", 1))
        val late = Protocol.unb64(Pairing.open(0))
        assertNull(Pairing.redeem(Protocol.b64(Protocol.pairProof(late, "n", "v")), "n", "v", Pairing.LIFETIME_MS + 1))
    }

    @Test fun hostIdIsWhatTheViewerComputes() {
        // base32(sha256("akebono")) from an independent tool, first 26 characters.
        assertEquals(EXPECTED_ID, Protocol.hostId("akebono".toByteArray()))
    }

    private companion object { const val EXPECTED_ID = "vinbrjs7bdxumwwaqqtbetmez5" }
}
