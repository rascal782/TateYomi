package jp.muse.tateyomi

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * アプリ内蔵 VOICEVOX CORE での読み上げ。[ReadAloud]（システム音声版）と
 * 同じ [SpeechPlayer] 契約で、文単位チャンクを順に合成・再生する。
 *
 * 合成スレッドが先の文を合成しておく（先読み）ので、再生中の文が
 * 終わる頃には次の文が用意できている。一時停止はシステム音声版と同じ
 * 「止めて、再開時に現在のチャンクの先頭から読み直す」方式。
 * 停止・再開のたびに世代番号（generation）を進め、古いスレッドを止める。
 */
class VoicevoxReadAloud(
    private val context: Context,
    private val listener: ReadAloud.Listener
) : SpeechPlayer {

    @Volatile
    override var state: ReadAloud.State = ReadAloud.State.IDLE
        private set

    @Volatile private var starting = false
    override val isStarting: Boolean get() = starting

    private var chunks: List<ReadAloud.Chunk> = emptyList()
    @Volatile private var currentIndex = 0
    @Volatile private var generation = 0
    // 世代・状態・starting の遷移を直列化する。合成スレッドの「初期化完了」
    // とUI側の停止が重なると、止めたはずなのに PLAYING のまま残って
    // ウェイク・音声フォーカスを持ち続けてしまうため。
    private val stateLock = Any()
    @Volatile private var currentTrack: AudioTrack? = null
    private val playbackResources = PlaybackResources(context) { pause() }

    // 再開時に現在の文を合成し直さずに済むよう、直近の合成結果を覚える。
    // キーはチャンク番号だけなので、チャンク列が変わる start() では必ず
    // 捨てる（ダブルタップのジャンプは切り出した列を渡すため、番号が
    // ずれると別の文の音声が鳴ってしまう）。声・速度が変わった場合も捨てる。
    private val pcmCache = mutableMapOf<Int, VoicevoxEngine.PcmAudio>()
    private var cacheKey = ""

    override fun start(
        chunks: List<ReadAloud.Chunk>, startIndex: Int, enginePackage: String, rate: Float
    ) {
        if (chunks.isEmpty()) {
            listener.onError("読み上げる本文がありませんでした")
            return
        }
        val prefs = context.getSharedPreferences(Prefs.FILE_NAME, Context.MODE_PRIVATE)
        val modelFileName = prefs.getString(Prefs.VV_MODEL_FILE, null)
        val styleId = prefs.getInt(Prefs.VV_STYLE_ID, -1)
        if (modelFileName.isNullOrEmpty() || styleId < 0 ||
            !VoicevoxFiles.isDictReady(context) ||
            !VoicevoxFiles.isModelDownloaded(context, modelFileName)
        ) {
            listener.onError("設定の読み上げから、VOICEVOXの辞書と声をダウンロードして選んでね")
            return
        }
        // 先に世代を進めて、旧スレッドが新しいチャンク列を読まないようにする。
        synchronized(stateLock) {
            generation++
            this.chunks = chunks
            currentIndex = startIndex.coerceIn(0, chunks.size - 1)
        }
        synchronized(pcmCache) { pcmCache.clear() }
        queueFrom(currentIndex, modelFileName, styleId, rate)
        // 初期化待ちの間もボタン表示を「開始済み」にできるよう通知する。
        listener.onStateChanged()
    }

    override fun pause() {
        synchronized(stateLock) {
            if (state != ReadAloud.State.PLAYING) return
            generation++
            state = ReadAloud.State.PAUSED
            playbackResources.release()
        }
        stopCurrentTrack()
        listener.onStateChanged()
    }

    override fun resume(rate: Float) {
        if (state != ReadAloud.State.PAUSED) return
        val prefs = context.getSharedPreferences(Prefs.FILE_NAME, Context.MODE_PRIVATE)
        val modelFileName = prefs.getString(Prefs.VV_MODEL_FILE, null)
        val styleId = prefs.getInt(Prefs.VV_STYLE_ID, -1)
        if (modelFileName.isNullOrEmpty() || styleId < 0 || chunks.isEmpty()) {
            synchronized(stateLock) { state = ReadAloud.State.IDLE }
            listener.onStateChanged()
            listener.onError("VOICEVOXの声が選ばれていません")
            return
        }
        queueFrom(currentIndex, modelFileName, styleId, rate)
    }

    override fun stop() {
        synchronized(stateLock) {
            if (state == ReadAloud.State.IDLE && !starting) return
            generation++
            starting = false
            state = ReadAloud.State.IDLE
            chunks = emptyList()
            playbackResources.release()
        }
        stopCurrentTrack()
        synchronized(pcmCache) { pcmCache.clear() }
        listener.onStateChanged()
    }

    override fun shutdown() {
        stop()
    }

    private fun stopCurrentTrack() {
        val track = currentTrack ?: return
        currentTrack = null
        try {
            track.pause()
            track.flush()
            track.stop()
        } catch (e: IllegalStateException) {
            // 既に止まっていれば何もしない。
        }
        track.release()
    }

    /** 合成結果（失敗時は audio が null で error に理由）。 */
    private class SynthResult(
        val index: Int,
        val audio: VoicevoxEngine.PcmAudio?,
        val error: String?
    )

    /**
     * [index] 以降を合成・再生する。合成スレッドが先読みし、
     * 再生スレッドが順に鳴らしてチャンク開始を通知する。
     */
    private fun queueFrom(index: Int, modelFileName: String, styleId: Int, rate: Float) {
        // この世代が読むチャンク列を固定する。フィールドの chunks を直接
        // 読むと、ジャンプ・停止で差し替え／空化された直後に旧スレッドが
        // 範囲外アクセスで落ちる（未捕捉例外でアプリごと終了する）。
        val myChunks: List<ReadAloud.Chunk>
        val gen: Int
        synchronized(stateLock) {
            generation++
            gen = generation
            starting = true
            myChunks = chunks
        }
        stopCurrentTrack() // ジャンプ時は前の文の再生をすぐ止める
        // 一時停止中に声や速度を変えて再開したら、古い声のキャッシュは捨てる。
        val key = "$modelFileName/$styleId/$rate"
        if (cacheKey != key) {
            synchronized(pcmCache) { pcmCache.clear() }
            cacheKey = key
        }
        val queue = ArrayBlockingQueue<SynthResult>(2)

        Thread {
            // 合成スレッド
            try {
                VoicevoxEngine.ensureReady(context, modelFileName)
            } catch (e: Exception) {
                val notify = synchronized(stateLock) {
                    if (gen != generation) {
                        false
                    } else {
                        starting = false
                        state = ReadAloud.State.IDLE
                        playbackResources.release()
                        true
                    }
                }
                if (notify) {
                    listener.onStateChanged()
                    listener.onError(e.message ?: "VOICEVOXを使えませんでした")
                }
                return@Thread
            }
            // 初期化完了と停止が重なっても、止めた後に PLAYING へ
            // 戻らないよう、世代確認と状態遷移を一体で行う。
            val ready = synchronized(stateLock) {
                if (gen != generation) {
                    false
                } else {
                    starting = false
                    state = ReadAloud.State.PLAYING
                    // 停止と重なって、止めた後に取得したままにならないよう
                    // 取得も遷移と一体で行う。
                    playbackResources.acquire()
                    true
                }
            }
            if (!ready) return@Thread
            listener.onStateChanged()

            for (i in index until myChunks.size) {
                if (gen != generation) return@Thread
                val cached = synchronized(pcmCache) { pcmCache[i] }
                val result = if (cached != null) {
                    SynthResult(i, cached, null)
                } else {
                    try {
                        // 試聴などでモデルが入れ替わっていたら戻す。
                        // 用意と合成は一続きで行い、試聴の切替を割り込ませない。
                        val audio = VoicevoxEngine.synthesizeWithModel(
                            context, modelFileName, myChunks[i].text, styleId, rate
                        )
                        // 世代が変わっていたら（ジャンプ・停止後）キャッシュに
                        // 書かない。新しいチャンク列の同じ番号を汚染するため。
                        if (gen == generation) {
                            synchronized(pcmCache) {
                                pcmCache[i] = audio
                                // 古い分は捨てる（メモリを食わないように）。
                                pcmCache.keys.removeAll { it < i - 1 }
                            }
                        }
                        SynthResult(i, audio, null)
                    } catch (e: Exception) {
                        SynthResult(i, null, e.message ?: "音声合成に失敗しました")
                    }
                }
                // 再生が追いつくまで待つ（世代が変わったら捨てる）。
                while (gen == generation) {
                    if (queue.offer(result, 200, TimeUnit.MILLISECONDS)) break
                }
                if (gen != generation) return@Thread
            }
        }.apply { name = "TateYomiVoicevoxSynth"; isDaemon = true }.start()

        Thread {
            // 再生スレッド
            var successCount = 0
            var errorStreak = 0
            var first = true
            for (i in index until myChunks.size) {
                var result: SynthResult? = null
                while (gen == generation && result == null) {
                    result = queue.poll(200, TimeUnit.MILLISECONDS)
                }
                if (gen != generation || result == null) return@Thread
                if (result.audio == null) {
                    errorStreak++
                    // 合成失敗が続く場合は、残りの話を無音で飛ばして
                    // 次話へ進み続ける前に止める（モデル削除やエンジン
                    // 異常など、文単位では回復しない失敗のため）。
                    if ((successCount == 0 && errorStreak >= 3) || errorStreak >= 5) {
                        val notify = synchronized(stateLock) {
                            if (gen != generation) {
                                false
                            } else {
                                generation++
                                starting = false
                                state = ReadAloud.State.IDLE
                                chunks = emptyList()
                                playbackResources.release()
                                true
                            }
                        }
                        if (notify) {
                            listener.onStateChanged()
                            listener.onError(
                                result.error ?: "VOICEVOXで読み上げできませんでした"
                            )
                        }
                        return@Thread
                    }
                    continue
                }
                successCount++
                errorStreak = 0
                currentIndex = i
                val chunk = myChunks[i]
                // 段落の切れ目に少し間を置く（最初のチャンクの前には置かない）。
                if (chunk.paraStart && !first) {
                    if (!sleepInterruptibly(300, gen)) return@Thread
                }
                first = false
                if (gen != generation) return@Thread
                listener.onChunkStart(chunk.offset, chunk.text.length)
                playPcm(result.audio, gen)
                if (gen != generation) return@Thread
            }
            // 終了直前に停止・一時停止が入っていたら、次話へ進めない。
            val finished = synchronized(stateLock) {
                if (gen != generation) {
                    false
                } else {
                    state = ReadAloud.State.IDLE
                    chunks = emptyList()
                    playbackResources.release()
                    true
                }
            }
            if (!finished) return@Thread
            synchronized(pcmCache) { pcmCache.clear() }
            listener.onStateChanged()
            listener.onFinishedAll()
        }.apply { name = "TateYomiVoicevoxPlay"; isDaemon = true }.start()
    }

    /** PCM を鳴らし、鳴り終わるか世代が変わるまで待つ。 */
    private fun playPcm(audio: VoicevoxEngine.PcmAudio, gen: Int) {
        // 極端に短い文では PCM が最小バッファを下回り、build() が
        // 例外を投げることがある。捕まえないと再生スレッドが死んで
        // 「再生中」のまま止まってしまうため、下限を確保して全体を守る。
        val minBuffer = AudioTrack.getMinBufferSize(
            audio.sampleRate, AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val track = try {
            AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(audio.sampleRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(audio.pcm.size, minBuffer))
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        } catch (e: Exception) {
            // この文だけ飛ばして次へ進む（再生スレッドを止めない）。
            return
        }
        currentTrack = track
        try {
            track.write(audio.pcm, 0, audio.pcm.size)
            if (gen != generation) return
            track.play()
            val expectedMs = audio.frameCount * 1000L / audio.sampleRate
            val deadline = System.currentTimeMillis() + expectedMs + 3000
            while (gen == generation &&
                track.playbackHeadPosition < audio.frameCount &&
                System.currentTimeMillis() < deadline
            ) {
                Thread.sleep(40)
            }
        } catch (e: Exception) {
            // 一時停止・停止でトラックが止められた場合など。
        } finally {
            if (currentTrack === track) currentTrack = null
            try {
                track.stop()
            } catch (e: IllegalStateException) {
                // 既に止まっていれば何もしない。
            }
            track.release()
        }
    }

    /** 世代が変わったら false を返して中断する sleep。 */
    private fun sleepInterruptibly(ms: Long, gen: Int): Boolean {
        var remaining = ms
        while (remaining > 0) {
            if (gen != generation) return false
            val step = minOf(remaining, 50L)
            Thread.sleep(step)
            remaining -= step
        }
        return gen == generation
    }
}
