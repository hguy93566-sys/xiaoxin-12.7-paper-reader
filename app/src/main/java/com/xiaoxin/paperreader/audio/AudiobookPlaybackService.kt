package com.xiaoxin.paperreader.audio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media.app.NotificationCompat.MediaStyle
import com.xiaoxin.paperreader.R
import com.xiaoxin.paperreader.ui.ReaderActivity

class AudiobookPlaybackService : Service() {

    companion object {
        const val CHANNEL_ID = "paper_reader_audiobook"
        const val NOTIF_ID = 1270

        const val ACTION_UPDATE_OR_START = "com.xiaoxin.paperreader.AUDIO_START"
        const val ACTION_STOP_SERVICE = "com.xiaoxin.paperreader.AUDIO_STOP_SERVICE"

        // Broadcasts sent back to ReaderActivity from Notification / Lockscreen / Bluetooth earbuds
        const val BROADCAST_CONTROL = "com.xiaoxin.paperreader.AUDIO_CONTROL_EVENT"
        const val EXTRA_CMD = "extra_cmd"
        const val CMD_TOGGLE_PLAY = "toggle_play"
        const val CMD_PREV = "prev_sentence"
        const val CMD_NEXT = "next_sentence"
        const val CMD_STOP = "stop_all"

        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_SUBTITLE = "extra_subtitle"
        const val EXTRA_IS_PLAYING = "extra_is_playing"

        @Volatile
        private var isServiceActive: Boolean = false

        fun updateNotification(
            context: Context,
            bookTitle: String,
            subtitle: String,
            isPlaying: Boolean
        ) {
            // Prevent Android 12-14 ForegroundServiceStartNotAllowedException if paused while service isn't active
            if (!isPlaying && !isServiceActive) return
            val intent = Intent(context, AudiobookPlaybackService::class.java).apply {
                action = ACTION_UPDATE_OR_START
                putExtra(EXTRA_TITLE, bookTitle)
                putExtra(EXTRA_SUBTITLE, subtitle)
                putExtra(EXTRA_IS_PLAYING, isPlaying)
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !isServiceActive) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun stopService(context: Context) {
            val intent = Intent(context, AudiobookPlaybackService::class.java).apply {
                action = ACTION_STOP_SERVICE
            }
            runCatching { context.stopService(intent) }
        }
    }

    private var mediaSession: MediaSessionCompat? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        isServiceActive = true
        ensureChannel()
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PaperReader:AudiobookLock").apply {
            setReferenceCounted(false)
        }

        mediaSession = MediaSessionCompat(this, "PaperReaderAudiobook").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() = sendCmd(CMD_TOGGLE_PLAY)
                override fun onPause() = sendCmd(CMD_TOGGLE_PLAY)
                override fun onSkipToNext() = sendCmd(CMD_NEXT)
                override fun onSkipToPrevious() = sendCmd(CMD_PREV)
                override fun onStop() = sendCmd(CMD_STOP)
            })
            isActive = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_SERVICE -> {
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            CMD_TOGGLE_PLAY, CMD_PREV, CMD_NEXT, CMD_STOP -> {
                sendCmd(intent.action!!)
                return START_NOT_STICKY
            }
            ACTION_UPDATE_OR_START -> {
                val title = intent.getStringExtra(EXTRA_TITLE) ?: "Giấy Mực 12.7"
                val sub = intent.getStringExtra(EXTRA_SUBTITLE) ?: "Đang đọc sách nói..."
                val playing = intent.getBooleanExtra(EXTRA_IS_PLAYING, true)
                if (playing) acquireWakeLock() else releaseWakeLock()

                updateMediaSessionState(title, sub, playing)
                val notif = buildNotification(title, sub, playing)
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        ServiceCompat.startForeground(
                            this,
                            NOTIF_ID,
                            notif,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                        )
                    } else {
                        startForeground(NOTIF_ID, notif)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun updateMediaSessionState(title: String, sub: String, playing: Boolean) {
        val session = mediaSession ?: return
        session.setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, sub)
                .build()
        )
        val state = if (playing) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED
        session.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(
                    PlaybackStateCompat.ACTION_PLAY or
                        PlaybackStateCompat.ACTION_PAUSE or
                        PlaybackStateCompat.ACTION_PLAY_PAUSE or
                        PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                        PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                        PlaybackStateCompat.ACTION_STOP
                )
                .setState(state, PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, 1.0f)
                .build()
        )
    }

    private fun buildNotification(title: String, subtitle: String, isPlaying: Boolean): Notification {
        val openIntent = Intent(this, ReaderActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPi = PendingIntent.getActivity(
            this,
            10,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        fun broadcastActionPi(cmd: String, reqCode: Int): PendingIntent {
            val i = Intent(BROADCAST_CONTROL).apply {
                setPackage(packageName)
                putExtra(EXTRA_CMD, cmd)
            }
            return PendingIntent.getBroadcast(
                this,
                reqCode,
                i,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        val playPauseLabel = if (isPlaying) "Tạm dừng" else "Tiếp tục"
        val playPauseIcon = if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setContentIntent(contentPi)
            .setOngoing(isPlaying)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(android.R.drawable.ic_media_previous, "Câu trước", broadcastActionPi(CMD_PREV, 11))
            .addAction(playPauseIcon, playPauseLabel, broadcastActionPi(CMD_TOGGLE_PLAY, 12))
            .addAction(android.R.drawable.ic_media_next, "Câu tiếp", broadcastActionPi(CMD_NEXT, 13))
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Tắt", broadcastActionPi(CMD_STOP, 14))
            .setStyle(
                MediaStyle()
                    .setMediaSession(mediaSession?.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .build()
    }

    private fun sendCmd(cmd: String) {
        val b = Intent(BROADCAST_CONTROL).apply {
            setPackage(packageName)
            putExtra(EXTRA_CMD, cmd)
        }
        sendBroadcast(b)
    }

    private fun acquireWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire(4 * 60 * 60 * 1000L) // Max 4h safety cap
            }
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Phát sách nói Giấy Mực 12.7",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Điều khiển nghe sách khi tắt màn hình hoặc trên màn hình khóa"
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }
    }

    override fun onDestroy() {
        isServiceActive = false
        releaseWakeLock()
        runCatching {
            mediaSession?.isActive = false
            mediaSession?.release()
        }
        mediaSession = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
