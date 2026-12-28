package jp.muse.tateyomi

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.lang.ref.WeakReference

/**
 * VOICEVOX の声のダウンロード・選択画面。
 *
 * 音声モデル（.vvm）は同梱せず、ここで任意にダウンロードする。
 * 一覧はファイル単位の行で、含まれるキャラクター／スタイルを列挙する。
 * 試聴はダウンロード済みファイルのスタイルだけ可能（辞書も必要）。
 * 「この声を使う」で選ぶと、読み上げエンジンも VOICEVOX に切り替わる。
 */
class VoicevoxActivity : Activity() {

    private lateinit var listLayout: LinearLayout
    @Volatile private var previewTrack: AudioTrack? = null
    @Volatile private var previewGeneration = 0

    private val prefs by lazy {
        getSharedPreferences(Prefs.FILE_NAME, Context.MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        currentInstance = WeakReference(this)
        val scroll = ScrollView(this)
        scroll.setBackgroundColor(Color.parseColor("#FFFBFE"))
        listLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        scroll.addView(listLayout)
        setContentView(scroll)
        // ダウンロード中にプロセスが殺されて残った一時ファイルを掃除する。
        // 別スレッドにすると、画面を開いてすぐダウンロードを始めたときに
        // 掃除が新しい一時ファイル（.part）を消して失敗させることがあるため、
        // ボタンが押せるようになる前にここで済ませる（削除は数ファイルだけ）。
        if (!downloading) {
            VoicevoxFiles.cleanupStaleParts(this)
        }
        rebuild()
    }

    override fun onResume() {
        super.onResume()
        currentInstance = WeakReference(this)
    }

    override fun onDestroy() {
        previewGeneration++
        stopPreviewTrack()
        if (currentInstance?.get() === this) currentInstance = null
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun textView(text: String, sizeSp: Float, color: String, bold: Boolean = false) =
        TextView(this).apply {
            this.text = text
            textSize = sizeSp
            setTextColor(Color.parseColor(color))
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun tonalButton(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        textSize = 13f
        isAllCaps = false
        setBackgroundResource(R.drawable.btn_tonal)
        setTextColor(Color.parseColor("#21005D"))
        minWidth = 0
        minimumWidth = 0
        setPadding(dp(12), dp(6), dp(12), dp(6))
        setOnClickListener { onClick() }
    }

    private fun divider() = View(this).apply {
        setBackgroundColor(Color.parseColor("#E7E0EC"))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(1)
        ).apply { topMargin = dp(14); bottomMargin = dp(14) }
    }

    /** 画面全体を作り直す（ダウンロード完了・選択変更のたびに呼ぶ）。 */
    private fun rebuild() {
        listLayout.removeAllViews()
        listLayout.addView(textView("VOICEVOXの声", 24f, "#1C1B1F"))
        listLayout.addView(textView(
            "声はアプリに同梱せず、ここでダウンロードして使います。" +
                "使うには OpenJTalk 辞書（約${VoicevoxCatalog.DICT_DOWNLOAD_MB}MB、展開後約100MB）と" +
                "音声モデル（1ファイル約55〜72MB）の両方が必要です。" +
                "ダウンロードはWi-Fi推奨です。",
            13f, "#49454F"
        ).apply { setPadding(0, dp(8), 0, 0) })

        val selectedLabel = prefs.getString(Prefs.VV_STYLE_LABEL, null)
        val selectedFile = prefs.getString(Prefs.VV_MODEL_FILE, null)
        val engineIsVoicevox =
            prefs.getString(Prefs.TTS_ENGINE, "") == Prefs.TTS_ENGINE_VOICEVOX
        listLayout.addView(textView(
            when {
                selectedLabel.isNullOrEmpty() -> "今の声: 未選択"
                // 選択中モデルや辞書を削除した場合は、その旨を表示する
                // （選択自体は残すので、再ダウンロードすればそのまま使える）。
                selectedFile.isNullOrEmpty() ||
                    !VoicevoxFiles.isModelDownloaded(this, selectedFile) ->
                    "今の声: $selectedLabel（モデル未ダウンロード）"
                !VoicevoxFiles.isDictReady(this) ->
                    "今の声: $selectedLabel（辞書未ダウンロード）"
                engineIsVoicevox -> "今の声: $selectedLabel（VOICEVOX: ${speakerOf(selectedLabel)}）"
                else -> "今の声: $selectedLabel（エンジン選択がVOICEVOXになっていません）"
            },
            14f, "#6750A4", bold = true
        ).apply { setPadding(0, dp(12), 0, 0) })
        if (downloading) {
            // ダウンロード中に画面を離れて戻った場合。進捗バーは元の
            // 画面のものなのでここには出ないが、実行中であることと、
            // 終わったらこの画面へ反映されることを知らせる。
            listLayout.addView(textView(
                "ダウンロード中です。画面を消しても通知で進捗が見られ、終わったらこの画面に反映されます。",
                13f, "#6750A4", bold = true
            ).apply { setPadding(0, dp(8), 0, 0) })
        }

        listLayout.addView(divider())
        addDictRow()
        listLayout.addView(divider())

        for (model in VoicevoxCatalog.files) {
            addModelRow(model)
            listLayout.addView(divider())
        }

        listLayout.addView(textView(
            "生成した音声を使う際は「VOICEVOX:キャラクター名」のクレジット表記が必要です。" +
                "キャラクターごとに利用規約が異なります。ダウンロード前に規約をご確認ください。",
            12f, "#49454F"
        ))
        listLayout.addView(tonalButton("VOICEVOX 音声モデル利用規約を開く") {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(VoicevoxCatalog.TERMS_URL)))
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        })
        listLayout.addView(textView(
            "VOICEVOX CORE / VOICEVOX ONNX Runtime を組み込んでいます。",
            12f, "#49454F"
        ).apply { setPadding(0, dp(10), 0, 0) })
    }

