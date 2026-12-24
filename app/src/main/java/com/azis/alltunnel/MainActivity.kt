package com.azis.alltunnel

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {
  private lateinit var tvStatus: TextView
  private lateinit var tvLog: TextView
  private lateinit var etHost: EditText
  private lateinit var etPort: EditText
  private lateinit var etUuid: EditText
  private lateinit var etPath: EditText
  private lateinit var etHostHeader: EditText
  private lateinit var etSni: EditText
  private lateinit var cbTls: CheckBox
  private lateinit var cbAllowInsecure: CheckBox
  private lateinit var btnConnect: Button
  private var pendingJson: String? = null
  private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

  private val vpnLauncher = registerForActivityResult(
    ActivityResultContracts.StartActivityForResult()
  ) { res ->
    if (res.resultCode == RESULT_OK) {
      pendingJson?.let { startVpn(it) }
    } else {
      appendLog("Izin VPN ditolak.")
    }
  }

  private val receiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
      when (intent?.action) {
        TunnelService.ACTION_LOG -> intent.getStringExtra(TunnelService.EXTRA_TEXT)?.let { appendLog(it) }
        TunnelService.ACTION_STATUS -> {
          val running = intent.getBooleanExtra(TunnelService.EXTRA_RUNNING, false)
          val text = intent.getStringExtra(TunnelService.EXTRA_TEXT) ?: "Disconnected"
          updateStatus(running, text)
        }
      }
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContentView(R.layout.activity_main)
    tvStatus = findViewById(R.id.tvStatus)
    tvLog = findViewById(R.id.tvLog)
    etHost = findViewById(R.id.etHost)
    etPort = findViewById(R.id.etPort)
    etUuid = findViewById(R.id.etUuid)
    etPath = findViewById(R.id.etPath)
    etHostHeader = findViewById(R.id.etHostHeader)
    etSni = findViewById(R.id.etSni)
    cbTls = findViewById(R.id.cbTls)
    cbAllowInsecure = findViewById(R.id.cbAllowInsecure)
    btnConnect = findViewById(R.id.btnConnect)

    loadPrefs()

    findViewById<Button>(R.id.btnClear).setOnClickListener { tvLog.text = "" }
    btnConnect.setOnClickListener {
      if (TunnelService.isRunning) {
        startService(Intent(this, TunnelService::class.java).setAction(TunnelService.ACTION_STOP))
        return@setOnClickListener
      }
      val host = etHost.text.toString().trim()
      val port = etPort.text.toString().trim().toIntOrNull() ?: 443
      val uuid = etUuid.text.toString().trim()
      val path = etPath.text.toString().trim()
      val rawHostHeader = etHostHeader.text.toString().trim()
      val rawSni = etSni.text.toString().trim()
      val sni = rawSni.ifBlank { host }
      val tls = cbTls.isChecked
      val allowInsecure = cbAllowInsecure.isChecked
      if (host.isBlank() || uuid.isBlank()) {
        Toast.makeText(this, "Host dan UUID wajib diisi", Toast.LENGTH_SHORT).show()
        return@setOnClickListener
      }
      savePrefs(host, port, uuid, path, rawHostHeader, rawSni, tls, allowInsecure)
      val json = buildVmessJson(host, port, uuid, path, rawHostHeader, sni, tls, allowInsecure)
      pendingJson = json
      val prep = VpnService.prepare(this)
      if (prep != null) vpnLauncher.launch(prep) else startVpn(json)
    }

    if (Build.VERSION.SDK_INT >= 33 &&
      ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) {
      requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 10)
    }
  }

  override fun onStart() {
    super.onStart()
    val f = IntentFilter().apply {
      addAction(TunnelService.ACTION_LOG)
      addAction(TunnelService.ACTION_STATUS)
    }
    ContextCompat.registerReceiver(this, receiver, f, ContextCompat.RECEIVER_NOT_EXPORTED)
  }

  override fun onStop() {
    try { unregisterReceiver(receiver) } catch (_: Throwable) {}
    super.onStop()
  }

  private fun startVpn(json: String) {
    val i = Intent(this, TunnelService::class.java).apply {
      action = TunnelService.ACTION_START
      putExtra(TunnelService.EXTRA_CONFIG_JSON, json)
    }
    ContextCompat.startForegroundService(this, i)
  }

  private fun buildVmessJson(
    host: String,
    port: Int,
    uuid: String,
    path: String,
    hostHeader: String,
    sni: String,
    tls: Boolean,
    allowInsecure: Boolean
  ): String {
    val outbound = JSONObject().apply {
      put("type", "vmess")
      put("tag", "proxy")
      put("server", host)
      put("server_port", port)
      put("uuid", uuid)
      put("security", "auto")
      if (tls) {
        put("tls", JSONObject().apply {
          put("enabled", true)
          put("insecure", allowInsecure)
          put("server_name", sni)
        })
      }
      if (path.isNotBlank()) {
        val transport = JSONObject().apply {
          put("type", "ws")
          put("path", path)
        }
        if (hostHeader.isNotBlank()) {
          transport.put("headers", JSONObject().put("Host", hostHeader))
        }
        put("transport", transport)
      }
    }

    val dns = JSONObject().apply {
      put("servers", JSONArray()
        .put(JSONObject().put("tag", "dns-direct").put("address", "1.1.1.1").put("detour", "direct")))
      put("rules", JSONArray()
        .put(JSONObject().put("outbound", "any").put("server", "dns-direct")))
      put("final", "dns-direct")
      put("strategy", "ipv4_only")
    }

    val inbounds = JSONArray().put(
      JSONObject().apply {
        put("type", "tun")
        put("tag", "tun-in")
        put("address", JSONArray().put("172.19.0.1/30"))
        put("auto_route", true)
        put("strict_route", true)
      }
    )

    val outbounds = JSONArray()
      .put(outbound)
      .put(JSONObject().put("type", "direct").put("tag", "direct"))
      .put(JSONObject().put("type", "dns").put("tag", "dns-out"))

    val route = JSONObject().apply {
      put("auto_detect_interface", true)
      put("rules", JSONArray()
        .put(JSONObject().put("protocol", "dns").put("outbound", "dns-out"))
        .put(JSONObject().put("ip_cidr", JSONArray().put("198.18.0.0/15")).put("outbound", "direct")))
      put("final", "proxy")
    }

    return JSONObject().apply {
      put("log", JSONObject().put("level", "info"))
      put("dns", dns)
      put("inbounds", inbounds)
      put("outbounds", outbounds)
      put("route", route)
    }.toString(2)
  }

  private fun updateStatus(running: Boolean, text: String) {
    tvStatus.text = "Status: $text"
    if (running) {
      tvStatus.setTextColor(0xFF065F46.toInt())
      tvStatus.setBackgroundColor(0xFFD1FAE5.toInt())
      btnConnect.text = "STOP"
    } else {
      tvStatus.setTextColor(0xFF991B1B.toInt())
      tvStatus.setBackgroundColor(0xFFFEE2E2.toInt())
      btnConnect.text = "CONNECT"
    }
  }

  private fun appendLog(msg: String) {
    val cur = tvLog.text.toString()
    val line = "[${timeFmt.format(Date())}] $msg"
    val next = if (cur.isBlank()) line else "$cur\n$line"
    tvLog.text = if (next.length > 5000) next.takeLast(5000) else next
  }

  private fun prefs() = getSharedPreferences("vmess_min", MODE_PRIVATE)
  private fun savePrefs(
    host: String,
    port: Int,
    uuid: String,
    path: String,
    hostHeader: String,
    sni: String,
    tls: Boolean,
    allowInsecure: Boolean
  ) {
    prefs().edit()
      .putString("host", host)
      .putInt("port", port)
      .putString("uuid", uuid)
      .putString("path", path)
      .putString("host_header", hostHeader)
      .putString("sni", sni)
      .putBoolean("tls", tls)
      .putBoolean("allow_insecure", allowInsecure)
      .apply()
  }
  private fun loadPrefs() {
    val p = prefs()
    etHost.setText(p.getString("host", ""))
    etPort.setText(p.getInt("port", 443).toString())
    etUuid.setText(p.getString("uuid", ""))
    etPath.setText(p.getString("path", "/vmess-ws"))
    etHostHeader.setText(p.getString("host_header", ""))
    etSni.setText(p.getString("sni", ""))
    cbTls.isChecked = p.getBoolean("tls", true)
    cbAllowInsecure.isChecked = p.getBoolean("allow_insecure", true)
  }
}
