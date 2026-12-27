package com.example.bgbrowser

import android.app.*
import android.content.Intent
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.IBinder
import android.os.PowerManager

class PlayService : Service() {
    companion object { var toggle: (() -> Unit)? = null }
    private lateinit var session: MediaSession
    private lateinit var lock: PowerManager.WakeLock

    override fun onCreate() {
        super.onCreate()
        lock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bgbrowser:play")
        lock.acquire()
        session = MediaSession(this, "bgbrowser")
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() { toggle?.invoke() }
            override fun onPause() { toggle?.invoke() }
        })
        session.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE)
            .setState(PlaybackState.STATE_PLAYING, 0, 1f).build())
        session.isActive = true

        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("play", "Playback", NotificationManager.IMPORTANCE_LOW))
        val flags = PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val press = PendingIntent.getService(this, 1,
            Intent(this, PlayService::class.java).setAction("toggle"), flags)
        startForeground(1, Notification.Builder(this, "play")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("BG Browser")
            .setContentText("Background playback is on")
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(Notification.Action.Builder(null, "Play / Pause", press).build())
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0))
            .build())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "toggle") toggle?.invoke()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        session.release()
        if (lock.isHeld) lock.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
