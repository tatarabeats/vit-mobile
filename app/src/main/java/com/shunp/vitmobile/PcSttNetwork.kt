package com.shunp.vitmobile

import android.util.Log
import okhttp3.Call
import okhttp3.Connection
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Tailscale Funnel の複数リレー IP のうち、TLS 無応答になる不良 IP を一時退避し、
 * 直近で疎通できた最速 IPv4 を優先して返す DNS。
 */
class PcSttDns(
    private val systemDns: Dns = Dns.SYSTEM,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) : Dns {
    companion object {
        internal const val BAD_IP_TTL_MS = 600_000L
    }

    private val badUntilMs = ConcurrentHashMap<String, Long>()
    @Volatile
    var lastGoodIp: String? = null
        private set

    override fun lookup(hostname: String): List<InetAddress> =
        orderAddresses(systemDns.lookup(hostname))

    internal fun orderAddresses(
        addrs: List<InetAddress>,
        nowMs: Long = clockMs()
    ): List<InetAddress> {
        val good = lastGoodIp
        return addrs.sortedWith(
            compareBy<InetAddress>(
                { addr ->
                    val ip = addr.hostAddress.orEmpty()
                    val bad = (badUntilMs[ip] ?: 0L) > nowMs
                    when {
                        !bad && good != null && ip == good -> 0
                        !bad && addr is Inet4Address -> 1
                        !bad -> 2
                        addr is Inet4Address -> 3
                        else -> 4
                    }
                }
            )
        )
    }

    fun markGood(ip: String) {
        if (ip.isBlank()) return
        badUntilMs.remove(ip)
        lastGoodIp = ip
    }

    fun markBad(ip: String, nowMs: Long = clockMs()) {
        if (ip.isBlank()) return
        badUntilMs[ip] = nowMs + BAD_IP_TTL_MS
        if (lastGoodIp == ip) {
            lastGoodIp = null
        }
    }
}

object PcSttNetwork {
    private const val TAG = "VIT"
    private const val PREWARM_FRESH_MS = 20_000L

    val dns = PcSttDns()

    private val probeExecutor = Executors.newCachedThreadPool { r ->
        Thread(r, "vit-pc-probe").apply { isDaemon = true }
    }
    private val probeLock = Any()
    @Volatile
    private var lastWarmAtMs = 0L

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(1500, TimeUnit.MILLISECONDS)
            .readTimeout(6000, TimeUnit.MILLISECONDS)
            .writeTimeout(5000, TimeUnit.MILLISECONDS)
            .callTimeout(10_000, TimeUnit.MILLISECONDS)
            .dns(dns)
            .eventListenerFactory {
                object : EventListener() {
                    override fun connectFailed(
                        call: Call,
                        inetSocketAddress: InetSocketAddress,
                        proxy: Proxy,
                        protocol: okhttp3.Protocol?,
                        ioe: IOException
                    ) {
                        inetSocketAddress.address?.hostAddress?.let { dns.markBad(it) }
                    }

                    override fun connectionAcquired(call: Call, connection: Connection) {
                        connection.route().socketAddress.address?.hostAddress?.let { dns.markGood(it) }
                    }
                }
            }
            .build()
    }

    private val probeBaseClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(1500, TimeUnit.MILLISECONDS)
            .readTimeout(2500, TimeUnit.MILLISECONDS)
            .writeTimeout(2000, TimeUnit.MILLISECONDS)
            .callTimeout(3000, TimeUnit.MILLISECONDS)
            .build()
    }

    fun ensureBestIpBlocking(url: String, token: String, timeoutMs: Long = 2800L): String? {
        dns.lastGoodIp?.let { return it }
        synchronized(probeLock) {
            dns.lastGoodIp?.let { return it }
            val host = try { url.toHttpUrl().host } catch (_: Exception) { return null }
            val rawAddrs = try { Dns.SYSTEM.lookup(host) } catch (_: Exception) { return null }
            val v4 = rawAddrs.filterIsInstance<Inet4Address>()
            val cands = (if (v4.isNotEmpty()) v4 else rawAddrs).take(4)
            if (cands.isEmpty()) return null

            val t0 = System.currentTimeMillis()
            val winner = AtomicReference<String?>(null)
            val latch = CountDownLatch(1)
            val remaining = CountDownLatch(cands.size)

            for (addr in cands) {
                val ip = addr.hostAddress ?: continue
                probeExecutor.execute {
                    try {
                        val c = probeBaseClient.newBuilder()
                            .dns(object : Dns {
                                override fun lookup(hostname: String): List<InetAddress> = listOf(addr)
                            })
                            .build()
                        val reqBuilder = Request.Builder()
                            .url(url)
                            .header("User-Agent", "VitMobile/0.1")
                        if (token.isNotBlank()) {
                            reqBuilder.header("Authorization", "Bearer $token")
                        }
                        c.newCall(reqBuilder.build()).execute().use {
                            if (winner.compareAndSet(null, ip)) {
                                dns.markGood(ip)
                                Log.d(TAG, "pc-stt best ip=$ip (${System.currentTimeMillis() - t0}ms)")
                                latch.countDown()
                            }
                        }
                    } catch (_: Exception) {
                        if (winner.get() != ip) {
                            dns.markBad(ip)
                        }
                    } finally {
                        remaining.countDown()
                        if (remaining.count == 0L) {
                            latch.countDown()
                        }
                    }
                }
            }
            try {
                latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {}
            return winner.get() ?: dns.lastGoodIp
        }
    }

    fun prewarm(url: String, token: String) {
        val now = System.currentTimeMillis()
        if (now - lastWarmAtMs < PREWARM_FRESH_MS && dns.lastGoodIp != null) return
        ensureBestIpBlocking(url, token)
        try {
            val reqBuilder = Request.Builder()
                .url(url)
                .header("User-Agent", "VitMobile/0.1")
            if (token.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer $token")
            }
            client.newCall(reqBuilder.build()).execute().use {
                lastWarmAtMs = System.currentTimeMillis()
            }
        } catch (_: Exception) {}
    }

    fun prewarmAsync(url: String, token: String) {
        probeExecutor.execute {
            try {
                prewarm(url, token)
            } catch (_: Throwable) {}
        }
    }
}
