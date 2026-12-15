package com.adbgui.core.device

import com.adbgui.core.domain.ConnectResult
import com.adbgui.core.domain.MdnsService
import com.adbgui.core.log.Logger
import com.adbgui.core.mdns.MdnsScanner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Handle a fresh snapshot of mDNS services (spec §4.5):
 *  - Publish all services (port > 0) for UI display.
 *  - For `_adb-tls-connect._tcp` services whose [MdnsService.deviceSerial] OR host IP hits a
 *    known history entry (deviceId or wirelessIp): auto-connect. Dedup with [inFlight] so the
 *    scanner's 10s re-broadcasts don't stack concurrent connects to the same endpoint.
 *  - `_adb._tcp` (legacy) services: published only, never auto-connect.
 *  - Unknown services (no history hit): published only.
 *
 * Extracted from [DeviceRepository] (file-length rule); the repository supplies the
 * collaborators and keeps ownership of the [DeviceRepository.discovered] StateFlow.
 */
internal class MdnsAutoConnector(
    private val history: DeviceHistoryStore,
    private val logger: Logger,
    private val scope: CoroutineScope,
    private val autoConnectEnabled: () -> Boolean,
    private val isUserDisconnected: (endpoint: String) -> Boolean,
    private val connect: suspend (ip: String, port: Int) -> ConnectResult,
    private val onDiscovered: (List<MdnsService>) -> Unit,
) {
    // Read/written from the scanner collector coroutine AND the connect coroutines it
    // launches — Mutex-protected per the cross-thread mutable-state rule.
    private val mutex = Mutex()
    private val inFlight = mutableSetOf<String>()

    suspend fun handle(services: List<MdnsService>) {
        onDiscovered(services)
        if (!autoConnectEnabled()) return
        val hist = history.load()
        val knownDeviceIds = hist.mapNotNull { it.deviceId }.toSet()
        val knownIps = hist.mapNotNull { it.wirelessIp }.toSet()
        for (svc in services) {
            if (svc.serviceType != MdnsScanner.SERVICE_TLS) continue
            val key = "${svc.host}:${svc.port}"
            val known = (svc.deviceSerial?.let { it in knownDeviceIds } == true) || svc.host in knownIps
            if (!known) continue
            // User manually disconnected this endpoint — respect that intent; discovery
            // (published above) is unaffected, only auto-connect skips.
            if (isUserDisconnected(key)) continue
            val alreadyInFlight = mutex.withLock {
                if (key in inFlight) true else { inFlight += key; false }
            }
            if (alreadyInFlight) continue
            scope.launch {
                try {
                    val r = connect(svc.host, svc.port)
                    if (r.success) logger.info("mdns auto-connect: ${svc.instanceName} -> $key")
                    else logger.debug("mdns auto-connect failed for ${svc.instanceName} ($key): ${r.message}")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.warn("mdns auto-connect threw for ${svc.instanceName} ($key): ${e.message}")
                } finally {
                    mutex.withLock { inFlight -= key }
                }
            }
        }
    }
}