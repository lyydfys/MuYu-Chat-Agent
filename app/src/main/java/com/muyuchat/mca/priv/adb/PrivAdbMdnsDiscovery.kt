package com.muyuchat.mca.priv.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 监听本机 Android 11+ 无线调试 mDNS 广播：
 * - `_adb-tls-pairing._tcp.`：系统弹出「使用配对码配对设备」时的配对端口；
 * - `_adb-tls-connect._tcp.`：开启「无线调试」后的连接端口。
 *
 * 只接受本机网卡 IP（含回环），避免局域网内其他开启无线调试的设备干扰。
 */
internal class PrivAdbMdnsDiscovery(context: Context) {

    private val nsdManager: NsdManager? =
        context.applicationContext.getSystemService(NsdManager::class.java)

    private val _pairingPort = MutableStateFlow<Int?>(null)
    val pairingPort: StateFlow<Int?> = _pairingPort.asStateFlow()

    private val _connectPort = MutableStateFlow<Int?>(null)
    val connectPort: StateFlow<Int?> = _connectPort.asStateFlow()

    private val started = AtomicBoolean(false)
    private var pairingListener: NsdManager.DiscoveryListener? = null
    private var connectListener: NsdManager.DiscoveryListener? = null
    private var pairingServiceName: String? = null
    private var connectServiceName: String? = null

    fun start() {
        val manager = checkNotNull(nsdManager)
        if (!started.compareAndSet(false, true)) return

        val pListener = createListener(SERVICE_TYPE_PAIRING, isPairing = true)
        val cListener = createListener(SERVICE_TYPE_CONNECT, isPairing = false)
        pairingListener = pListener
        connectListener = cListener

        runCatching {
            manager.discoverServices(SERVICE_TYPE_PAIRING, NsdManager.PROTOCOL_DNS_SD, pListener)
        }.onFailure { Log.w(TAG, "discover pairing failed: ${it.message}") }
        runCatching {
            manager.discoverServices(SERVICE_TYPE_CONNECT, NsdManager.PROTOCOL_DNS_SD, cListener)
        }.onFailure { Log.w(TAG, "discover connect failed: ${it.message}") }
    }

    fun stop() {
        if (!started.compareAndSet(true, false)) return
        val manager = nsdManager ?: return
        pairingListener?.let { runCatching { manager.stopServiceDiscovery(it) } }
        connectListener?.let { runCatching { manager.stopServiceDiscovery(it) } }
        pairingListener = null
        connectListener = null
        pairingServiceName = null
        connectServiceName = null
        _pairingPort.value = null
        _connectPort.value = null
    }

    @Suppress("DEPRECATION")
    private fun createListener(serviceType: String, isPairing: Boolean): NsdManager.DiscoveryListener =
        object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String?) = Unit
            override fun onDiscoveryStopped(serviceType: String?) = Unit
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {
                Log.w(TAG, "startDiscoveryFailed($serviceType, code=$errorCode)")
            }

            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (!started.get()) return
                val manager = nsdManager ?: return
                runCatching {
                    manager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo?, errorCode: Int) {
                            Log.w(TAG, "resolveFailed($serviceType, code=$errorCode)")
                        }

                        override fun onServiceResolved(resolved: NsdServiceInfo) {
                            if (!started.get()) return
                            val host = resolved.host ?: return
                            val port = resolved.port
                            if (port !in 1..65_535) return
                            if (!isLocalAddress(host.hostAddress)) return
                            if (isPairing) {
                                pairingServiceName = resolved.serviceName
                                _pairingPort.value = port
                            } else {
                                connectServiceName = resolved.serviceName
                                _connectPort.value = port
                            }
                        }
                    })
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                if (isPairing && serviceInfo.serviceName == pairingServiceName) {
                    pairingServiceName = null
                    _pairingPort.value = null
                } else if (!isPairing && serviceInfo.serviceName == connectServiceName) {
                    connectServiceName = null
                    _connectPort.value = null
                }
            }
        }

    private fun isLocalAddress(hostAddress: String?): Boolean {
        if (hostAddress.isNullOrBlank()) return false
        if (hostAddress == "127.0.0.1" || hostAddress == "::1") return true
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return false
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && addr.hostAddress == hostAddress) {
                        return true
                    }
                }
            }
            false
        }.getOrDefault(false)
    }

    companion object {
        private const val TAG = "MCA-PRIV-MDNS"
        private const val SERVICE_TYPE_PAIRING = "_adb-tls-pairing._tcp."
        private const val SERVICE_TYPE_CONNECT = "_adb-tls-connect._tcp."
    }
}
