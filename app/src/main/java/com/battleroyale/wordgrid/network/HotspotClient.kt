package com.battleroyale.wordgrid.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.battleroyale.wordgrid.engine.NetworkPacket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

data class DiscoveredHost(val name: String, val host: String, val port: Int)

class HotspotClient(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onPacket: (NetworkPacket) -> Unit,
    private val onDisconnected: () -> Unit
) {
    private val _discovered = MutableStateFlow<List<DiscoveredHost>>(emptyList())
    val discovered: StateFlow<List<DiscoveredHost>> = _discovered.asStateFlow()

    @Volatile
    private var socket: Socket? = null
    private var out: Channel<String>? = null

    private var nsd: NsdManager? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private val pending = ConcurrentLinkedQueue<NsdServiceInfo>()
    private val resolving = AtomicBoolean(false)

    // ---------------------------------------------------------------- NSD discovery

    fun startDiscovery() {
        if (discoveryListener != null) return
        try {
            val mgr = context.getSystemService(Context.NSD_SERVICE) as NsdManager
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(serviceType: String) {}
                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    if (serviceInfo.serviceType.contains("_wordgrid._tcp")) {
                        pending.add(serviceInfo)
                        resolveNext()
                    }
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                    _discovered.value = _discovered.value.filter { it.name != serviceInfo.serviceName }
                }
            }
            nsd = mgr
            discoveryListener = listener
            mgr.discoverServices(HotspotHostServer.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: Exception) {
            discoveryListener = null
        }
    }

    fun stopDiscovery() {
        try {
            discoveryListener?.let { nsd?.stopServiceDiscovery(it) }
        } catch (_: Exception) {
        }
        discoveryListener = null
        pending.clear()
        resolving.set(false)
        _discovered.value = emptyList()
    }

    /** NsdManager allows only one resolve at a time, so resolves are queued. */
    private fun resolveNext() {
        if (!resolving.compareAndSet(false, true)) return
        val info = pending.poll()
        if (info == null) {
            resolving.set(false)
            return
        }
        try {
            nsd?.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    resolving.set(false)
                    resolveNext()
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    val addr = serviceInfo.host?.hostAddress
                    if (addr != null && !addr.contains(':')) {
                        val entry = DiscoveredHost(
                            name = serviceInfo.serviceName.removePrefix("WordGrid-"),
                            host = addr,
                            port = serviceInfo.port
                        )
                        _discovered.value =
                            _discovered.value.filter { it.host != entry.host || it.port != entry.port } + entry
                    }
                    resolving.set(false)
                    resolveNext()
                }
            })
        } catch (_: Exception) {
            resolving.set(false)
        }
    }

    // ---------------------------------------------------------------- TCP connection

    suspend fun connect(host: String, port: Int, name: String): Boolean = withContext(Dispatchers.IO) {
        disconnect()
        try {
            val s = Socket()
            s.connect(InetSocketAddress(host, port), 5000)
            s.tcpNoDelay = true
            val ch = Channel<String>(Channel.UNLIMITED)
            val reader = s.getInputStream().bufferedReader(Charsets.UTF_8)
            val writer = s.getOutputStream().bufferedWriter(Charsets.UTF_8)
            socket = s
            out = ch
            ch.trySend(PacketCodec.encode(NetworkPacket(NetworkPacket.HELLO, name = name)))

            scope.launch(Dispatchers.IO) {
                try {
                    for (line in ch) {
                        writer.write(line)
                        writer.write("\n")
                        writer.flush()
                    }
                } catch (_: IOException) {
                }
            }
            scope.launch(Dispatchers.IO) {
                try {
                    while (true) {
                        val line = reader.readLine() ?: break
                        PacketCodec.decode(line)?.let { onPacket(it) }
                    }
                } catch (_: IOException) {
                } finally {
                    // Only report drops we did not cause ourselves.
                    if (socket === s) {
                        socket = null
                        out = null
                        ch.close()
                        try {
                            s.close()
                        } catch (_: IOException) {
                        }
                        onDisconnected()
                    }
                }
            }
            true
        } catch (e: Exception) {
            socket = null
            out = null
            false
        }
    }

    fun send(packet: NetworkPacket) {
        out?.trySend(PacketCodec.encode(packet))
    }

    fun disconnect() {
        val s = socket
        socket = null
        out?.close()
        out = null
        try {
            s?.close()
        } catch (_: IOException) {
        }
    }
}
