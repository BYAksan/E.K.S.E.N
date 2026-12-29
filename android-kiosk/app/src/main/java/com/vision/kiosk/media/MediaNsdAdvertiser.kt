package com.vision.kiosk.media

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Locale

/**
 * `_vision-media._tcp.` mDNS/NSD servis yayını ve yerel LAN IPv4 adres okuyucusu.
 * Android 11 / `SM-T530` üzerinde NSD veya MulticastLock hatalarında asla istisna fırlatmaz;
 * sessiz düşüşle TCP sunucusunun çalışmasını bozmaz.
 */
class MediaNsdAdvertiser(context: Context) {

    private val appContext: Context = context.applicationContext
    private val lock = Any()

    private var currentListener: NsdManager.RegistrationListener? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var isStarted: Boolean = false
    private var connectedCount: Int = 0

    fun start(port: Int) {
        if (port !in 1..65535) return
        synchronized(lock) {
            stopLocked()
            isStarted = true
            if (connectedCount == 0) {
                acquireMulticastLockLocked()
            }

            val nsdManager = try {
                appContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
            } catch (_: Throwable) {
                null
            } ?: run {
                releaseMulticastLockLocked()
                return
            }

            val serviceInfo = try {
                NsdServiceInfo().apply {
                    serviceName = SERVICE_NAME
                    serviceType = SERVICE_TYPE
                    setPort(port)
                }
            } catch (_: Throwable) {
                releaseMulticastLockLocked()
                return
            }

            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(info: NsdServiceInfo) {
                    val orphaned = synchronized(lock) { currentListener !== this }
                    if (orphaned) {
                        try {
                            nsdManager.unregisterService(this)
                        } catch (_: Throwable) {
                        }
                    }
                }

                override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                    synchronized(lock) {
                        if (currentListener === this) {
                            currentListener = null
                            releaseMulticastLockLocked()
                        }
                    }
                }

                override fun onServiceUnregistered(info: NsdServiceInfo) {
                    synchronized(lock) {
                        if (currentListener === this) {
                            currentListener = null
                            releaseMulticastLockLocked()
                        }
                    }
                }

                override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                    synchronized(lock) {
                        if (currentListener === this) {
                            currentListener = null
                            releaseMulticastLockLocked()
                        }
                    }
                }
            }

            currentListener = listener
            try {
                nsdManager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
            } catch (_: Throwable) {
                if (currentListener === listener) {
                    currentListener = null
                }
                releaseMulticastLockLocked()
            }
        }
    }

    fun stop() {
        synchronized(lock) {
            stopLocked()
        }
    }

    /**
     * PC USB güç tasarrufu: `MulticastLock` yalnızca bağlı PC yokken (`count == 0`) tutulur.
     * ≥1 PC bağlandığında kilit bırakılır; tüm bağlantılar koptuğunda yeniden alınır.
     */
    fun setConnectedCount(count: Int) {
        val safeCount = count.coerceAtLeast(0)
        synchronized(lock) {
            connectedCount = safeCount
            if (!isStarted) return
            if (safeCount == 0) {
                if (multicastLock == null && currentListener != null) {
                    acquireMulticastLockLocked()
                }
            } else {
                releaseMulticastLockLocked()
            }
        }
    }

    fun getLocalIpv4Address(): String? {
        val candidates = ArrayList<Pair<String, InetAddress>>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                val active = try {
                    iface.isUp && !iface.isLoopback
                } catch (_: Throwable) {
                    true
                }
                if (!active) continue
                val ifaceName = iface.name.orEmpty()
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    candidates.add(ifaceName to addrs.nextElement())
                }
            }
        } catch (_: Throwable) {
            return null
        }
        return selectPreferredIpv4(candidates)
    }

    private fun stopLocked() {
        isStarted = false
        val listener = currentListener
        currentListener = null
        if (listener != null) {
            try {
                val nsdManager = appContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
                nsdManager?.unregisterService(listener)
            } catch (_: Throwable) {
            }
        }
        releaseMulticastLockLocked()
    }

    private fun acquireMulticastLockLocked() {
        try {
            val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            val mLock = wifi.createMulticastLock("vision_media_nsd").apply {
                setReferenceCounted(false)
                acquire()
            }
            multicastLock = mLock
        } catch (_: Throwable) {
            multicastLock = null
        }
    }

    private fun releaseMulticastLockLocked() {
        val mLock = multicastLock
        multicastLock = null
        if (mLock != null) {
            try {
                if (mLock.isHeld) {
                    mLock.release()
                }
            } catch (_: Throwable) {
            }
        }
    }

    companion object {
        const val SERVICE_TYPE = "_vision-media._tcp."
        const val SERVICE_NAME = "VisionKioskMedia"

        private val PRIMARY_LAN_PREFIXES = listOf("wlan", "eth", "en")
        private val VIRTUAL_PREFIXES = listOf("tun", "tap", "ppp", "docker", "veth", "rmnet", "lo")

        /**
         * Saf JVM test edilebilir IPv4 seçim yardımcısı.
         * Loopback ve link-local (169.254.x.x) adresleri eler; `wlan`/`eth` yerel ağ adreslerini
         * sanal/tünel arayüzlerine tercih eder.
         */
        internal fun selectPreferredIpv4(candidates: List<Pair<String, InetAddress>>): String? {
            var bestAddress: String? = null
            var bestScore = Int.MIN_VALUE

            for ((ifaceName, addr) in candidates) {
                if (addr !is Inet4Address) continue
                if (addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isAnyLocalAddress) continue
                val host = addr.hostAddress ?: continue

                val lower = ifaceName.lowercase(Locale.US)
                val isVirtual = VIRTUAL_PREFIXES.any { lower.startsWith(it) }
                val isPrimaryLan = PRIMARY_LAN_PREFIXES.any { lower.startsWith(it) }

                val score = when {
                    isPrimaryLan && addr.isSiteLocalAddress -> 400
                    !isVirtual && addr.isSiteLocalAddress -> 300
                    isPrimaryLan -> 200
                    !isVirtual -> 100
                    addr.isSiteLocalAddress -> 50
                    else -> 10
                }
                if (score > bestScore) {
                    bestScore = score
                    bestAddress = host
                }
            }
            return bestAddress
        }
    }
}
