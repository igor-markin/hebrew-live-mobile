package com.markin.hebrewlive.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbStream
import org.bouncycastle.asn1.x509.X509Name
import org.bouncycastle.x509.X509V3CertificateGenerator
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference

/**
 * The app's own adb client: Wireless debugging on this phone, without Shizuku or a computer.
 *
 * Pairing (once): the six digits from «Подключить устройство с кодом» ([PairingService]). After that the phone
 * trusts this app's key, and [connect] finds the TLS port through mDNS and opens an adb session to adbd on the
 * phone itself. The session runs `shell:` commands as the shell user (uid 2000): [com.markin.hebrewlive.shell.ShellLink]
 * starts the call-audio process with it.
 *
 * Android 17 on Pixel always shows apps `adb_enabled` = 0 (redacted setting), so nothing here reads it: the only
 * test of «is it on» is whether mDNS finds the port and the connection opens.
 */
object Adb {
    private const val TAG = "HebrewLiveAdb"
    const val PAIRING = "_adb-tls-pairing._tcp"
    const val CONNECT = "_adb-tls-connect._tcp"

    /** libadb's open() may wait forever holding its lock: every call goes through this pool with a time limit. */
    private val io = Executors.newCachedThreadPool { r -> Thread(r, "adb-io").apply { isDaemon = true } }
    @Volatile private var manager: Manager? = null

    private fun manager(context: Context): Manager =
        manager ?: synchronized(this) { manager ?: Manager(context.applicationContext).also { manager = it } }

    fun isPaired(context: Context): Boolean = prefs(context).getBoolean("paired", false)

    fun forgetPairing(context: Context) {
        prefs(context).edit().putBoolean("paired", false).apply()
    }

    private fun prefs(context: Context) = context.getSharedPreferences("adb", Context.MODE_PRIVATE)

    /** Pairs with the code shown in Wireless debugging; [host] and [port] come from mDNS. Throws on failure. */
    fun pair(context: Context, host: String, port: Int, code: String) {
        val m = manager(context)
        val hosts = listOf(host, "127.0.0.1").distinct()
        var last: Throwable? = null
        for (h in hosts) {
            try {
                limited(15_000) { m.pair(h, port, code) }
                prefs(context).edit().putBoolean("paired", true).apply()
                Log.i(TAG, "paired at $h:$port")
                return
            } catch (e: Throwable) {
                last = unwrap(e)
                Log.w(TAG, "pair at $h:$port", last)
                // a wrong code is wrong on every address (libadb: SPAKE2 exchange failed)
                if (wrongCode(last)) break
            }
        }
        throw last ?: IllegalStateException("pairing failed")
    }

    /**
     * An open adb session to this phone, or an exception saying why not (Wireless debugging off: no port found).
     * Tries 127.0.0.1 first, then the address mDNS gave (in case adbd ever stops listening on loopback).
     */
    fun connect(context: Context, discoverMs: Long = 6_000): AbsAdbConnectionManager {
        val m = manager(context)
        if (m.isConnected) return m
        val found = discover(context, CONNECT, discoverMs)
            ?: throw IllegalStateException("«Отладка по Wi-Fi» выключена: порт не найден")
        val hosts = listOf("127.0.0.1", found.first.hostAddress ?: "127.0.0.1").distinct()
        var last: Throwable? = null
        for (h in hosts) {
            try {
                if (limited(12_000) { m.connect(h, found.second) }) {
                    prefs(context).edit().putBoolean("paired", true).apply()
                    return m
                }
                last = IllegalStateException("adbd не принял ключ ($h:${found.second})")
            } catch (e: Throwable) {
                last = unwrap(e)
                Log.w(TAG, "connect $h:${found.second}", last)
                if (last is io.github.muntashirakon.adb.AdbPairingRequiredException) {
                    forgetPairing(context)
                    break
                }
            }
            runCatching { m.disconnect() }
        }
        throw last ?: IllegalStateException("не подключился")
    }

    fun disconnect() {
        val m = manager ?: return
        runCatching { limited(3_000) { m.disconnect() } }
    }

    /** Runs one shell command and returns what it printed (stdout and stderr), reading until it ends or [timeoutMs]. */
    fun shell(context: Context, command: String, timeoutMs: Long = 8_000): String {
        val m = connect(context)
        val stream: AdbStream = limited(6_000) { m.openStream("shell:$command") }
        val out = ByteArrayOutputStream()
        val reader = io.submit {
            val input = stream.openInputStream()
            val buf = ByteArray(4096)
            while (true) {
                val n = try { input.read(buf) } catch (_: Throwable) { -1 }
                if (n < 0) break
                synchronized(out) { out.write(buf, 0, n) }
            }
        }
        try {
            reader.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            reader.cancel(true)
        } catch (_: Throwable) {
        } finally {
            runCatching { stream.close() }
        }
        return synchronized(out) { out.toString(Charsets.UTF_8.name()) }.trim()
    }

