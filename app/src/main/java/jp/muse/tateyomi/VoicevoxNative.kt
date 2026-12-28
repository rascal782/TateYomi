package jp.muse.tateyomi

/**
 * VOICEVOX CORE（C API）への JNI 入口。実装は app/src/main/cpp/voicevox_jni.c。
 *
 * 戻り値の Int は VOICEVOX の結果コード（0 = 成功）。
 * 呼び出しの直列化は [VoicevoxEngine] が行う。
 *
 * テキストと AudioQuery JSON は UTF-8 の [ByteArray] でやり取りする。
 * JNI の文字列変換（GetStringUTFChars / NewStringUTF）は標準 UTF-8 ではなく
 * 修正 UTF-8 のため、絵文字や𠮷のようなサロゲートペア文字を含む文が
 * VOICEVOX CORE の UTF-8 検証で弾かれてしまうため。
 */
object VoicevoxNative {
    /**
     * ネイティブライブラリを読み込めたか。同梱ライブラリは arm64 用のみ
     * なので、32bit 端末や x86 エミュレータでは読み込みに失敗する。
     * 失敗を捕まえないと試聴・読み上げ開始時にアプリが落ちるため、
     * ここで捕捉して [VoicevoxEngine] がエラーメッセージに変える。
     */
    val isAvailable: Boolean = try {
        System.loadLibrary("tateyomi_voicevox")
        true
    } catch (e: UnsatisfiedLinkError) {
        false
    }

    /** ONNX Runtime と OpenJTalk 辞書を読み込み、Synthesizer を作る。 */
    external fun nativeInit(onnxruntimePath: String, dictDir: String): Int

    /** 音声モデル（.vvm）を読み込む（別のモデルが読み込み済みなら入れ替える）。 */
    external fun nativeLoadModel(path: String): Int

    /** 読み込み中のモデルを外す。 */
    external fun nativeUnloadModel(): Int

    /** テキスト（UTF-8）から AudioQuery JSON（UTF-8）を作る。失敗時は null。 */
    external fun nativeCreateAudioQuery(textUtf8: ByteArray, styleId: Int): ByteArray?

    /** AudioQuery JSON（UTF-8）から WAV バイト列を合成する。失敗時は null。 */
    external fun nativeSynthesis(audioQueryJsonUtf8: ByteArray, styleId: Int): ByteArray?

    /** 直近の失敗理由。 */
    external fun nativeLastError(): String

    /** VOICEVOX CORE のバージョン。 */
    external fun nativeVersion(): String
}
