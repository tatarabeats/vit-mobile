package com.shunp.vitmobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.InetAddress

class PcSttNetworkTest {
    @Test
    fun orderAddressesPrioritizesHealthyIpv4GoodIpAndExpiresCooldown() {
        var now = 1_000_000L
        val dns = PcSttDns(clockMs = { now })

        val ip1 = InetAddress.getByName("103.84.155.153")
        val ip2 = InetAddress.getByName("103.84.155.217")
        val ipv6 = InetAddress.getByName("2403:2500:400:20::25a")

        // 1. IPv4 が IPv6 より優先される
        val initial = dns.orderAddresses(listOf(ipv6, ip1, ip2), now)
        assertEquals(listOf(ip1, ip2, ipv6), initial)

        // 2. markBad(ip1) で ip1 が末尾へ退避し ip2 が先頭になる
        dns.markBad(ip1.hostAddress!!, now)
        val afterBad1 = dns.orderAddresses(listOf(ipv6, ip1, ip2), now)
        assertEquals(listOf(ip2, ipv6, ip1), afterBad1)

        // 3. markGood(ip2) で ip2 が先頭固定される
        dns.markGood(ip2.hostAddress!!)
        assertEquals(ip2.hostAddress, dns.lastGoodIp)
        now += PcSttDns.BAD_IP_TTL_MS + 1L // ip1 のクールダウンが切れても ip2 優先
        val pinnedGood = dns.orderAddresses(listOf(ipv6, ip1, ip2), now)
        assertEquals(listOf(ip2, ip1, ipv6), pinnedGood)

        // 4. markBad(ip2) で lastGoodIp が解除され ip1 へ切り替わる
        dns.markBad(ip2.hostAddress!!, now)
        assertNull(dns.lastGoodIp)
        val failover = dns.orderAddresses(listOf(ipv6, ip1, ip2), now)
        assertEquals(listOf(ip1, ipv6, ip2), failover)

        // 5. 10分経過後に不良 IP のクールダウンが自動解除される
        now += PcSttDns.BAD_IP_TTL_MS + 1L
        val recovered = dns.orderAddresses(listOf(ipv6, ip2, ip1), now)
        assertEquals(listOf(ip2, ip1, ipv6), recovered)
    }
}
