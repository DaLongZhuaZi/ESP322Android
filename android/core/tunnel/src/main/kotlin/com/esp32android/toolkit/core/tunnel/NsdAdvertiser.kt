package com.esp32android.toolkit.core.tunnel

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 基于 Android NsdManager 的局域网 mDNS 服务广播器（_espbridge._tcp.）。
 */
class NsdAdvertiser(context: Context) {
    private val nsdManager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private var registrationListener: NsdManager.RegistrationListener? = null

    private val _isAdvertising = MutableStateFlow(false)
    val isAdvertising: StateFlow<Boolean> = _isAdvertising.asStateFlow()

    fun start(serviceName: String, port: Int, nodeId: String, certSha256: String) {
        stop()
        val manager = nsdManager ?: return
        val serviceInfo = NsdServiceInfo().apply {
            this.serviceName = serviceName.take(40)
            this.serviceType = SERVICE_TYPE
            this.port = port
            setAttribute("v", "1")
            setAttribute("nodeId", nodeId)
            if (certSha256.isNotBlank()) {
                setAttribute("cert", certSha256.take(16))
            }
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) {
                _isAdvertising.value = false
            }

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) {
                _isAdvertising.value = false
            }

            override fun onServiceRegistered(serviceInfo: NsdServiceInfo?) {
                _isAdvertising.value = true
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo?) {
                _isAdvertising.value = false
            }
        }
        registrationListener = listener
        runCatching {
            manager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure {
            registrationListener = null
            _isAdvertising.value = false
        }
    }

    fun stop() {
        val listener = registrationListener ?: return
        registrationListener = null
        runCatching { nsdManager?.unregisterService(listener) }
        _isAdvertising.value = false
    }

    companion object {
        const val SERVICE_TYPE = "_espbridge._tcp."
    }
}
