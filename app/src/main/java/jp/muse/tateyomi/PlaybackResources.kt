package jp.muse.tateyomi

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager

/**
 * 読み上げ中だけ持つもの（音声フォーカス・ウェイク・イヤホン監視）。
 * システム音声版（[ReadAloud]）と VOICEVOX 版（[VoicevoxReadAloud]）で共通。
 *
 * 通話や他アプリの再生が来たりイヤホンを抜いたりしたら、重ねて読み続けず
 * [onPauseRequest] で一時停止してもらう（再開は読み上げボタンのタップ）。
 */
class PlaybackResources(
    private val context: Context,
    private val onPauseRequest: () -> Unit
) {
    private var audioFocusRequest: AudioFocusRequest? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var noisyReceiver: BroadcastReceiver? = null

    /** 再生開始時に呼ぶ。 */
    fun acquire() {
        requestAudioFocus()
        acquireWakeLock()
        registerNoisyReceiver()
    }

    /** 一時停止・停止・終了時に呼ぶ。全部返す。 */
    fun release() {
        abandonAudioFocus()
        releaseWakeLock()
        unregisterNoisyReceiver()
    }

    private fun requestAudioFocus() {
        // 前回のリクエストを持ったまま新しく要求すると、古い方に
        // フォーカス喪失が通知されて即一時停止してしまう（再生中の
        // ジャンプや再開で音が出なかった原因）。先に返してから要求する。
        abandonAudioFocus()
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setOnAudioFocusChangeListener({ change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS ||
                    change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
                    change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK
                ) {
                    onPauseRequest()
                }
            }, Handler(Looper.getMainLooper()))
            .build()
        audioFocusRequest = request
        am.requestAudioFocus(request)
    }

    private fun abandonAudioFocus() {
        val request = audioFocusRequest ?: return
        audioFocusRequest = null
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.abandonAudioFocusRequest(request)
    }

    /**
     * 読み上げ中は CPU を起こしておく。画面を消して聞いているときに
     * 端末が寝てしまうと、話の終わりの通知や次話への自動遷移が
     * 画面を点けるまで遅れることがあるため。話ごとに取り直すので
     * 上限は2時間で十分（取り忘れても自然に切れる）。
     */
    private fun acquireWakeLock() {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val lock = wakeLock ?: pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK, "TateYomi:ReadAloud"
        ).also {
            it.setReferenceCounted(false)
            wakeLock = it
        }
        lock.acquire(2 * 60 * 60 * 1000L)
    }

    private fun releaseWakeLock() {
        val lock = wakeLock ?: return
        if (lock.isHeld) lock.release()
    }

    /** イヤホンを抜いたらスピーカーから大音量で流れ続けないよう一時停止する。 */
    private fun registerNoisyReceiver() {
        if (noisyReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                onPauseRequest()
            }
        }
        noisyReceiver = receiver
        context.registerReceiver(
            receiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        )
    }

    private fun unregisterNoisyReceiver() {
        val receiver = noisyReceiver ?: return
        noisyReceiver = null
        try {
            context.unregisterReceiver(receiver)
        } catch (e: IllegalArgumentException) {
            // 既に解除済みなら何もしない。
        }
    }
}
