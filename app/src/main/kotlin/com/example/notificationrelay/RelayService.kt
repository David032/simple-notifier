package com.example.notificationrelay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelUuid
import android.util.Log
import java.util.ArrayDeque
import java.util.UUID

class RelayService : Service() {
    companion object {
        private val SERVICE_UUID: UUID = UUID.fromString("6c0b9a00-7c37-46a9-81a2-d7c43d064821")
        private val EVENT_UUID: UUID = UUID.fromString("6c0b9a01-7c37-46a9-81a2-d7c43d064821")
        private val CCC_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val CHANNEL = "relay"
        private const val NOTIFICATION_ID = 1
        private const val MAX_QUEUED_FRAMES = 1024
        private const val STOP = "com.example.notificationrelay.STOP"
        @Volatile private var instance: RelayService? = null
        @Volatile var status = "stopped"
            private set

        fun isRunning(): Boolean = instance != null

        fun publish(bytes: ByteArray) {
            val service = instance ?: return
            service.main.post { service.enqueue(bytes) }
        }

        fun listenerDisconnected() {
            val service = instance ?: return
            service.main.post {
                if (instance === service) service.fail("Notification listener disconnected")
            }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<ByteArray>()
    private var server: BluetoothGattServer? = null
    private var event: BluetoothGattCharacteristic? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var client: BluetoothDevice? = null
    private var mtu = 23
    private var recordId = 0
    private var subscribed = false
    private var inFlight = false
    private val timeout = Runnable { disconnect("Receiver did not acknowledge an indication") }

    override fun onCreate() {
        super.onCreate()
        instance = this
        status = "starting"
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Relay status", NotificationManager.IMPORTANCE_LOW))
        startForeground(NOTIFICATION_ID, makeNotification("Starting BLE relay"))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (server != null) return START_NOT_STICKY
        try {
            val manager = getSystemService(BluetoothManager::class.java)
            val adapter = manager?.adapter
            if (adapter == null || !adapter.isEnabled || !adapter.isMultipleAdvertisementSupported) {
                fail("Bluetooth or BLE advertising unavailable")
                return START_NOT_STICKY
            }
            advertiser = adapter.bluetoothLeAdvertiser
            val currentServer = manager.openGattServer(this, gattCallback)
            server = currentServer
            if (advertiser == null || currentServer == null) {
                fail("Could not open BLE GATT server")
                return START_NOT_STICKY
            }
            val service = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
            val characteristic = BluetoothGattCharacteristic(EVENT_UUID, BluetoothGattCharacteristic.PROPERTY_INDICATE, 0)
            event = characteristic
            characteristic.addDescriptor(
                BluetoothGattDescriptor(
                    CCC_UUID,
                    BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED or BluetoothGattDescriptor.PERMISSION_WRITE_ENCRYPTED
                )
            )
            service.addCharacteristic(characteristic)
            if (!currentServer.addService(service)) fail("Could not register BLE service")
        } catch (e: SecurityException) {
            Log.e("NotificationRelay", "Bluetooth permission unavailable", e)
            fail("Bluetooth permission unavailable")
        }
        return START_NOT_STICKY
    }

    private fun makeNotification(text: String): Notification {
        val open = Intent(this, MainActivity::class.java)
        val stop = Intent(this, RelayService::class.java).setAction(STOP)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Notification Relay")
            .setContentText(text)
            .setContentIntent(PendingIntent.getActivity(this, 0, open, flags))
            .addAction(
                Notification.Action.Builder(null, "Stop", PendingIntent.getService(this, 1, stop, flags)).build()
            )
            .setOngoing(true)
            .build()
    }

    private fun updateStatus(value: String) {
        status = value
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, makeNotification(value))
    }

    private fun fail(message: String) {
        Log.e("NotificationRelay", message)
        status = "Error: $message"
        stopSelf()
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settings: AdvertiseSettings) {
            main.post {
                if (instance !== this@RelayService) return@post
                updateStatus("Advertising; waiting for a receiver")
            }
        }

        override fun onStartFailure(errorCode: Int) {
            main.post {
                if (instance === this@RelayService) fail("Advertising failed ($errorCode)")
            }
        }
    }

