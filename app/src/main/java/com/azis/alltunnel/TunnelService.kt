package com.azis.alltunnel

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import io.nekohasekai.libbox.BoxService
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.NetworkInterface
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.SetupOptions
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState

class TunnelService : VpnService(), PlatformInterface {
  private var vpnInterface: ParcelFileDescriptor? = null
  private var boxService: BoxService? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when (intent?.action) {
      ACTION_STOP -> {
        stopTunnel()
        return START_NOT_STICKY
      }
      ACTION_START -> {
        val configJson = intent.getStringExtra(EXTRA_CONFIG_JSON)
        if (configJson.isNullOrBlank()) {
          emitLog("[ERR] Config JSON kosong.")
          stopTunnel()
          return START_NOT_STICKY
        }
        isRunning = true
        emitStatus(true, "Connecting...")
        startForegroundNotif("Connecting...")
        Thread({
          try {
            if (!libboxReady) {
              val workDir = getExternalFilesDir(null) ?: filesDir
              if (!workDir.exists()) workDir.mkdirs()
              val setup = SetupOptions().apply {
                basePath = filesDir.path
                workingPath = workDir.path
                tempPath = cacheDir.path
              }
              Libbox.setup(setup)
              libboxReady = true
              emitLog("[OK] Libbox.setup")
            }
            val svc = Libbox.newService(configJson, this)
            svc.start()
            if (!isRunning) {
              try { svc.close() } catch (_: Throwable) {}
              return@Thread
            }
            boxService = svc
            emitStatus(true, "Connected (VMess)")
            emitLog("[OK] service.start — TUN aktif")
          } catch (e: Throwable) {
            emitLog("[ERR] ${e.javaClass.simpleName}: ${e.message}")
            Log.e("TunnelService", "start error", e)
            stopTunnel()
          }
        }, "tunnel-start").start()
        return START_NOT_STICKY
      }
      else -> {
        stopTunnel()
        return START_NOT_STICKY
      }
    }
  }

  override fun usePlatformAutoDetectInterfaceControl(): Boolean = true
  override fun autoDetectInterfaceControl(fd: Int) {
    try { protect(fd) } catch (_: Throwable) {}
  }

  override fun openTun(options: TunOptions): Int {
    val builder = Builder()
      .setSession("ALL TUNNEL")
      .setMtu(1400)
      .addAddress("172.19.0.1", 30)
      .addRoute("0.0.0.0", 0)
      .addDnsServer("1.1.1.1")
    try { builder.addDisallowedApplication(packageName) } catch (_: Throwable) {}
    val pfd = builder.establish() ?: throw IllegalStateException("Gagal membuat TUN")
    vpnInterface = pfd
    emitLog("[OK] openTun fd=${pfd.fd}")
    return pfd.fd
  }

  override fun useProcFS(): Boolean = false
  override fun findConnectionOwner(
    ipProtocol: Int,
    sourceAddress: String?,
    sourcePort: Int,
    destinationAddress: String?,
    destinationPort: Int
  ): Int = -1
  override fun packageNameByUid(uid: Int): String = ""
  override fun uidByPackageName(packageName: String?): Int = 0
  override fun usePlatformDefaultInterfaceMonitor(): Boolean = true
  override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener?) {}
  override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener?) {}
  override fun usePlatformInterfaceGetter(): Boolean = true
  override fun getInterfaces(): NetworkInterfaceIterator = object : NetworkInterfaceIterator {
    override fun hasNext(): Boolean = false
    override fun next(): NetworkInterface = throw NoSuchElementException()
  }
  override fun underNetworkExtension(): Boolean = false
  override fun includeAllNetworks(): Boolean = false
  override fun clearDNSCache() {}
  override fun readWIFIState(): WIFIState? = null
  override fun sendNotification(notification: io.nekohasekai.libbox.Notification?) {}
  override fun writeLog(message: String?) {
    if (!message.isNullOrBlank()) emitLog("[libbox] ${message.trim()}")
  }

  private fun startForegroundNotif(text: String) {
    val mgr = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      mgr.createNotificationChannel(
        NotificationChannel(CHANNEL_ID, "ALL TUNNEL", NotificationManager.IMPORTANCE_LOW)
      )
    }
    val openIntent = PendingIntent.getActivity(
      this, 0, Intent(this, MainActivity::class.java),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
    val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
      .setSmallIcon(android.R.drawable.ic_lock_lock)
      .setContentTitle("ALL TUNNEL")
      .setContentText(text)
      .setOngoing(true)
      .setContentIntent(openIntent)
      .build()
    if (Build.VERSION.SDK_INT >= 34) {
      startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
    } else {
      startForeground(NOTIF_ID, notif)
    }
  }

  private fun stopTunnel() {
    isRunning = false
    val svc = boxService; boxService = null
    val pfd = vpnInterface; vpnInterface = null
    emitStatus(false, "Disconnected")
    Thread({
      try { svc?.close() } catch (_: Throwable) {}
      try { pfd?.close() } catch (_: Throwable) {}
      try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Throwable) {}
      try { stopSelf() } catch (_: Throwable) {}
    }, "tunnel-stop").start()
  }

  private fun emitLog(msg: String) {
    sendBroadcast(Intent(ACTION_LOG).setPackage(packageName).putExtra(EXTRA_TEXT, msg))
  }

  private fun emitStatus(running: Boolean, text: String) {
    sendBroadcast(
      Intent(ACTION_STATUS)
        .setPackage(packageName)
        .putExtra(EXTRA_RUNNING, running)
        .putExtra(EXTRA_TEXT, text)
    )
  }

  override fun onRevoke() {
    stopTunnel()
    super.onRevoke()
  }

  override fun onDestroy() {
    stopTunnel()
    super.onDestroy()
  }

  companion object {
    const val ACTION_START = "com.azis.alltunnel.START"
    const val ACTION_STOP = "com.azis.alltunnel.STOP"
    const val ACTION_LOG = "com.azis.alltunnel.LOG"
    const val ACTION_STATUS = "com.azis.alltunnel.STATUS"
    const val EXTRA_CONFIG_JSON = "config_json"
    const val EXTRA_TEXT = "text"
    const val EXTRA_RUNNING = "running"
    private const val CHANNEL_ID = "all_tunnel_min"
    private const val NOTIF_ID = 1001
    @Volatile private var libboxReady = false
    @Volatile var isRunning = false
  }
}
