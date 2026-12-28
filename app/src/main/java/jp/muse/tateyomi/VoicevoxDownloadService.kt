package jp.muse.tateyomi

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

/**
 * VOICEVOX の辞書・音声モデルダウンロード中にプロセスを前面扱いに保つ
 * フォアグラウンドサービス。
 *
 * ダウンロード自体は VoicevoxActivity のスレッドが行う。ここは通知に
 * 進捗を出し、画面を消したり他のアプリに移ったりしても途中で止められ
 * にくくするだけ。終わったら完了通知を残して止まる。
 */
class VoicevoxDownloadService : Service() {

    companion object {
        private const val ACTION_START = "jp.muse.tateyomi.VV_DOWNLOAD_START"
        private const val ACTION_PROGRESS = "jp.muse.tateyomi.VV_DOWNLOAD_PROGRESS"
        private const val ACTION_FINISH = "jp.muse.tateyomi.VV_DOWNLOAD_FINISH"
        private const val EXTRA_LABEL = "label"
        private const val EXTRA_PERCENT = "percent"
        private const val EXTRA_MESSAGE = "message"
        private const val CHANNEL_ID = "voicevox_download"
        private const val NOTIFICATION_ID = 1002
        private const val DONE_NOTIFICATION_ID = 1003

        fun start(context: Context, label: String) {
            val intent = Intent(context, VoicevoxDownloadService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_LABEL, label)
            }
            try {
                context.startForegroundService(intent)
            } catch (e: Exception) {
                // 開始できなくてもダウンロード自体は続ける（従来動作）。
            }
        }

        fun progress(context: Context, label: String, percent: Int) {
            val intent = Intent(context, VoicevoxDownloadService::class.java).apply {
                action = ACTION_PROGRESS
                putExtra(EXTRA_LABEL, label)
                putExtra(EXTRA_PERCENT, percent)
            }
            try {
                context.startService(intent)
            } catch (e: Exception) {
                // 進捗表示だけなので失敗しても何もしない。
            }
        }

        fun finish(context: Context, message: String) {
            val intent = Intent(context, VoicevoxDownloadService::class.java).apply {
                action = ACTION_FINISH
                putExtra(EXTRA_MESSAGE, message)
            }
            try {
                context.startService(intent)
            } catch (e: Exception) {
                context.stopService(Intent(context, VoicevoxDownloadService::class.java))
            }
        }
    }

    private var label: String = "VOICEVOX"
    private var percent: Int = -1

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID, "VOICEVOXダウンロード",
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                label = intent.getStringExtra(EXTRA_LABEL) ?: "VOICEVOX"
                percent = -1
                showProgress()
            }
            ACTION_PROGRESS -> {
                label = intent.getStringExtra(EXTRA_LABEL) ?: label
                percent = intent.getIntExtra(EXTRA_PERCENT, -1)
                showProgress()
            }
            ACTION_FINISH -> {
                val message = intent.getStringExtra(EXTRA_MESSAGE)
                stopForeground(STOP_FOREGROUND_REMOVE)
                if (!message.isNullOrEmpty()) showDone(message)
                stopSelf()
            }
            else -> showProgress()
        }
        return START_NOT_STICKY
    }

    // Android 15 以降、dataSync 型には時間制限がある。制限に達したら
    // システムに止められる前に自分で畳む（ダウンロードは失敗扱いになり、
    // 一時ファイルは残らない作り）。
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun openAppIntent(): PendingIntent =
        PendingIntent.getActivity(
            this, 0,
            Intent(this, VoicevoxActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun showProgress() {
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("$label をダウンロード中")
            .setContentText(
                if (percent >= 0) "$percent%（画面を消しても続きます）"
                else "画面を消しても続きます"
            )
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(openAppIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (percent >= 0) {
            builder.setProgress(100, percent, false)
        } else {
            builder.setProgress(0, 0, true)
        }
        val notification = builder.build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun showDone(message: String) {
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("VOICEVOXダウンロード")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java)
            .notify(DONE_NOTIFICATION_ID, notification)
    }
}
