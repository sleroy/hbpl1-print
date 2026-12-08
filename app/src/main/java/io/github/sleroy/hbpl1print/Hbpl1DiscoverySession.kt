package io.github.sleroy.hbpl1print

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import android.print.PrintAttributes
import android.print.PrintAttributes.Margins
import android.print.PrintAttributes.MediaSize
import android.print.PrintAttributes.Resolution
import android.print.PrinterCapabilitiesInfo
import android.print.PrinterId
import android.print.PrinterInfo
import android.printservice.PrinterDiscoverySession
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Finds printers advertised as _pdl-datastream._tcp (raw port 9100) whose
 * name is an HBPL v1 model, plus printers added by hand.
 */
class Hbpl1DiscoverySession(private val service: Hbpl1PrintService) : PrinterDiscoverySession() {

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { Thread(it, "hbpl1-probe") }
    private val nsd = service.getSystemService(Context.NSD_SERVICE) as NsdManager
    private var discovering = false
    private val resolveQueue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private val byServiceName = HashMap<String, String>()   // NSD name -> localId

    override fun onStartPrinterDiscovery(priorityList: List<PrinterId>) {
        val saved = PrinterStore(service).all()
        Diag.i("discovery start: ${saved.size} saved printer(s)")
        saved.forEach { publish(it, PrinterInfo.STATUS_IDLE) }
        if (!discovering) {
            discovering = true
            try {
                nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery)
            } catch (e: Exception) {
                discovering = false
                Diag.w("mDNS discovery unavailable", e)
            }
        }
    }

    override fun onStopPrinterDiscovery() {
        if (discovering) {
            discovering = false
            runCatching { nsd.stopServiceDiscovery(discovery) }
        }
    }

    override fun onValidatePrinters(printerIds: List<PrinterId>) = Unit

    override fun onStartPrinterStateTracking(printerId: PrinterId) {
        val p = service.known[printerId.localId] ?: return
        io.execute {
            val t0 = System.nanoTime()
            val up = RawPort.isReachable(p.host, p.port)
            Diag.i("probe ${p.localId}: ${if (up) "reachable" else "UNREACHABLE"} in ${(System.nanoTime() - t0) / 1_000_000} ms")
            main.post {
                if (!isDestroyed) publish(p, if (up) PrinterInfo.STATUS_IDLE else PrinterInfo.STATUS_UNAVAILABLE)
            }
        }
    }

    override fun onStopPrinterStateTracking(printerId: PrinterId) = Unit

    override fun onDestroy() {
        onStopPrinterDiscovery()
        io.shutdownNow()
    }

    private fun publish(p: RawPrinter, status: Int) {
        service.known[p.localId] = p
        val id = service.generatePrinterId(p.localId)
        val info = PrinterInfo.Builder(id, p.name, status)
            .setDescription("${p.host}:${p.port} · HBPL v1")
            .setCapabilities(capabilities(id))
            .build()
        addPrinters(listOf(info))
    }

    private fun capabilities(id: PrinterId): PrinterCapabilitiesInfo {
        val letterFirst = PaperDefault.letterFirst(PrinterStore(service).paperDefault, Locale.getDefault().country)
        return PrinterCapabilitiesInfo.Builder(id)
            .addMediaSize(MediaSize.ISO_A4, !letterFirst)
            .addMediaSize(MediaSize.NA_LETTER, letterFirst)
            .addMediaSize(MediaSize.NA_LEGAL, false)
            .addMediaSize(MediaSize.ISO_A5, false)
            .addMediaSize(MediaSize.JIS_B5, false)
            .addResolution(Resolution("600", "600 dpi", 600, 600), true)
            .setColorModes(
                PrintAttributes.COLOR_MODE_COLOR or PrintAttributes.COLOR_MODE_MONOCHROME,
                PrintAttributes.COLOR_MODE_COLOR)
            // ~4.2 mm unprintable border on every side (Phaser 6000 engine).
            .setMinMargins(Margins(166, 166, 166, 166))
            .build()
    }

    // ---- mDNS --------------------------------------------------------------

    private val discovery = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(type: String) = Unit
        override fun onDiscoveryStopped(type: String) = Unit
        override fun onStartDiscoveryFailed(type: String, code: Int) {
            discovering = false
            Diag.w("mDNS discovery failed to start: code $code")
        }
        override fun onStopDiscoveryFailed(type: String, code: Int) = Unit

        override fun onServiceFound(info: NsdServiceInfo) {
            val match = Models.isHbpl1(info.serviceName)
            Diag.i("mDNS found '${info.serviceName}' (${if (match) "HBPL v1" else "ignored"})")
            if (!match) return
            main.post { resolveQueue += info; resolveNext() }
        }

        override fun onServiceLost(info: NsdServiceInfo) {
            main.post {
                val localId = byServiceName.remove(info.serviceName) ?: return@post
                if (PrinterStore(service).all().none { it.localId == localId }) {
                    service.known.remove(localId)
                    removePrinters(listOf(service.generatePrinterId(localId)))
                }
            }
        }
    }

    /** NsdManager resolves one service at a time. */
    @Suppress("DEPRECATION")
    private fun resolveNext() {
        if (resolving || isDestroyed) return
        val next = resolveQueue.pollFirst() ?: return
        resolving = true
        nsd.resolveService(next, object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, code: Int) {
                Diag.w("mDNS resolve failed for '${info.serviceName}': code $code")
                main.post { resolving = false; resolveNext() }
            }

            override fun onServiceResolved(info: NsdServiceInfo) {
                main.post {
                    resolving = false
                    val all = if (android.os.Build.VERSION.SDK_INT >= 34)
                        info.hostAddresses.map { it.hostAddress } else listOfNotNull(info.host?.hostAddress)
                    // Prefer IPv4: printers often don't serve port 9100 on IPv6.
                    val host = info.hostAddresses4First().firstOrNull()?.hostAddress
                    Diag.i("mDNS resolved '${info.serviceName}': addresses=$all port=${info.port} -> using $host")
                    if (host != null && !isDestroyed) {
                        val p = RawPrinter(info.serviceName, host, info.port.takeIf { it > 0 } ?: RawPort.DEFAULT_PORT)
                        byServiceName[info.serviceName] = p.localId
                        publish(p, PrinterInfo.STATUS_IDLE)
                    }
                    resolveNext()
                }
            }
        })
    }

    private companion object {
        const val SERVICE_TYPE = "_pdl-datastream._tcp"
    }
}

@Suppress("DEPRECATION")
private fun NsdServiceInfo.hostAddresses4First(): List<java.net.InetAddress> {
    val all = if (android.os.Build.VERSION.SDK_INT >= 34) hostAddresses else listOfNotNull(host)
    return all.sortedBy { if (it is java.net.Inet4Address) 0 else 1 }
}
