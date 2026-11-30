package com.example.notificationrelay

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import org.json.JSONException
import org.json.JSONObject

class NotificationRelayListener : NotificationListenerService() {
    companion object {
        @Volatile var connected = false
    }

    override fun onListenerConnected() {
        connected = true
    }

    override fun onListenerDisconnected() {
        connected = false
        RelayService.listenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || packageName == sbn.packageName || !RelayService.isRunning()) return
        val notification = sbn.notification ?: return
        val extras = notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)
        val text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)
        try {
            val json = JSONObject()
                .put("v", 1)
                .put("package", sbn.packageName)
                .put("postedAt", sbn.postTime)
                .put("title", limit(title, 256))
                .put("text", limit(text, 1024))
            RelayService.publish(json.toString().toByteArray(Charsets.UTF_8))
        } catch (e: JSONException) {
            Log.e("NotificationRelay", "Could not encode notification", e)
        }
    }

    private fun limit(value: CharSequence?, maxCodePoints: Int): String {
        val text = value?.toString() ?: return ""
        return if (text.codePointCount(0, text.length) <= maxCodePoints) text
        else text.substring(0, text.offsetByCodePoints(0, maxCodePoints))
    }
}
