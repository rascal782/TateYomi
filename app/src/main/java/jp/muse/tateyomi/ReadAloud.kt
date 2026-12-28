package jp.muse.tateyomi

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * 本文の読み上げ（システムのテキスト読み上げエンジンを使う）。
 *
 * VOICEVOX の声を使った読み上げエンジンアプリが入っていれば、設定の
 * エンジン選択でそれを選ぶことで同じ仕組みで使える。アプリ内蔵の
 * VOICEVOX CORE 版は [VoicevoxReadAloud] で、どちらも [SpeechPlayer] の
 * 同じ契約（チャンク列・開始通知・終了通知）で呼び出し側から使える。
 *
 * テキストは文単位のチャンクに分けて順に読み上げる。一時停止は
 * エンジンに pause が無いため「止めて、再開時に現在のチャンクの
 * 先頭から読み直す」方式。停止・再開のたびに世代番号（generation）を
 * 進め、古い発話のコールバックを無視する。
 */
/**
 * 読み上げプレイヤーの共通契約。システム音声版 [ReadAloud] と
 * VOICEVOX CORE 版 [VoicevoxReadAloud] が実装する。
 */
interface SpeechPlayer {
    val state: ReadAloud.State
    /** エンジンの初期化を待っている（まだ読み始めていないが開始要求は生きている）。 */
    val isStarting: Boolean
    fun start(chunks: List<ReadAloud.Chunk>, startIndex: Int, enginePackage: String, rate: Float)
    fun pause()
    fun resume(rate: Float)
    fun stop()
    fun shutdown()
}

