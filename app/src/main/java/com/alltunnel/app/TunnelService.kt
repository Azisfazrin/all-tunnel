package com.alltunnel.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import io.nekohasekai.libbox.BoxService
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.NetworkInterface
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.Notification as LibboxNotification
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.SetupOptions
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState

class TunnelService : VpnService(), PlatformInterface {

    private var boxService: BoxService? = null
    private var vpnInterface: ParcelFileDescriptor? = null

    companion object {
        const val ACTION_START = "com.alltunnel.app.START"
        const val ACTION_STOP = "com.alltunnel.app.STOP"
        const val EXTRA_CONFIG = "config"
        private const val CHANNEL_ID = "all_tunnel_vpn"
        private const val NOTIF_ID = 1

        @Volatile var isRunning = false
        @Volatile private var isSetup = false
        var onLog: ((String) -> Unit)? = null
        var onStateChange: ((Boolean) -> Unit)? = null

        private fun log(msg: String) {
            onLog?.invoke(msg)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val config = intent.getStringExtra(EXTRA_CONFIG).orEmpty()
                if (config.isBlank()) {
                    log("Config JSON kosong.")
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForegroundNotif("Menghubungkan...")
                Thread { startTunnel(config) }.start()
            }
            ACTION_STOP -> stopTunnel()
        }
        return START_NOT_STICKY
    }

    private fun buildNotif(text: String) = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(android.R.drawable.stat_sys_warning)
        .setContentTitle("All Tunnel")
        .setContentText(text)
        .setOngoing(true)
        .build()

    private fun startForegroundNotif(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "VPN Tunnel", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notif = buildNotif(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun updateNotif(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotif(text))
    }

    private fun startTunnel(config: String) {
        try {
            stopCore()
            if (!isSetup) {
                Libbox.setup(
                    SetupOptions().apply {
                        basePath = filesDir.path
                        workingPath = (getExternalFilesDir(null) ?: filesDir).path
                        tempPath = cacheDir.path
                    }
                )
                isSetup = true
            }
            log("Memulai libbox...")
            val service = Libbox.newService(config, this)
            service.start()
            boxService = service
            isRunning = true
            onStateChange?.invoke(true)
            updateNotif("Terhubung")
            log("Tunnel aktif.")
        } catch (e: Exception) {
            log("Error start: ${e.message}")
            stopTunnel()
        }
    }

    private fun stopCore() {
        runCatching { boxService?.close() }
        boxService = null
        runCatching { vpnInterface?.close() }
        vpnInterface = null
    }

    private fun stopTunnel() {
        Thread {
            stopCore()
            isRunning = false
            onStateChange?.invoke(false)
            log("Tunnel dihentikan.")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }.start()
    }

    override fun onRevoke() {
        stopTunnel()
    }

    override fun onDestroy() {
        stopCore()
        isRunning = false
        onStateChange?.invoke(false)
        super.onDestroy()
    }

    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

    override fun autoDetectInterfaceControl(fd: Int) {
        protect(fd)
    }

    override fun openTun(options: TunOptions): Int {
        val builder = Builder()
            .setSession("All Tunnel")
            .setMtu(options.getMTU())

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        val inet4 = options.getInet4Address()
        while (inet4.hasNext()) {
            val p = inet4.next()
            builder.addAddress(p.address(), p.prefix())
        }
        val inet6 = options.getInet6Address()
        while (inet6.hasNext()) {
            val p = inet6.next()
            builder.addAddress(p.address(), p.prefix())
        }

        if (options.getAutoRoute()) {
            val dns = options.getDNSServerAddress()?.value
            if (!dns.isNullOrEmpty()) builder.addDnsServer(dns)

            val r4 = options.getInet4RouteAddress()
            if (r4.hasNext()) {
                while (r4.hasNext()) {
                    val p = r4.next()
                    builder.addRoute(p.address(), p.prefix())
                }
            } else {
                builder.addRoute("0.0.0.0", 0)
            }
            val r6 = options.getInet6RouteAddress()
            while (r6.hasNext()) {
                val p = r6.next()
                builder.addRoute(p.address(), p.prefix())
            }

            var hasInclude = false
            val includePkg = options.getIncludePackage()
            while (includePkg.hasNext()) {
                hasInclude = true
                runCatching { builder.addAllowedApplication(includePkg.next()) }
            }
            if (!hasInclude) {
                val excludePkg = options.getExcludePackage()
                while (excludePkg.hasNext()) {
                    runCatching { builder.addDisallowedApplication(excludePkg.next()) }
                }
                runCatching { builder.addDisallowedApplication(packageName) }
            }
        }

        val pfd = builder.establish() ?: error("Gagal membuat interface TUN")
        vpnInterface = pfd
        return pfd.fd
    }

    override fun writeLog(message: String) {
        log(message)
    }

    override fun useProcFS(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q

    override fun findConnectionOwner(
        ipProtocol: Int,
        sourceAddress: String,
        sourcePort: Int,
        destinationAddress: String,
        destinationPort: Int
    ): Int = -1

    override fun packageNameByUid(uid: Int): String = ""

    override fun uidByPackageName(packageName: String): Int = -1

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {}

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {}

    override fun getInterfaces(): NetworkInterfaceIterator =
        object : NetworkInterfaceIterator {
            override fun hasNext(): Boolean = false
            override fun next(): NetworkInterface = throw NoSuchElementException()
        }

    override fun underNetworkExtension(): Boolean = false

    override fun includeAllNetworks(): Boolean = false

    override fun clearDNSCache() {}

    override fun readWIFIState(): WIFIState? = null

    override fun usePlatformDefaultInterfaceMonitor(): Boolean = false

    override fun usePlatformInterfaceGetter(): Boolean = false


    override fun sendNotification(notification: LibboxNotification) {}
}
