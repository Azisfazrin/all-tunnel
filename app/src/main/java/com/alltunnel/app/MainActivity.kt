package com.alltunnel.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var configInput: EditText
    private lateinit var toggleBtn: Button
    private lateinit var logView: TextView

    private val vpnLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            sendVpnAction(TunnelService.ACTION_START)
        } else {
            appendLog("Izin VPN ditolak.")
        }
    }

    private val notifLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { requestVpnAndStart() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 48, 32, 32)
        }

        val title = TextView(this).apply {
            text = "All Tunnel (libbox v1.10.7)"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, 24)
        }

        configInput = EditText(this).apply {
            hint = "Tempel config JSON sing-box di sini..."
            typeface = Typeface.MONOSPACE
            textSize = 12f
            minLines = 8
            maxLines = 12
            isVerticalScrollBarEnabled = true
        }

        toggleBtn = Button(this).apply {
            text = if (TunnelService.isRunning) "STOP" else "START"
            setOnClickListener {
                if (TunnelService.isRunning) {
                    sendVpnAction(TunnelService.ACTION_STOP)
                } else {
                    checkNotifAndStart()
                }
            }
        }

        logView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            text = "Siap.\n"
        }

        val logScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
            addView(logView)
        }

        root.addView(title)
        root.addView(configInput)
        root.addView(toggleBtn)
        root.addView(logScroll)
        setContentView(root)

        TunnelService.onLog = { msg -> runOnUiThread { appendLog(msg) } }
        TunnelService.onStateChange = { running ->
            runOnUiThread { toggleBtn.text = if (running) "STOP" else "START" }
        }
    }

    private fun checkNotifAndStart() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            requestVpnAndStart()
        }
    }

    private fun requestVpnAndStart() {
        val intent = VpnService.prepare(this)
        if (intent != null) {
            vpnLauncher.launch(intent)
        } else {
            sendVpnAction(TunnelService.ACTION_START)
        }
    }

    private fun sendVpnAction(action: String) {
        val intent = Intent(this, TunnelService::class.java).apply {
            this.action = action
            if (action == TunnelService.ACTION_START) {
                putExtra(TunnelService.EXTRA_CONFIG, configInput.text.toString())
            }
        }
        if (action == TunnelService.ACTION_START) {
            ContextCompat.startForegroundService(this, intent)
        } else {
            startService(intent)
        }
    }

    private fun appendLog(msg: String) {
        logView.append("$msg\n")
    }

    override fun onDestroy() {
        TunnelService.onLog = null
        TunnelService.onStateChange = null
        super.onDestroy()
    }
}
