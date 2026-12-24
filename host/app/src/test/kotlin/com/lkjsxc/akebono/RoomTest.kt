package com.lkjsxc.akebono

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RoomTest {
    private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    /** The first vectors of BIP-340's own list. */
    @Test fun signsAsRelaysAsk() {
        for ((secret, aux, message, signature) in listOf(
            listOf("0000000000000000000000000000000000000000000000000000000000000003", "0".repeat(64), "0".repeat(64),
                "E907831F80848D1069A5371B402410364BDF1C5F8307B0084C55F1CE2DCA821525F66A4A85EA8B71E482A74F382D2CE5EBEEE8FDB2172F477DF4900D310536C0"),
            listOf("B7E151628AED2A6ABF7158809CF4F3C762E7160F38B4DA56A784D9045190CFEF", "0".repeat(63) + "1", "243F6A8885A308D313198A2E03707344A4093822299F31D0082EFA98EC4E6C89",
                "6896BD60EEAE296DB48A229FF71DFE071BDE413E6D43F917DC8DCF8C78DE33418906D11AC976ABCCB20B091292BFF4EA897EFCB639EA871CFA95F6DE339E4B0A"),
        )) assertEquals(signature.lowercase(), Nostr.hex(Nostr.Signer(bytes(secret)).sign(bytes(message), bytes(aux))))
    }

    @Test fun onlyTheSameRoomAndTopicOpenAMessage() {
        val room = Room.of(ByteArray(16) { 7 }, "viewer")
        val sealed = room.seal(room.topic, "someone-else", listOf(JSONObject().put("k", "hello"), JSONObject().put("k", "ice")))
        assertEquals(listOf("hello", "ice"), room.unseal(room.topic, sealed)!!.bodies.map { it.getString("k") })
        assertNull(room.unseal(room.topicOf("someone-else"), sealed))
        assertNull(Room.of(ByteArray(16) { 7 }, "other").unseal(room.topic, sealed))
        assertNull(room.unseal(room.topic, sealed.dropLast(4) + "AAAA"))
        assertNull(room.unseal(room.topic, "x"))
    }

    /** web/relays.js seals the same way: tools/relays.test.mjs opens this and made the other. */
    @Test fun agreesWithTheViewer() {
        val room = Room.of(ByteArray(16) { it.toByte() }, "viewer")
        assertEquals(TOPIC, room.topic)
        assertEquals("あ", room.unseal(room.topic, FROM_VIEWER)!!.bodies.single().getString("k"))
    }

    @Test fun relayPasswordsExpire() {
        val server = OwnRelay.turn("turn:example.org:3478", "secret", 0, "me")
        assertEquals("43200:me", server.getString("username"))
        assertEquals(PASSWORD, server.getString("credential"))
        for (good in listOf("turn:example.org:3478", "turns:example.org:443?transport=tcp", "0123456789abcdef0123456789abcdef")) assertTrue(good, OwnRelay.accepts(good))
        for (bad in listOf("", "https://example.org", "example.org:3478", "turn:")) assertFalse(bad, OwnRelay.accepts(bad))
    }

    private companion object {
        const val TOPIC = "03bf775994e4cd56398834170c326997045783ce7cf1cc4936f20b16eeec072b"
        const val FROM_VIEWER = "HxP4jAGJVtc7K20KSKV3UsjaMdeUiYxTkMhsD7mxXEGkZfj9eh8FeK889k81PgwaBUxplhZjOc5PjO21Cpq2NW483POFn4mnAaM"
        const val PASSWORD = "fbSl+kb6tryJ821riAPHitPeMOo="
    }
}
