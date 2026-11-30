package com.example.notificationrelay

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private val refresh = object : Runnable {
        override fun run() {
            status.text = getString(
                R.string.status_format,
                getString(if (hasListenerAccess()) R.string.granted else R.string.not_granted),
                getString(if (NotificationRelayListener.connected) R.string.connected else R.string.not_connected),
                RelayService.status
            )
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val pad = (20 * resources.displayMetrics.density).toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        layout.addView(TextView(this).apply {
            setText(R.string.app_name)
            textSize = 26f
        })
        layout.addView(TextView(this).apply {
            setText(R.string.instructions)
            textSize = 16f
        })
        layout.addView(Button(this).apply {
            setText(R.string.grant_access)
            setOnClickListener { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        })
        if (Build.VERSION.SDK_INT >= 33) {
            layout.addView(Button(this).apply {
                setText(R.string.allow_status)
                setOnClickListener { requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 3) }
            })
        }
        layout.addView(Button(this).apply {
            setText(R.string.start_relay)
            setOnClickListener { startRelay() }
        })
        layout.addView(Button(this).apply {
            setText(R.string.stop_relay)
            setOnClickListener { stopService(Intent(this@MainActivity, RelayService::class.java)) }
        })
        status = TextView(this).apply {
            textSize = 16f
            gravity = Gravity.START
        }
        layout.addView(status)
        setContentView(ScrollView(this).apply { addView(layout) })
    }

    override fun onResume() {
        super.onResume()
        handler.post(refresh)
    }

    override fun onPause() {
        handler.removeCallbacks(refresh)
        super.onPause()
    }

    private fun hasListenerAccess(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        val ours = ComponentName(this, NotificationRelayListener::class.java)
        return enabled.split(":").any { ours == ComponentName.unflattenFromString(it) }
    }

    private fun startRelay() {
        if (!hasListenerAccess()) {
            Toast.makeText(this, "Grant notification access first.", Toast.LENGTH_LONG).show()
            return
        }
        val missing = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) != PackageManager.PERMISSION_GRANTED)
                missing.add(Manifest.permission.BLUETOOTH_ADVERTISE)
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
                missing.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), 1)
            return
        }
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null) {
            Toast.makeText(this, "Bluetooth is not available.", Toast.LENGTH_LONG).show()
        } else if (!adapter.isEnabled) {
            startActivityForResult(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), 2)
        } else {
            startForegroundService(Intent(this, RelayService::class.java))
        }
    }
}
