package com.dynamic.island

import android.app.Notification
import android.content.ComponentName
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class NotifListener : NotificationListenerService() {
    private var msm: MediaSessionManager? = null
    private var current: MediaController? = null
    private var lastTitle: String? = null

    private val cb = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) { announce(metadata); Bus.refresh() }
        override fun onPlaybackStateChanged(state: PlaybackState?) { Bus.refresh() }
        override fun onSessionDestroyed() { Bus.refresh() }
    }
    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { pick(it) }

    private fun pick(list: List<MediaController>?) {
        if (!Prefs.get(this, "f_media")) {
            try { current?.unregisterCallback(cb) } catch (e: Exception) {}
            current = null
            Bus.controller = null
            Bus.refresh()
            return
        }
        val next = list?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: list?.firstOrNull()
        if (next?.sessionToken != current?.sessionToken) {
            try { current?.unregisterCallback(cb) } catch (e: Exception) {}
            current = next
            try { current?.registerCallback(cb) } catch (e: Exception) {}
        }
        Bus.controller = current
        Bus.refresh()
    }

    private fun announce(m: MediaMetadata?) {
        if (!Prefs.get(this, "f_media")) return
        val t = m?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: return
        if (t == lastTitle) return
        lastTitle = t
        val a = m.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: ""
        Bus.post(IslandEvent("media", "♪", t, a, durationMs = 4000))
    }

    override fun onListenerConnected() {
        try {
            msm = getSystemService(MediaSessionManager::class.java)
            val cn = ComponentName(this, NotifListener::class.java)
            msm?.addOnActiveSessionsChangedListener(sessionsListener, cn)
            pick(msm?.getActiveSessions(cn))
        } catch (e: SecurityException) {}
    }

    override fun onListenerDisconnected() {
        try { msm?.removeOnActiveSessionsChangedListener(sessionsListener) } catch (e: Exception) {}
        try { current?.unregisterCallback(cb) } catch (e: Exception) {}
        current = null
        Bus.controller = null
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (!Prefs.get(this, "f_notif")) return
        if (sbn.packageName == packageName) return
        val n = sbn.notification
        if (n.flags and Notification.FLAG_ONGOING_EVENT != 0) return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (n.category == Notification.CATEGORY_TRANSPORT || n.category == Notification.CATEGORY_CALL ||
            n.category == Notification.CATEGORY_PROGRESS) return
        val ex = n.extras
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return
        val text = ex.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
        val app = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
        } catch (e: Exception) { sbn.packageName }
        val icon = try { n.getLargeIcon()?.loadDrawable(this) ?: n.smallIcon?.loadDrawable(this) } catch (e: Exception) { null }
        val pi = n.contentIntent
        val acts = mutableListOf<Action>()
        if (pi != null) acts += Action("Open") { try { pi.send() } catch (e: Exception) {} }
        acts += Action("Dismiss") { try { cancelNotification(sbn.key) } catch (e: Exception) {} }
        Bus.post(IslandEvent("n:" + sbn.key, "🔔", "$app: $title", text, icon, acts, 5000, priority = 2))
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        Bus.clear("n:" + sbn.key)
    }
}