    /** The first address and port that mDNS resolves for [type] within [timeoutMs], or null. */
    fun discover(context: Context, type: String, timeoutMs: Long): Pair<InetAddress, Int>? {
        val nsd = context.getSystemService(NsdManager::class.java) ?: return null
        val result = AtomicReference<Pair<InetAddress, Int>?>(null)
        val done = CountDownLatch(1)
        val watcher = Watcher(nsd, type) { host, port ->
            if (result.compareAndSet(null, host to port)) done.countDown()
        }
        watcher.start()
        try {
            done.await(timeoutMs, TimeUnit.MILLISECONDS)
        } finally {
            watcher.stop()
        }
        return result.get()
    }

    private fun <T> limited(ms: Long, block: () -> T): T {
        val f = io.submit<T> { block() }
        return try {
            f.get(ms, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            f.cancel(true)
            throw TimeoutException("adb: нет ответа за ${ms / 1000} с")
        }
    }

    /** libadb says «Exchanging message wasn't successful» when the six digits do not match. */
    fun wrongCode(e: Throwable): Boolean = e.message?.contains("Exchanging message") == true

    private fun unwrap(e: Throwable): Throwable = if (e is java.util.concurrent.ExecutionException && e.cause != null) e.cause!! else e

    /**
     * mDNS watch for one service type: calls [onFound] with each resolved address and port. Only services of this
     * phone count (adbd advertises with the phone's own addresses); on a shared Wi-Fi another phone's Wireless
     * debugging can show up too, so a service is taken only if its address is one of ours.
     */
    class Watcher(private val nsd: NsdManager, private val type: String, private val onFound: (InetAddress, Int) -> Unit) {
        @Volatile private var running = false
        private val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { Log.w(TAG, "discovery $type failed: $errorCode") }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                if (running) resolve(info)
            }
        }

        fun start() {
            if (running) return
            running = true
            runCatching { nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener) }
                .onFailure { Log.w(TAG, "discoverServices $type", it) }
        }

        fun stop() {
            if (!running) return
            running = false
            runCatching { nsd.stopServiceDiscovery(listener) }
        }

        @Suppress("DEPRECATION")
        private fun resolve(info: NsdServiceInfo) {
            if (Build.VERSION.SDK_INT >= 34) {
                val cb = object : NsdManager.ServiceInfoCallback {
                    override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {}
                    override fun onServiceUpdated(s: NsdServiceInfo) {
                        runCatching { nsd.unregisterServiceInfoCallback(this) }
                        report(s.hostAddresses, s.port)
                    }
                    override fun onServiceLost() {}
                    override fun onServiceInfoCallbackUnregistered() {}
                }
                runCatching { nsd.registerServiceInfoCallback(info, io, cb) }.onFailure { Log.w(TAG, "resolve", it) }
            } else {
                nsd.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(s: NsdServiceInfo, errorCode: Int) {}
                    override fun onServiceResolved(s: NsdServiceInfo) = report(listOfNotNull(s.host), s.port)
                })
            }
        }

        private fun report(addresses: List<InetAddress>, port: Int) {
            if (!running || port <= 0) return
            val mine = ownAddresses()
            val host = addresses.firstOrNull { it in mine } ?: addresses.firstOrNull { it.isLoopbackAddress }
            if (host == null) {
                Log.i(TAG, "$type at $addresses:$port is not this phone")
                return
            }
            onFound(host, port)
        }

        private fun ownAddresses(): Set<InetAddress> = runCatching {
            java.net.NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }.toSet()
        }.getOrDefault(emptySet())
    }

    /** libadb's connection manager with this app's RSA key and certificate, kept in the app's private files. */
    private class Manager(context: Context) : AbsAdbConnectionManager() {
        private val key: PrivateKey
        private val cert: Certificate

        init {
            api = Build.VERSION.SDK_INT
            setTimeout(10, TimeUnit.SECONDS)
            val dir = File(context.filesDir, "adb").apply { mkdirs() }
            val keyFile = File(dir, "key.pk8")
            val certFile = File(dir, "cert.der")
            val loaded = runCatching {
                val k = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
                val c = certFile.inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
                k to c
            }.getOrNull()
            if (loaded != null) {
                key = loaded.first
                cert = loaded.second
            } else {
                val gen = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, SecureRandom()) }
                val pair = gen.generateKeyPair()
                @Suppress("DEPRECATION")
                val c = X509V3CertificateGenerator().run {
                    val name = X509Name("CN=Hebrew Live")
                    setSerialNumber(BigInteger.valueOf(System.currentTimeMillis()))
                    setIssuerDN(name)
                    setSubjectDN(name)
                    setNotBefore(Date(System.currentTimeMillis() - 86_400_000L))
                    setNotAfter(Date(System.currentTimeMillis() + 30L * 365 * 86_400_000L))
                    setPublicKey(pair.public)
                    setSignatureAlgorithm("SHA256withRSA")
                    generate(pair.private)
                }
                keyFile.writeBytes(pair.private.encoded)
                certFile.writeBytes(c.encoded)
                key = pair.private
                cert = c
            }
        }

        override fun getPrivateKey(): PrivateKey = key
        override fun getCertificate(): Certificate = cert
        override fun getDeviceName(): String = "Hebrew Live"
    }
}
