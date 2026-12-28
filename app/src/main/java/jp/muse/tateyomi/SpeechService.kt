package jp.muse.tateyomi

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder

/**
 * 読み上げ中の通知とメディアコントロール（音楽アプリのような再生／停止）。
 *
 * フォアグラウンドサービスとして動くことで、画面を消して聞いている間も
 * アプリが止められにくくなり、通知画面・ロック画面から一時停止／再開／
 * 停止ができる。実際の読み上げ制御は MainActivity が [controller] 経由で
 * 受け持つ（WebView と読み上げ状態はそちらにあるため）。
 */
class SpeechService : Service() {

    /** 通知・メディアボタンからの操作の受け口（MainActivity が登録する）。 */
    interface Controller {
        fun onPlayPause()
        fun onStop()
    }

    companion object {
        @Volatile
        var controller: Controller? = null

        private const val ACTION_UPDATE = "jp.muse.tateyomi.SPEECH_UPDATE"
        private const val ACTION_PLAY_PAUSE = "jp.muse.tateyomi.SPEECH_PLAY_PAUSE"
        private const val ACTION_STOP = "jp.muse.tateyomi.SPEECH_STOP"
        private const val ACTION_STOP_SERVICE = "jp.muse.tateyomi.SPEECH_STOP_SERVICE"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_PLAYING = "playing"
        private const val CHANNEL_ID = "read_aloud"
        private const val NOTIFICATION_ID = 1001

        /** 通知を表示／更新する（読み上げ開始・一時停止・再開・次話遷移時）。 */
        fun update(context: Context, title: String, playing: Boolean) {
            val intent = Intent(context, SpeechService::class.java).apply {
                action = ACTION_UPDATE
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_PLAYING, playing)
            }
            try {
                context.startForegroundService(intent)
            } catch (e: Exception) {
                // 画面オフの自動遷移直後など、背景からの開始が制限される
                // 場合がある。既に動いているサービスへは通常の開始で届く。
                try {
                    context.startService(intent)
                } catch (ignored: Exception) {
                    // 通知が出せなくても読み上げ自体は続ける。
                }
            }
        }

        /** 通知を消してサービスを止める（読み上げ終了・停止時）。 */
        fun stop(context: Context) {
            val intent = Intent(context, SpeechService::class.java).apply {
                action = ACTION_STOP_SERVICE
            }
            try {
                context.startService(intent)
            } catch (e: Exception) {
                context.stopService(Intent(context, SpeechService::class.java))
            }
        }
    }

    private var mediaSession: MediaSession? = null
    private var title: String = "読み上げ"
    private var playing: Boolean = false

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "読み上げ", NotificationManager.IMPORTANCE_LOW)
            )
        }
        mediaSession = MediaSession(this, "TateYomiReadAloud").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { SpeechService.controller?.onPlayPause() }
                override fun onPause() { SpeechService.controller?.onPlayPause() }
                override fun onStop() { SpeechService.controller?.onStop() }
            })
            isActive = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_UPDATE -> {
                title = intent.getStringExtra(EXTRA_TITLE)?.ifEmpty { "読み上げ" } ?: "読み上げ"
                playing = intent.getBooleanExtra(EXTRA_PLAYING, false)
                showNotification()
            }
            ACTION_PLAY_PAUSE -> SpeechService.controller?.onPlayPause()
            ACTION_STOP -> SpeechService.controller?.onStop()
            ACTION_STOP_SERVICE -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            else -> showNotification()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        mediaSession?.isActive = false
        mediaSession?.release()
        mediaSession = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun showNotification() {
        val session = mediaSession ?: return
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "縦読み TateYomi")
                .build()
        )
        session.setPlaybackState(
            PlaybackState.Builder()
                .setState(
                    if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f
                )
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP
                )
                .build()
        )
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        fun serviceAction(action: String, requestCode: Int): PendingIntent =
            PendingIntent.getService(
                this, requestCode,
                Intent(this, SpeechService::class.java).apply { this.action = action },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(if (playing) "読み上げ中" else "一時停止中")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(
                if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (playing) "一時停止" else "再生",
                serviceAction(ACTION_PLAY_PAUSE, 1)
            )
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "停止",
                serviceAction(ACTION_STOP, 2)
            )
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1)
            )
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }
}