    private val gattCallback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(result: Int, service: BluetoothGattService) {
            main.post {
                if (instance !== this@RelayService) return@post
                if (result != BluetoothGatt.GATT_SUCCESS) {
                    fail("BLE service registration failed ($result)")
                    return@post
                }
                try {
                    val settings = AdvertiseSettings.Builder()
                        .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_POWER)
                        .setConnectable(true).setTimeout(0).build()
                    val data = AdvertiseData.Builder()
                        .addServiceUuid(ParcelUuid(SERVICE_UUID)).setIncludeDeviceName(false).build()
                    val currentAdvertiser = advertiser
                    if (currentAdvertiser == null) {
                        fail("BLE advertiser unavailable")
                        return@post
                    }
                    currentAdvertiser.startAdvertising(settings, data, advertiseCallback)
                } catch (e: SecurityException) {
                    fail("Bluetooth permission unavailable")
                }
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, result: Int, state: Int) {
            main.post {
                if (instance !== this@RelayService) return@post
                val currentServer = server ?: return@post
                try {
                    if (state == BluetoothProfile.STATE_CONNECTED && result == BluetoothGatt.GATT_SUCCESS) {
                        if (client != null && client != device) {
                            currentServer.cancelConnection(device)
                            return@post
                        }
                        client = device
                        mtu = 23
                        if (device.bondState == BluetoothDevice.BOND_NONE && !device.createBond()) {
                            disconnect("Could not initiate pairing")
                        } else {
                            updateStatus("Receiver connected; pair and subscribe")
                        }
                    } else if (device == client) {
                        clearClient()
                        updateStatus("Advertising; waiting for a receiver")
                    }
                } catch (e: SecurityException) {
                    fail("Bluetooth permission unavailable")
                }
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, value: Int) {
            main.post { if (device == client) mtu = maxOf(23, value) }
        }

        override fun onDescriptorReadRequest(
            device: BluetoothDevice, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor
        ) {
            main.post {
                val currentServer = server ?: return@post
                try {
                    if (device != client || device.bondState != BluetoothDevice.BOND_BONDED || CCC_UUID != descriptor.uuid) {
                        currentServer.sendResponse(device, requestId, BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION, 0, null)
                    } else if (offset != 0) {
                        currentServer.sendResponse(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET, 0, null)
                    } else {
                        currentServer.sendResponse(
                            device, requestId, BluetoothGatt.GATT_SUCCESS, 0,
                            if (subscribed) BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                            else BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
                        )
                    }
                } catch (e: SecurityException) {
                    fail("Bluetooth permission unavailable")
                }
            }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?
        ) {
            val copy = value?.clone() ?: byteArrayOf()
            main.post { handleSubscription(device, requestId, descriptor, preparedWrite, responseNeeded, offset, copy) }
        }

        override fun onNotificationSent(device: BluetoothDevice, result: Int) {
            main.post {
                if (device != client || !inFlight) return@post
                main.removeCallbacks(timeout)
                inFlight = false
                if (result != BluetoothGatt.GATT_SUCCESS) {
                    disconnect("Indication failed ($result)")
                    return@post
                }
                pump()
            }
        }
    }

    private fun handleSubscription(
        device: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor,
        prepared: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray
    ) {
        val currentServer = server ?: return
        try {
            val enable = value.contentEquals(BluetoothGattDescriptor.ENABLE_INDICATION_VALUE)
            val disable = value.contentEquals(BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE)
            val result = if (device != client || device.bondState != BluetoothDevice.BOND_BONDED || CCC_UUID != descriptor.uuid) {
                BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION
            } else if (prepared || offset != 0 || (!enable && !disable)) {
                BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED
            } else {
                subscribed = enable
                if (!enable) queue.clear()
                updateStatus(if (enable) "Paired receiver subscribed" else "Receiver connected; pair and subscribe")
                BluetoothGatt.GATT_SUCCESS
            }
            if (responseNeeded) currentServer.sendResponse(device, requestId, result, 0, null)
        } catch (e: SecurityException) {
            fail("Bluetooth permission unavailable")
        }
    }

    private fun enqueue(bytes: ByteArray) {
        if (instance !== this || !subscribed || client == null || server == null) return
        if (bytes.size > FrameCodec.MAX_RECORD_BYTES || bytes.isEmpty()) {
            Log.w("NotificationRelay", "Notification too large; dropped")
            return
        }
        val frames = FrameCodec.encode(bytes, mtu, recordId++)
        if (queue.size + frames.size > MAX_QUEUED_FRAMES) {
            Log.w("NotificationRelay", "Receiver queue full; notification dropped")
            return
        }
        queue.addAll(frames)
        pump()
    }

    private fun pump() {
        val currentServer = server ?: return
        val currentClient = client ?: return
        val characteristic = event ?: return
        if (!subscribed || inFlight || queue.isEmpty()) return
        try {
            if (currentClient.bondState != BluetoothDevice.BOND_BONDED) {
                disconnect("Receiver is no longer paired")
                return
            }
            val frame = queue.removeFirst()
            val accepted = if (Build.VERSION.SDK_INT >= 33) {
                currentServer.notifyCharacteristicChanged(currentClient, characteristic, true, frame) == BluetoothStatusCodes.SUCCESS
            } else {
                characteristic.value = frame
                currentServer.notifyCharacteristicChanged(currentClient, characteristic, true)
            }
            if (!accepted) {
                disconnect("Could not send indication")
                return
            }
            inFlight = true
            main.postDelayed(timeout, 10000)
        } catch (e: SecurityException) {
            fail("Bluetooth permission unavailable")
        }
    }

    private fun disconnect(message: String) {
        Log.w("NotificationRelay", message)
        try {
            val currentClient = client
            if (currentClient != null) server?.cancelConnection(currentClient)
        } catch (e: SecurityException) {
            fail("Bluetooth permission unavailable")
            return
        }
        clearClient()
        updateStatus("$message; waiting for receiver")
    }

    private fun clearClient() {
        main.removeCallbacks(timeout)
        client = null
        subscribed = false
        inFlight = false
        queue.clear()
        mtu = 23
    }

    override fun onDestroy() {
        instance = null
        clearClient()
        try {
            advertiser?.stopAdvertising(advertiseCallback)
            server?.close()
        } catch (e: SecurityException) {
            Log.e("NotificationRelay", "Bluetooth cleanup failed", e)
        }
        server = null
        if (!status.startsWith("Error:")) status = "stopped"
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
