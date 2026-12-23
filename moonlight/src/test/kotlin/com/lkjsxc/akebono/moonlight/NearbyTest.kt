package com.lkjsxc.akebono.moonlight

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NearbyTest {
    private fun bytes(text: String) = InetAddress.getByName(text).address
    private fun allows(peer: ByteArray, vararg own: String) =
        Nearby.allows(peer, own.map { Nearby.Prefix(bytes(it.substringBefore('/')), it.substringAfter('/').toInt()) })
    private fun allows(peer: String, vararg own: String) = allows(bytes(peer), *own)
    /** Java itself turns such an address into IPv4, so it is written out. */
    private fun mapped(ip4: String) = ByteArray(10) + byteArrayOf(-1, -1) + bytes(ip4)

    @Test fun ip4() {
        assertTrue(allows("192.168.1.77", "10.0.0.2/8", "192.168.1.5/24"))
        assertFalse(allows("192.168.2.77", "10.0.0.2/8", "192.168.1.5/24"))
        assertTrue(allows("172.20.10.14", "172.20.10.1/28"))
        assertFalse(allows("172.20.10.17", "172.20.10.1/28"))
        assertFalse(allows("192.168.1.77"))
    }

    @Test fun ip6() {
        assertTrue(allows("2001:db8:1:2::9", "2001:db8:1:2:aaaa::1/64"))
        assertFalse(allows("2001:db8:1:3::9", "2001:db8:1:2:aaaa::1/64"))
        assertTrue(allows("fe80::1234", "fe80::1/64"))
        assertFalse(allows("2001:db8:1:2::9", "192.168.1.5/24"))
    }

    @Test fun ip4WrittenAsIp6() {
        assertTrue(allows(mapped("192.168.1.77"), "192.168.1.5/24"))
        assertFalse(allows(mapped("192.168.2.77"), "192.168.1.5/24", "::1/128"))
        assertTrue(allows(mapped("127.0.0.1")))
    }

    @Test fun thisDevice() {
        assertTrue(allows("127.0.0.2"))
        assertTrue(allows("::1"))
        assertFalse(allows("::2"))
    }

    @Test fun anUnknownPrefixIsNobody() {
        assertFalse(allows("8.8.8.8", "192.168.1.5/0"))
        assertFalse(allows("8.8.8.8", "192.168.1.5/-1"))
        assertFalse(allows("8.8.8.8", "192.168.1.5/64"))
    }

    @Test fun mobileInterfaces() {
        assertTrue(Nearby.isMobile("rmnet_data0", setOf("rmnet_data0")))
        assertTrue(Nearby.isMobile("v4-rmnet_data0", setOf("rmnet_data0")))
        assertFalse(Nearby.isMobile("wlan0", setOf("rmnet_data0")))
    }

    @Test fun theListenerHangsUpOnOthers() {
        val handled = AtomicInteger()
        for (allowed in listOf(false, true)) {
            val socket = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
            Listener(socket, "test", { allowed }) { handled.incrementAndGet(); it.getOutputStream().write(7) }.use {
                Socket(socket.inetAddress, socket.localPort).use { client ->
                    client.soTimeout = 5000
                    assertEquals(if (allowed) 7 else -1, client.getInputStream().read())
                }
            }
        }
        assertEquals(1, handled.get())
    }
}
