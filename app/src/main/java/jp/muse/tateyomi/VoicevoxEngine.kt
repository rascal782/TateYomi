package jp.muse.tateyomi

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * VOICEVOX CORE の初期化・モデル読み込み・合成をまとめた窓口。
 *
 * ネイティブ側の状態はプロセス内に1つなので、ここで直列化する。
 * 合成は時間がかかるため、必ずバックグラウンドスレッドから呼ぶこと。
 */
object VoicevoxEngine {
    private val lock = Any()
    @Volatile private var initialized = false
    @Volatile private var loadedModelFileName: String? = null

    /** 合成結果。WAV をほどいた PCM（16bit）とサンプルレート。 */
    class PcmAudio(val pcm: ByteArray, val sampleRate: Int) {
        val frameCount: Int get() = pcm.size / 2
    }

    class VoicevoxException(message: String) : Exception(message)

    /** 初期化済みか（辞書を入れ替えても再起動まで反映されないため表示用）。 */
    fun isInitialized(): Boolean = initialized

    /**
     * モデル [modelFileName] を用意して [text] を合成するまでを一続きで行う。
     * 試聴と本再生が並行しても、間に相手のモデル切替が割り込んで
     * 合成に失敗したり別の声になったりしないようにするため。
     */
    fun synthesizeWithModel(
        context: Context, modelFileName: String, text: String, styleId: Int, rate: Float
    ): PcmAudio = synchronized(lock) {
        ensureReady(context, modelFileName)
        synthesize(text, styleId, rate)
    }

    /**
     * 辞書とモデル [modelFileName] が使える状態にする。
     * 未ダウンロード・読み込み失敗の場合は [VoicevoxException]。
     */
    fun ensureReady(context: Context, modelFileName: String) {
        synchronized(lock) {
            ensureInitializedLocked(context)
            if (loadedModelFileName == modelFileName) return
            val model = VoicevoxFiles.modelFile(context, modelFileName)
            if (!VoicevoxFiles.isModelDownloaded(context, modelFileName)) {
                throw VoicevoxException("音声モデルがダウンロードされていません")
            }
            val result = VoicevoxNative.nativeLoadModel(model.absolutePath)
            if (result != 0) {
                // ネイティブ側は入れ替え前に旧モデルを外しているため、
                // 失敗時は「モデルなし」になっている。ここでも忘れないと、
                // 元の声を選び直しても読み込み済みと誤判定して戻れなくなる。
                loadedModelFileName = null
                throw VoicevoxException("音声モデルを読み込めませんでした: ${VoicevoxNative.nativeLastError()}")
            }
            loadedModelFileName = modelFileName
        }
    }

    /** モデルを削除する前に読み込みを外す。 */
    fun unloadIfLoaded(modelFileName: String) {
        synchronized(lock) {
            if (initialized && loadedModelFileName == modelFileName) {
                VoicevoxNative.nativeUnloadModel()
                loadedModelFileName = null
            }
        }
    }

    /**
     * [text] を [styleId] の声・速度 [rate]（1.0=標準）で合成する。
     * 事前に [ensureReady] が済んでいること。
     */
    fun synthesize(text: String, styleId: Int, rate: Float): PcmAudio {
        synchronized(lock) {
            if (!initialized || loadedModelFileName == null) {
                throw VoicevoxException("VOICEVOXが初期化されていません")
            }
            // 絵文字・サロゲートペア文字が壊れないよう、標準UTF-8の
            // バイト列で渡す（JNIの文字列変換は修正UTF-8のため）。
            val queryJsonBytes = VoicevoxNative.nativeCreateAudioQuery(
                text.toByteArray(Charsets.UTF_8), styleId
            ) ?: throw VoicevoxException(
                "読み上げの準備に失敗しました: ${VoicevoxNative.nativeLastError()}"
            )
            // 速度は AudioQuery の speedScale で調整する。
            val query = JSONObject(String(queryJsonBytes, Charsets.UTF_8))
            query.put("speedScale", rate.coerceIn(0.5f, 2.0f).toDouble())
            val wav = VoicevoxNative.nativeSynthesis(
                query.toString().toByteArray(Charsets.UTF_8), styleId
            )
                ?: throw VoicevoxException(
                    "音声合成に失敗しました: ${VoicevoxNative.nativeLastError()}"
                )
            return parseWav(wav)
        }
    }

    private fun ensureInitializedLocked(context: Context) {
        if (initialized) return
        if (!VoicevoxNative.isAvailable) {
            // 同梱ライブラリは arm64 用のみ。32bit端末等ではここで止める
            // （捕まえないと UnsatisfiedLinkError でアプリが落ちる）。
            throw VoicevoxException("この端末ではVOICEVOXを使えません（arm64対応端末が必要です）")
        }
        if (!VoicevoxFiles.isDictReady(context)) {
            throw VoicevoxException("OpenJTalk辞書がダウンロードされていません")
        }
        val onnxruntime = File(
            context.applicationInfo.nativeLibraryDir, "libvoicevox_onnxruntime.so"
        )
        if (!onnxruntime.isFile) {
            throw VoicevoxException("VOICEVOXのライブラリが見つかりませんでした")
        }
        val result = VoicevoxNative.nativeInit(
            onnxruntime.absolutePath,
            VoicevoxFiles.dictDir(context).absolutePath
        )
        if (result != 0) {
            throw VoicevoxException("VOICEVOXを初期化できませんでした: ${VoicevoxNative.nativeLastError()}")
        }
        initialized = true
    }

    /** WAV（RIFF）から PCM データとサンプルレートを取り出す。 */
    private fun parseWav(wav: ByteArray): PcmAudio {
        fun intLe(offset: Int): Int =
            (wav[offset].toInt() and 0xFF) or
                ((wav[offset + 1].toInt() and 0xFF) shl 8) or
                ((wav[offset + 2].toInt() and 0xFF) shl 16) or
                ((wav[offset + 3].toInt() and 0xFF) shl 24)

        if (wav.size < 44 || String(wav, 0, 4, Charsets.US_ASCII) != "RIFF") {
            throw VoicevoxException("合成結果の形式が不正でした")
        }
        var sampleRate = 24000
        var offset = 12
        while (offset + 8 <= wav.size) {
            val chunkId = String(wav, offset, 4, Charsets.US_ASCII)
            val chunkSize = intLe(offset + 4)
            when (chunkId) {
                "fmt " -> sampleRate = intLe(offset + 12)
                "data" -> {
                    val start = offset + 8
                    val length = minOf(chunkSize, wav.size - start)
                    return PcmAudio(wav.copyOfRange(start, start + length), sampleRate)
                }
            }
            offset += 8 + chunkSize + (chunkSize % 2)
        }
        throw VoicevoxException("合成結果の形式が不正でした")
    }
}
