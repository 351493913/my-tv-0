package com.lizongying.mytv0.requests

import okhttp3.Dns
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap


class DnsCache : Dns {
    private data class Entry(
        val addresses: List<InetAddress>,
        val expireAt: Long
    )

    private val dnsCache = ConcurrentHashMap<String, Entry>()

    override fun lookup(hostname: String): List<InetAddress> {
        if (hostname.isEmpty()) {
            return Dns.SYSTEM.lookup(hostname)
        }

        val now = System.currentTimeMillis()
        dnsCache[hostname]?.let {
            if (now < it.expireAt) {
                return it.addresses
            }
        }

        val ipv4Addresses = mutableListOf<InetAddress>()
        val ipv6Addresses = mutableListOf<InetAddress>()

        val resolved = try {
            InetAddress.getAllByName(hostname)
        } catch (e: UnknownHostException) {
            // 解析失败时退回旧缓存，避免网络抖动直接导致播放中断
            dnsCache[hostname]?.addresses?.let { return it }
            throw e
        }

        for (address in resolved) {
            if (address is Inet4Address) {
                ipv4Addresses.add(address)
            } else if (address is Inet6Address) {
                ipv6Addresses.add(address)
            }
        }

        // IPv4 优先，避免 IPv6 不通时额外等待超时
        val addressesNew = ipv4Addresses + ipv6Addresses

        if (addressesNew.isNotEmpty()) {
            dnsCache[hostname] = Entry(addressesNew, now + TTL_MS)
        }

        return addressesNew
    }

    companion object {
        // DNS 缓存 10 分钟，过期后重新解析，避免直播源域名换 IP 后一直连旧地址
        private const val TTL_MS = 10 * 60 * 1000L
    }
}