class ReadAloud(
    private val context: Context,
    private val listener: Listener
) : SpeechPlayer {
    interface Listener {
        /** チャンクの読み上げが始まった。offset は本文先頭からの文字数、length はチャンクの文字数。 */
        fun onChunkStart(offset: Int, length: Int)
        /** 最後のチャンクまで読み終わった。 */
        fun onFinishedAll()
        /** 状態（再生中／一時停止／停止）が変わった。 */
        fun onStateChanged()
        /** 読み上げを開始・継続できなかった。 */
        fun onError(message: String)
    }

    /** 読み上げの単位。[paraStart] は段落の先頭（前に少し間を置く）。 */
    data class Chunk(val text: String, val offset: Int, val paraStart: Boolean = false)

    enum class State { IDLE, PLAYING, PAUSED }

    // 発話コールバックは別スレッドから来ることがあるため Volatile。
    @Volatile
    override var state: State = State.IDLE
        private set

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var currentEngine: String? = null // 現在の tts が使っているエンジン（""=デフォルト）
    private var chunks: List<Chunk> = emptyList()
    private var currentIndex = 0 // 最後に読み上げを開始したチャンク
    @Volatile private var generation = 0
    private var successCount = 0 // この世代で正常に読み終えたチャンク数
    private var errorStreak = 0 // 連続エラー数（全滅時に次話へ進み続けないため）
    // ハイライト・位置追従へ通知済みの最新チャンク。エンジンによっては
    // onStart が来ないことがあるため、開始直後と onDone でも通知し、
    // ここで二重通知を防ぐ。
    private var lastNotifiedIndex = -1
    private var pendingStart: (() -> Unit)? = null // エンジン初期化待ちの開始処理
    private val playbackResources = PlaybackResources(context) { pause() }

    override val isStarting: Boolean
        get() = pendingStart != null

    /**
     * [chunks] を [startIndex] から読み上げる。[enginePackage] が空なら
     * システムのデフォルトエンジン、そうでなければそのエンジンを使う
     * （エンジンが変わったら作り直す）。[rate] は速度（1.0=標準）。
     */
    override fun start(chunks: List<Chunk>, startIndex: Int, enginePackage: String, rate: Float) {
        if (chunks.isEmpty()) {
            listener.onError("読み上げる本文がありませんでした")
            return
        }
        this.chunks = chunks
        currentIndex = startIndex.coerceIn(0, chunks.size - 1)
        ensureTts(enginePackage) {
            val engine = tts ?: return@ensureTts
            // 日本語が使えないと申告するエンジンでも、実際は日本語を
            // 読めることがある（VOICEVOX系など）ため、ここでは止めない。
            engine.language = Locale.JAPANESE
            engine.setSpeechRate(rate.coerceIn(0.5f, 2.0f))
            queueFrom(currentIndex)
        }
        // 初期化待ちの間もボタン表示を「開始済み」にできるよう通知する。
        listener.onStateChanged()
    }

    /** 一時停止。もう一度 [resume] すると現在のチャンクの先頭から読み直す。 */
    override fun pause() {
        if (state != State.PLAYING) return
        generation++
        tts?.stop()
        state = State.PAUSED
        playbackResources.release()
        listener.onStateChanged()
    }

    /** 一時停止からの再開。速度は再開時点の設定を反映する。 */
    override fun resume(rate: Float) {
        if (state != State.PAUSED) return
        val engine = tts
        if (engine == null || !ttsReady) {
            state = State.IDLE
            listener.onStateChanged()
            listener.onError("読み上げエンジンが使えませんでした")
            return
        }
        engine.setSpeechRate(rate.coerceIn(0.5f, 2.0f))
        queueFrom(currentIndex)
    }

    /** 読み上げを完全に止める。 */
    override fun stop() {
        if (state == State.IDLE && pendingStart == null) return
        generation++
        pendingStart = null
        tts?.stop()
        state = State.IDLE
        chunks = emptyList()
        playbackResources.release()
        listener.onStateChanged()
    }

    /** Activity 終了時に呼ぶ。 */
    override fun shutdown() {
        generation++
        pendingStart = null
        tts?.stop()
        tts?.shutdown()
        tts = null
        ttsReady = false
        currentEngine = null
        state = State.IDLE
        playbackResources.release()
    }

    /** エンジンを用意し、初期化が済んだら [block] を実行する。 */
    private fun ensureTts(enginePackage: String, block: () -> Unit) {
        if (tts != null && currentEngine == enginePackage) {
            if (ttsReady) block() else pendingStart = block
            return
        }
        // エンジン切り替え: 古いインスタンスは捨てて作り直す。
        generation++
        tts?.stop()
        tts?.shutdown()
        ttsReady = false
        currentEngine = enginePackage
        pendingStart = block
        val initListener = TextToSpeech.OnInitListener { status ->
            if (status == TextToSpeech.SUCCESS) {
                ttsReady = true
                tts?.setOnUtteranceProgressListener(progressListener)
                val pending = pendingStart
                pendingStart = null
                pending?.invoke()
            } else {
                pendingStart = null
                state = State.IDLE
                playbackResources.release()
                listener.onStateChanged()
                listener.onError("読み上げエンジンを初期化できませんでした")
            }
        }
        tts = if (enginePackage.isEmpty()) {
            TextToSpeech(context, initListener)
        } else {
            TextToSpeech(context, initListener, enginePackage)
        }
    }

    /** チャンク開始を通知する（同じチャンクの二重通知はしない）。 */
    private fun notifyChunkStart(index: Int) {
        if (index <= lastNotifiedIndex) return
        val chunk = chunks.getOrNull(index) ?: return
        lastNotifiedIndex = index
        currentIndex = index
        listener.onChunkStart(chunk.offset, chunk.text.length)
    }

    /** [index] 以降のチャンクをすべてキューに入れて読み始める。 */
    private fun queueFrom(index: Int) {
        val engine = tts ?: return
        generation++
        val gen = generation
        successCount = 0
        errorStreak = 0
        lastNotifiedIndex = -1
        engine.stop()
        playbackResources.acquire()
        state = State.PLAYING
        listener.onStateChanged()
        // エンジンの onStart を待たず、最初のチャンクをすぐ通知する
        // （ハイライトと位置追従が遅れないように）。
        notifyChunkStart(index)
        for (i in index until chunks.size) {
            val chunk = chunks[i]
            if (chunk.paraStart && i > index) {
                // 段落の切れ目に少し間を置く（id は数値でないので無視される）。
                engine.playSilentUtterance(300, TextToSpeech.QUEUE_ADD, "silence")
            }
            engine.speak(chunk.text, TextToSpeech.QUEUE_ADD, Bundle(), "$gen:$i")
        }
    }

    private val progressListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {
            val (gen, index) = parseId(utteranceId) ?: return
            if (gen != generation || state != State.PLAYING) return
            notifyChunkStart(index)
        }

        override fun onDone(utteranceId: String?) {
            val (gen, index) = parseId(utteranceId) ?: return
            if (gen != generation || state != State.PLAYING) return
            successCount++
            errorStreak = 0
            if (index >= chunks.size - 1) {
                finishAll()
            } else {
                // onStart が来ないエンジンでも位置追従・ハイライトが
                // 進むよう、次のチャンク開始をここでも通知する。
                notifyChunkStart(index + 1)
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            val (gen, index) = parseId(utteranceId) ?: return
            if (gen != generation || state != State.PLAYING) return
            errorStreak++
            // エンジンが全く読めていない場合は、次話へ進み続ける前に止める。
            if (successCount == 0 && errorStreak >= 3) {
                // キューに残ったチャンクも止める。止めないと途中で
                // エンジンが回復したときに、状態表示なしで声だけ流れる。
                generation++
                tts?.stop()
                state = State.IDLE
                chunks = emptyList()
                playbackResources.release()
                listener.onStateChanged()
                listener.onError("このエンジンでは読み上げできませんでした")
                return
            }
            if (index >= chunks.size - 1) finishAll() else notifyChunkStart(index + 1)
        }

        override fun onStop(utteranceId: String?, interrupted: Boolean) {
            // 停止・一時停止は世代番号で管理しているので、ここでは何もしない。
        }
    }

    private fun finishAll() {
        state = State.IDLE
        chunks = emptyList()
        playbackResources.release()
        listener.onStateChanged()
        listener.onFinishedAll()
    }

    private fun parseId(utteranceId: String?): Pair<Int, Int>? {
        val parts = utteranceId?.split(":") ?: return null
        if (parts.size != 2) return null
        val gen = parts[0].toIntOrNull() ?: return null
        val index = parts[1].toIntOrNull() ?: return null
        return gen to index
    }
}
