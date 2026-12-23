package com.lkjsxc.akebono

import com.lkjsxc.akebono.stream.Keys
import org.junit.Assert.assertEquals
import org.junit.Test

class KeysTest {
    @Test fun typesTheUsLayout() {
        assertEquals("aA1!;:/?", listOf(0x41 to false, 0x41 to true, 0x31 to false, 0x31 to true, 0xba to false, 0xba to true, 0xbf to false, 0xbf to true)
            .map { (code, shift) -> Keys.typed(code, shift) }.joinToString(""))
        assertEquals(null, Keys.typed(0x0d, false))
        assertEquals(66, Keys.android(0x0d))
        assertEquals(29, Keys.android(0x41))
    }
}
