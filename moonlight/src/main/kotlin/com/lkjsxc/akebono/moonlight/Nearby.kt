package com.lkjsxc.akebono.moonlight

import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Who may connect at all. The picture is not encrypted and a phone often has a public IPv6 address, so only this device itself
 * and the networks it is directly part of are answered.
 */
internal object Nearby {
    class Prefix(val address: ByteArray, val length: Int)

    fun allows(peer: ByteArray, own: List<Prefix>): Boolean {
        val from = plain(peer)
        if (from.size == 4 && from[0].toInt() == 127) return true
        if (from.size == 16 && from.last().toInt() == 1 && (0 until 15).all { from[it].toInt() == 0 }) return true
        return own.any { near ->
            // A length of 0 would be everybody; Java also reports odd lengths when it does not know.
            near.address.size == from.size && near.length in 1..from.size * 8 && (0 until near.length).all { bit(from, it) == bit(near.address, it) }
        }
    }

    /** Asked for each connection, because networks come and go. [mobile] names the interfaces that lead to a mobile network. */
    fun allows(peer: InetAddress, mobile: Set<String>): Boolean = allows(peer.address, runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !isMobile(it.name, mobile) }
            .flatMap { it.interfaceAddresses }.map { Prefix(it.address.address, it.networkPrefixLength.toInt()) }
    }.getOrDefault(emptyList()))

    /** Android puts IPv4 over an IPv6-only network on an interface of its own, named after the real one. */
    fun isMobile(name: String, mobile: Set<String>) = name in mobile || name.removePrefix("v4-") in mobile

    /** An IPv4 address written as IPv6 (::ffff:a.b.c.d) is the IPv4 address. */
    private fun plain(a: ByteArray) =
        if (a.size == 16 && (0 until 10).all { a[it].toInt() == 0 } && a[10].toInt() == -1 && a[11].toInt() == -1) a.copyOfRange(12, 16) else a

    private fun bit(a: ByteArray, at: Int) = a[at / 8].toInt() shr (7 - at % 8) and 1
}