    private fun speakerOf(label: String): String =
        label.substringBefore("（")

    /** 辞書の行。 */
    private fun addDictRow() {
        val ready = VoicevoxFiles.isDictReady(this)
        listLayout.addView(textView("OpenJTalk 辞書", 16f, "#1C1B1F", bold = true))
        listLayout.addView(textView(
            if (ready) "ダウンロード済み" else "未ダウンロード（約${VoicevoxCatalog.DICT_DOWNLOAD_MB}MB）",
            13f, "#49454F"
        ))
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        listLayout.addView(progress)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        if (ready) {
            row.addView(tonalButton("削除") {
                confirm("辞書を削除しますか？", "VOICEVOXの声が使えなくなります。") {
                    // 約100MBの削除でUIを塞がないよう裏で行う。
                    Thread {
                        VoicevoxFiles.deleteDict(this)
                        // 初期化済みエンジンはメモリ上の辞書を使い続ける。
                        val restartNote = VoicevoxEngine.isInitialized()
                        val shown = postToCurrentInstance { target ->
                            if (restartNote) {
                                Toast.makeText(
                                    target,
                                    "辞書を削除しました（反映にはアプリの再起動が必要です）",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                            target.rebuild()
                        }
                        if (!shown && restartNote) {
                            runOnUiThread {
                                Toast.makeText(
                                    this,
                                    "辞書を削除しました（反映にはアプリの再起動が必要です）",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }.apply { isDaemon = true }.start()
                }
            })
        } else {
            row.addView(tonalButton("ダウンロード") {
                withTermsAgreement {
                    runDownload(progress, "辞書") { onProgress ->
                        VoicevoxFiles.downloadDict(this, onProgress)
                    }
                }
            })
        }
        listLayout.addView(row)
    }

    /** 音声モデル1ファイル分の行。 */
    private fun addModelRow(model: VoicevoxCatalog.ModelFile) {
        val downloaded = VoicevoxFiles.isModelDownloaded(this, model.fileName)
        val selectedFile = prefs.getString(Prefs.VV_MODEL_FILE, null)
        listLayout.addView(textView(
            model.speakers.joinToString("・"), 16f, "#1C1B1F", bold = true
        ))
        listLayout.addView(textView(
            model.styles.joinToString("\n") { "・${it.label}" },
            13f, "#49454F"
        ).apply { setPadding(0, dp(4), 0, 0) })
        listLayout.addView(textView(
            "${model.fileName} / ${model.sizeMb}MB" +
                if (downloaded) " / ダウンロード済み" else "",
            12f, "#49454F"
        ).apply { setPadding(0, dp(4), 0, 0) })

        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        listLayout.addView(progress)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        fun addButton(label: String, onClick: () -> Unit) {
            row.addView(tonalButton(label, onClick).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(8) }
            })
        }
        if (!downloaded) {
            addButton("ダウンロード") {
                withTermsAgreement {
                    runDownload(progress, model.fileName) { onProgress ->
                        VoicevoxFiles.download(
                            model.downloadUrl,
                            VoicevoxFiles.modelFile(this, model.fileName),
                            onProgress
                        )
                    }
                }
            }
        } else {
            addButton("試聴") { chooseStyle(model, "試聴する声") { preview(model, it) } }
            addButton("この声を使う") {
                chooseStyle(model, "使う声") { style ->
                    prefs.edit()
                        .putString(Prefs.VV_MODEL_FILE, model.fileName)
                        .putInt(Prefs.VV_STYLE_ID, style.styleId)
                        .putString(Prefs.VV_STYLE_LABEL, style.label)
                        .putString(Prefs.TTS_ENGINE, Prefs.TTS_ENGINE_VOICEVOX)
                        .apply()
                    Toast.makeText(
                        this, "声を「${style.label}」にしました", Toast.LENGTH_SHORT
                    ).show()
                    rebuild()
                }
            }
            addButton("削除") {
                val warning = if (selectedFile == model.fileName) {
                    "今選んでいる声が使えなくなります。"
                } else {
                    ""
                }
                confirm("${model.fileName} を削除しますか？", warning) {
                    // アンロードは合成と同じロックを取るため、合成中だと
                    // UIスレッドが固まる。裏で行う。
                    Thread {
                        VoicevoxEngine.unloadIfLoaded(model.fileName)
                        VoicevoxFiles.deleteModel(this, model.fileName)
                        postToCurrentInstance { it.rebuild() }
                    }.apply { isDaemon = true }.start()
                }
            }
        }
        listLayout.addView(row)
    }

    private fun chooseStyle(
        model: VoicevoxCatalog.ModelFile,
        title: String,
        onChosen: (VoicevoxCatalog.Style) -> Unit
    ) {
        if (model.styles.size == 1) {
            onChosen(model.styles[0])
            return
        }
        val labels = model.styles.map { it.label }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(labels) { _, which -> onChosen(model.styles[which]) }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun confirm(title: String, message: String, onYes: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("削除") { _, _ -> onYes() }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    /** 初回ダウンロード前に利用規約への同意を取る。 */
    private fun withTermsAgreement(action: () -> Unit) {
        if (prefs.getBoolean(Prefs.VV_TERMS_AGREED, false)) {
            action()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("VOICEVOX 音声モデル利用規約")
            .setMessage(
                "ダウンロードする音声モデルと生成した音声の利用には、" +
                    "VOICEVOX 音声モデル利用規約と各キャラクターの規約が適用されます。" +
                    "生成した音声を使う際は「VOICEVOX:キャラクター名」のクレジット表記が必要です。\n\n" +
                    "規約に同意してダウンロードしますか？"
            )
            .setPositiveButton("同意してダウンロード") { _, _ ->
                prefs.edit().putBoolean(Prefs.VV_TERMS_AGREED, true).apply()
                action()
            }
            .setNeutralButton("規約を開く") { _, _ ->
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(VoicevoxCatalog.TERMS_URL)))
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    /** ダウンロードをバックグラウンドで実行し、進捗と結果を表示する。 */
    private fun runDownload(
        progress: ProgressBar,
        label: String,
        task: ((Int) -> Unit) -> Unit
    ) {
        if (downloading) {
            Toast.makeText(this, "別のダウンロードが終わるまで待ってね", Toast.LENGTH_SHORT).show()
            return
        }
        downloading = true
        progress.visibility = View.VISIBLE
        progress.isIndeterminate = true
        // 進捗と完了を通知で見られるよう、許可が無ければここで求める。
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1
            )
        }
        // 画面を消したり他のアプリに移ったりしても止まらないよう、
        // ダウンロード中はフォアグラウンドサービスで保つ。
        VoicevoxDownloadService.start(this, label)
        Toast.makeText(this, "$label のダウンロードを開始しました", Toast.LENGTH_SHORT).show()
        Thread {
            var error: String? = null
            try {
                task { percent ->
                    VoicevoxDownloadService.progress(this, label, percent)
                    runOnUiThread {
                        if (percent >= 0) {
                            progress.isIndeterminate = false
                            progress.progress = percent
                        }
                    }
                }
            } catch (e: Exception) {
                error = e.message ?: "ダウンロードに失敗しました"
            }
            downloading = false
            val message = if (error == null) {
                "$label のダウンロードが終わりました"
            } else {
                error
            }
            // 画面を離れている場合でも分かるよう完了通知を残す。
            VoicevoxDownloadService.finish(this, message)
            // ダウンロード中に画面を離れて戻ると Activity が作り直されて
            // いるため、完了は今表示中の画面へ反映する。開始した画面へ
            // だけ知らせると、戻った画面が「未ダウンロード」のまま残る。
            val shown = postToCurrentInstance { target ->
                Toast.makeText(target, message, Toast.LENGTH_LONG).show()
                target.rebuild()
            }
            if (!shown) {
                // 画面を離れている場合は完了だけ知らせる
                // （戻ったときに作り直しで反映される）。
                runOnUiThread {
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                }
            }
        }.apply { name = "TateYomiVoicevoxDownload"; isDaemon = true }.start()
    }

    /** ダウンロード済みスタイルの試聴。 */
    private fun preview(model: VoicevoxCatalog.ModelFile, style: VoicevoxCatalog.Style) {
        if (!VoicevoxFiles.isDictReady(this)) {
            Toast.makeText(this, "先にOpenJTalk辞書をダウンロードしてね", Toast.LENGTH_LONG).show()
            return
        }
        val gen = ++previewGeneration
        stopPreviewTrack()
        Toast.makeText(this, "試聴を準備しています…", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                // 本再生と並行してもモデル切替が割り込まないよう一続きで行う。
                val audio = VoicevoxEngine.synthesizeWithModel(
                    this, model.fileName,
                    "こんにちは、${style.speaker}です。これは試聴です。", style.styleId, 1.0f
                )
                if (gen != previewGeneration) return@Thread
                playPreview(audio, gen)
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(
                        this, e.message ?: "試聴に失敗しました", Toast.LENGTH_LONG
                    ).show()
                }
            }
        }.apply { name = "TateYomiVoicevoxPreview"; isDaemon = true }.start()
    }

    private fun playPreview(audio: VoicevoxEngine.PcmAudio, gen: Int) {
        val track = AudioTrack.Builder()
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
            .setBufferSizeInBytes(
                maxOf(
                    audio.pcm.size,
                    AudioTrack.getMinBufferSize(
                        audio.sampleRate, AudioFormat.CHANNEL_OUT_MONO,
                        AudioFormat.ENCODING_PCM_16BIT
                    )
                )
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        previewTrack = track
        // 本再生中なら一時停止してもらい、声が重ならないようにする。
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .build()
        audioManager.requestAudioFocus(focusRequest)
        try {
            track.write(audio.pcm, 0, audio.pcm.size)
            if (gen != previewGeneration) return
            track.play()
            val deadline = System.currentTimeMillis() +
                audio.frameCount * 1000L / audio.sampleRate + 3000
            while (gen == previewGeneration &&
                track.playbackHeadPosition < audio.frameCount &&
                System.currentTimeMillis() < deadline
            ) {
                Thread.sleep(40)
            }
        } catch (e: IllegalStateException) {
            // 停止された場合など。
        } finally {
            audioManager.abandonAudioFocusRequest(focusRequest)
            if (previewTrack === track) previewTrack = null
            try {
                track.stop()
            } catch (e: IllegalStateException) {
                // 既に止まっていれば何もしない。
            }
            track.release()
        }
    }

    private fun stopPreviewTrack() {
        val track = previewTrack ?: return
        previewTrack = null
        try {
            track.pause()
            track.flush()
            track.stop()
        } catch (e: IllegalStateException) {
            // 既に止まっていれば何もしない。
        }
        track.release()
    }

    companion object {
        // ダウンロード中かどうか。画面を離れて戻ると Activity が作り直され
        // るため、インスタンス変数だと同じファイルの二重ダウンロード
        // （同じ .part への同時書き込み）が起きてしまう。プロセス内で共有する。
        @Volatile private var downloading = false

        // 今表示中のこの画面。ダウンロード・削除の完了を、開始した
        // （既に破棄されたかもしれない）画面ではなく現在の画面へ
        // 反映するために持つ。
        @Volatile private var currentInstance: WeakReference<VoicevoxActivity>? = null

        /** 現在の画面があればその UI スレッドで [block] を実行し、true を返す。 */
        private fun postToCurrentInstance(
            block: (VoicevoxActivity) -> Unit
        ): Boolean {
            val target = currentInstance?.get() ?: return false
            target.runOnUiThread { block(target) }
            return true
        }
    }
}
