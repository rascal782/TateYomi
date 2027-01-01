package jp.muse.tateyomi

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 設定画面。各スイッチ・余白ステッパーは SharedPreferences（ファイル名と
 * キーは [Prefs] で定義）の値と結び付いており、変更は即座に保存される。
 * MainActivity が縦書きを適用するたびに読み直す。
 *
 * タイトル／前書き／あとがきの取り込み設定は、サイトごとにページ構造が
 * 違うため、なろう用とハーメルン用で別々に持つ。
 */
class SettingsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        val prefs = getSharedPreferences(Prefs.FILE_NAME, Context.MODE_PRIVATE)

        // 読み方
        bind(findViewById(R.id.switchPageMode), Prefs.PAGE_MODE, prefs)
        // 音量ボタンでのページ送りと、ページめくりアニメーションはデフォルトON。
        bind(findViewById(R.id.switchVolumeKeys), Prefs.VOLUME_KEYS, prefs, default = true)
        bind(findViewById(R.id.switchFlipAnim), Prefs.FLIP_ANIM, prefs, default = true)
        // スライド方向は日本の本に合わせて「→で次へ」がデフォルト。
        bind(findViewById(R.id.switchSwipeRightNext), Prefs.SWIPE_RIGHT_NEXT, prefs, default = true)

        // 文字の間隔（字間・行幅）
        bindStepper(R.id.letterSpacingMinus, R.id.letterSpacingPlus, R.id.letterSpacingValue,
            Prefs.LETTER_SPACING, 3, -5, 20, 1, prefs) { "$it%" }
        bindStepper(R.id.lineHeightMinus, R.id.lineHeightPlus, R.id.lineHeightValue,
            Prefs.LINE_HEIGHT, 190, 120, 260, 5, prefs) { String.format(Locale.US, "%.2f", it / 100.0) }

        // 背景色・フォント
        bindBgColor(prefs)
        bindFont(prefs)

        // ページめくり調整（感度・確定しきい値・傾き・影・速さ）
        bindFlipAdjustments(prefs)

        // メニューの置き場所
        bind(findViewById(R.id.switchMenuSidebar), Prefs.MENU_SIDEBAR, prefs)
        bindMenuSide(prefs)
        bindMenuTiles(prefs)

        // 読み上げ: エンジン選択・VOICEVOXの声・速度・自動で次話へ・位置追従
        bindTtsEngine(prefs)
        bindVoicevox(prefs)
        bindTtsRate(prefs)
        bind(findViewById(R.id.switchTtsAutoNext), Prefs.TTS_AUTO_NEXT, prefs, default = true)
        bind(findViewById(R.id.switchTtsFollow), Prefs.TTS_FOLLOW, prefs, default = true)

        // 余白（本文エリア）: 上・下・左・右の4行
        bindMargin(R.id.marginTopMinus, R.id.marginTopPlus, R.id.marginTopValue, Prefs.MARGIN_TOP, 16, prefs)
        bindMargin(R.id.marginBottomMinus, R.id.marginBottomPlus, R.id.marginBottomValue, Prefs.MARGIN_BOTTOM, 16, prefs)
        bindMargin(R.id.marginLeftMinus, R.id.marginLeftPlus, R.id.marginLeftValue, Prefs.MARGIN_LEFT, 12, prefs)
        bindMargin(R.id.marginRightMinus, R.id.marginRightPlus, R.id.marginRightValue, Prefs.MARGIN_RIGHT, 12, prefs)

        // サイト別設定は見出しタップで折り畳み（最初は畳んだ状態）
        bindCollapsible(R.id.narouSectionHeader, R.id.narouSectionBody, "小説家になろう用")
        bindCollapsible(R.id.hamelnSectionHeader, R.id.hamelnSectionBody, "ハーメルン用")

        // サイト別: 各話タイトル／前書き／あとがきを縦書きに含めるか
        bind(findViewById(R.id.switchNarouTitle), Prefs.NAROU_INC_TITLE, prefs)
        bind(findViewById(R.id.switchNarouMaegaki), Prefs.NAROU_INC_MAEGAKI, prefs)
        bind(findViewById(R.id.switchNarouAtogaki), Prefs.NAROU_INC_ATOGAKI, prefs)
        bind(findViewById(R.id.switchHamelnTitle), Prefs.HAMELN_INC_TITLE, prefs)
        bind(findViewById(R.id.switchHamelnMaegaki), Prefs.HAMELN_INC_MAEGAKI, prefs)
        bind(findViewById(R.id.switchHamelnAtogaki), Prefs.HAMELN_INC_ATOGAKI, prefs)

        // バックアップ（エクスポート／インポート）
        bindBackup()
    }

    // ---- バックアップ ----
    // Storage Access Framework でファイルを選ぶので、ストレージ権限は不要。
    // エクスポートは保存先、インポートは読み込むファイルをユーザーが選ぶ。

    private fun bindBackup() {
        findViewById<Button>(R.id.backupExportButton).setOnClickListener {
            val date = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
                putExtra(Intent.EXTRA_TITLE, "tateyomi-backup-$date.json")
            }
            try {
                @Suppress("DEPRECATION")
                startActivityForResult(intent, REQUEST_BACKUP_EXPORT)
            } catch (e: Exception) {
                toast("保存先を選ぶ画面を開けませんでした")
            }
        }
        findViewById<Button>(R.id.backupImportButton).setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                // 保存先アプリによってJSONの種類判定がまちまちなので広く受け付け、
                // 中身の検証（Backup.decode）で正しいファイルかを見分ける。
                type = "*/*"
            }
            try {
                @Suppress("DEPRECATION")
                startActivityForResult(intent, REQUEST_BACKUP_IMPORT)
            } catch (e: Exception) {
                toast("ファイルを選ぶ画面を開けませんでした")
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            REQUEST_BACKUP_EXPORT -> exportBackup(uri)
            REQUEST_BACKUP_IMPORT -> importBackup(uri)
        }
    }

    /** 選ばれた保存先へ、現在の設定全件をJSONで書き出す。 */
    private fun exportBackup(uri: Uri) {
        Thread {
            val result = try {
                val prefs = getSharedPreferences(Prefs.FILE_NAME, Context.MODE_PRIVATE)
                val json = Backup.encode(prefs)
                val stream = contentResolver.openOutputStream(uri, "wt")
                    ?: throw Exception("保存先を開けませんでした")
                stream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                null
            } catch (e: Exception) {
                e.message ?: "書き出しに失敗しました"
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                toast(
                    if (result == null) "バックアップを保存しました"
                    else "保存できませんでした: $result"
                )
            }
        }.start()
    }

    /**
     * 選ばれたファイルを読み、完全に検証できてから確認ダイアログを出す。
     * 検証に失敗したらエラー表示のみで、既存の設定には触らない。
     */
    private fun importBackup(uri: Uri) {
        Thread {
            val decoded = try {
                val bytes = readWithLimit(uri)
                Backup.decode(String(bytes, Charsets.UTF_8))
            } catch (e: Backup.InvalidBackupException) {
                runOnUiThread { showBackupError(e.message ?: "読み取れませんでした") }
                return@Thread
            } catch (e: Exception) {
                runOnUiThread {
                    showBackupError(e.message ?: "ファイルを読み取れませんでした")
                }
                return@Thread
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                confirmImport(decoded)
            }
        }.start()
    }

    /** サイズ上限まで読み込む。上限を超えたら例外（メモリを食い潰さないため）。 */
    private fun readWithLimit(uri: Uri): ByteArray {
        val stream = contentResolver.openInputStream(uri)
            ?: throw Exception("ファイルを開けませんでした")
        stream.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (out.size() + read > Backup.MAX_IMPORT_BYTES) {
                    throw Backup.InvalidBackupException(
                        "ファイルが大きすぎます（上限${Backup.MAX_IMPORT_BYTES / (1024 * 1024)}MB）"
                    )
                }
                out.write(buffer, 0, read)
            }
            return out.toByteArray()
        }
    }

    /** 内訳を見せて上書きの了承を取り、了承後にだけ設定を置き換える。 */
    private fun confirmImport(decoded: Backup.Decoded) {
        val message = StringBuilder()
        if (decoded.exportedAt != null) {
            message.append("書き出し日時: ").append(decoded.exportedAt).append("\n")
        }
        message.append("設定 ").append(decoded.entries.size).append("件")
            .append("（閲覧履歴 ").append(decoded.historyCount).append("件、")
            .append("読書位置 ").append(decoded.positionCount).append("件）\n\n")
            .append("今の設定・閲覧履歴・読書位置は、この内容で上書きされます。")
            .append("VOICEVOXの辞書・声は含まれないので、声を選んでいた場合は")
            .append("ダウンロードし直しが必要です。")
        AlertDialog.Builder(this)
            .setTitle("バックアップをインポート")
            .setMessage(message.toString())
            .setPositiveButton("上書きして復元") { _, _ -> applyImport(decoded) }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun applyImport(decoded: Backup.Decoded) {
        Thread {
            val prefs = getSharedPreferences(Prefs.FILE_NAME, Context.MODE_PRIVATE)
            val ok = try {
                // 全置換の後に「復元直後」フラグを別途立てる。MainActivity が
                // 戻ったときに復元したページ・表示状態で開き直し、それまでの
                // 間は古い画面状態による上書きを止める（フラグ自体は
                // バックアップファイルには含まれない）。
                Backup.apply(prefs, decoded) &&
                    prefs.edit().putBoolean(Prefs.BACKUP_RESTORE_PENDING, true).commit()
            } catch (e: Exception) {
                false
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (!ok) {
                    showBackupError("復元に失敗しました。もう一度お試しください")
                    return@runOnUiThread
                }
                AlertDialog.Builder(this)
                    .setTitle("インポートしました")
                    .setMessage(
                        "設定・閲覧履歴・読書位置を復元しました。" +
                            "設定画面は今の内容で表示し直します。\n" +
                            "本文画面へ戻ると、復元したページ・表示状態で" +
                            "開き直します。"
                    )
                    .setPositiveButton("OK") { _, _ -> recreate() }
                    .setCancelable(false)
                    .show()
            }
        }.start()
    }

    private fun showBackupError(message: String) {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this)
            .setTitle("インポートできませんでした")
            .setMessage("$message\n設定は変更していません。")
            .setPositiveButton("OK", null)
            .show()
    }

    private fun toast(message: String) {
        Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
    }

    private companion object {
        const val REQUEST_BACKUP_EXPORT = 1001
        const val REQUEST_BACKUP_IMPORT = 1002
    }

    /**
     * 読み上げエンジンの選択。端末に入っているエンジン（システム音声、
     * VOICEVOX系エンジンアプリ等）を一覧し、選んだパッケージ名を保存する。
     * 空文字はシステムのデフォルトエンジン。
     */
    private fun bindTtsEngine(prefs: SharedPreferences) {
        val button = findViewById<Button>(R.id.ttsEngineButton)
        // エンジン一覧の取得用に一時的なインスタンスを作る。
        val probe = TextToSpeech(this, null)
        val engines = try {
            probe.engines ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
        probe.shutdown()
        fun show() {
            val current = prefs.getString(Prefs.TTS_ENGINE, "") ?: ""
            button.text = when {
                current.isEmpty() -> "デフォルト"
                current == Prefs.TTS_ENGINE_VOICEVOX -> "VOICEVOX（アプリ内蔵）"
                else -> engines.firstOrNull { it.name == current }?.label ?: current
            }
        }
        show()
        button.setOnClickListener {
            val labels = mutableListOf("デフォルト", "VOICEVOX（アプリ内蔵）")
            val packages = mutableListOf("", Prefs.TTS_ENGINE_VOICEVOX)
            for (engine in engines) {
                labels.add(engine.label ?: engine.name)
                packages.add(engine.name)
            }
            val current = prefs.getString(Prefs.TTS_ENGINE, "") ?: ""
            AlertDialog.Builder(this)
                .setTitle("声（読み上げエンジン）")
                .setSingleChoiceItems(labels.toTypedArray(), packages.indexOf(current)) { dialog, which ->
                    prefs.edit().putString(Prefs.TTS_ENGINE, packages[which]).apply()
                    show()
                    dialog.dismiss()
                }
                .setNegativeButton("キャンセル", null)
                .show()
        }
    }

    override fun onResume() {
        super.onResume()
        // VOICEVOX画面から戻ったときに、今の声とエンジン表示を更新する。
        val prefs = getSharedPreferences(Prefs.FILE_NAME, Context.MODE_PRIVATE)
        bindVoicevox(prefs)
        val button = findViewById<Button>(R.id.ttsEngineButton)
        val current = prefs.getString(Prefs.TTS_ENGINE, "") ?: ""
        if (current == Prefs.TTS_ENGINE_VOICEVOX) button.text = "VOICEVOX（アプリ内蔵）"
    }

    /** VOICEVOX の声のダウンロード・選択画面への入口と、今の声の表示。 */
    private fun bindVoicevox(prefs: SharedPreferences) {
        val label = findViewById<TextView>(R.id.voicevoxCurrentVoice)
        val voice = prefs.getString(Prefs.VV_STYLE_LABEL, null)
        label.text = if (voice.isNullOrEmpty()) {
            "今の声: 未選択（辞書と声のダウンロードが必要です）"
        } else {
            "今の声: $voice"
        }
        findViewById<Button>(R.id.voicevoxButton).setOnClickListener {
            startActivity(Intent(this, VoicevoxActivity::class.java))
        }
    }

    /** 読み上げ速度ステッパー: 50〜200% を 10% 刻みで増減する。 */
    private fun bindTtsRate(prefs: SharedPreferences) {
        val valueView = findViewById<TextView>(R.id.ttsRateValue)
        fun current() = prefs.getInt(Prefs.TTS_RATE, 100).coerceIn(50, 200)
        fun show() {
            valueView.text = String.format("%.1f×", current() / 100f)
        }
        show()
        findViewById<Button>(R.id.ttsRateMinus).setOnClickListener {
            val v = (current() - 10).coerceIn(50, 200)
            prefs.edit().putInt(Prefs.TTS_RATE, v).apply()
            show()
        }
        findViewById<Button>(R.id.ttsRatePlus).setOnClickListener {
            val v = (current() + 10).coerceIn(50, 200)
            prefs.edit().putInt(Prefs.TTS_RATE, v).apply()
            show()
        }
    }

    /**
     * ページめくり調整のステッパー群。デフォルト値は従来の挙動と一致させ、
     * 「デフォルトに戻す」で5項目まとめて戻せる。表示の更新関数を集めて
     * リセット時にも画面へ反映する。
     */
    private fun bindFlipAdjustments(prefs: SharedPreferences) {
        val shows = mutableListOf<() -> Unit>()
        fun times(v: Int) = String.format("%.1f×", v / 100f)
        shows += bindStepper(R.id.flipSensitivityMinus, R.id.flipSensitivityPlus,
            R.id.flipSensitivityValue, Prefs.FLIP_SENSITIVITY, 100, 50, 200, 10, prefs, ::times)
        shows += bindStepper(R.id.flipCommitMinus, R.id.flipCommitPlus,
            R.id.flipCommitValue, Prefs.FLIP_COMMIT_THRESHOLD, 25, 10, 50, 5, prefs) { "$it%" }
        shows += bindStepper(R.id.flipTiltMinus, R.id.flipTiltPlus,
            R.id.flipTiltValue, Prefs.FLIP_TILT, 100, 0, 200, 10, prefs, ::times)
        shows += bindStepper(R.id.flipShadowMinus, R.id.flipShadowPlus,
            R.id.flipShadowValue, Prefs.FLIP_SHADOW, 100, 0, 200, 10, prefs, ::times)
        shows += bindStepper(R.id.flipDurationMinus, R.id.flipDurationPlus,
            R.id.flipDurationValue, Prefs.FLIP_DURATION_MS, 430, 150, 900, 50, prefs) { "${it}ms" }
        findViewById<Button>(R.id.flipResetButton).setOnClickListener {
            prefs.edit()
                .putInt(Prefs.FLIP_SENSITIVITY, 100)
                .putInt(Prefs.FLIP_COMMIT_THRESHOLD, 25)
                .putInt(Prefs.FLIP_TILT, 100)
                .putInt(Prefs.FLIP_SHADOW, 100)
                .putInt(Prefs.FLIP_DURATION_MS, 430)
                .apply()
            shows.forEach { it() }
        }
    }

    /**
     * 整数ステッパー1行分: [-] 値 [+] で増減し即保存する。
     * 範囲外の保存値も表示・増減の基準としてクランプする。
     * 戻り値は現在値の再表示関数（リセット用）。
     */
    private fun bindStepper(
        minusId: Int, plusId: Int, valueId: Int,
        key: String, default: Int, min: Int, max: Int, step: Int,
        prefs: SharedPreferences, format: (Int) -> String
    ): () -> Unit {
        val valueView = findViewById<TextView>(valueId)
        fun current() = prefs.getInt(key, default).coerceIn(min, max)
        fun show() { valueView.text = format(current()) }
        show()
        findViewById<Button>(minusId).setOnClickListener {
            prefs.edit().putInt(key, (current() - step).coerceIn(min, max)).apply()
            show()
        }
        findViewById<Button>(plusId).setOnClickListener {
            prefs.edit().putInt(key, (current() + step).coerceIn(min, max)).apply()
            show()
        }
        return ::show
    }

    /** 背景色の選択（白／生成り／薄緑／薄青／ダーク）。 */
    private fun bindBgColor(prefs: SharedPreferences) {
        val button = findViewById<Button>(R.id.bgColorButton)
        val labels = listOf("白", "生成り", "薄緑", "薄青", "ダーク")
        val keys = listOf("white", "cream", "green", "blue", "dark")
        fun show() {
            val i = keys.indexOf(prefs.getString(Prefs.BG_COLOR, "white"))
            button.text = labels[if (i >= 0) i else 0]
        }
        show()
        button.setOnClickListener {
            val current = keys.indexOf(prefs.getString(Prefs.BG_COLOR, "white"))
            AlertDialog.Builder(this)
                .setTitle("背景色")
                .setSingleChoiceItems(labels.toTypedArray(), current) { dialog, which ->
                    prefs.edit().putString(Prefs.BG_COLOR, keys[which]).apply()
                    show()
                    dialog.dismiss()
                }
                .setNegativeButton("キャンセル", null)
                .show()
        }
    }

    /** フォントの選択。端末にインストール済みのフォントも一覧に出す。 */
    private fun bindFont(prefs: SharedPreferences) {
        val button = findViewById<Button>(R.id.fontButton)
        fun show() {
            val current = prefs.getString(Prefs.FONT_FAMILY, "") ?: ""
            button.text = when {
                current.isEmpty() -> "デフォルト"
                current == "serif" -> "明朝（serif）"
                current == "sans-serif" -> "ゴシック（sans-serif）"
                current.startsWith("file:") -> java.io.File(current.removePrefix("file:")).name
                else -> current
            }
        }
        show()
        button.setOnClickListener {
            val labels = mutableListOf("デフォルト", "明朝（serif）", "ゴシック（sans-serif）")
            val values = mutableListOf("", "serif", "sans-serif")
            // 端末フォント（Android 10以降で列挙できる）
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                try {
                    val files = android.graphics.fonts.SystemFonts.getAvailableFonts()
                        .mapNotNull { it.file }
                        .distinctBy { it.absolutePath }
                        .sortedBy { it.name.lowercase() }
                    for (f in files) {
                        labels.add(f.name)
                        values.add("file:" + f.absolutePath)
                    }
                } catch (e: Exception) {
                    // 列挙できなければ汎用フォントだけ出す
                }
            }
            val current = prefs.getString(Prefs.FONT_FAMILY, "") ?: ""
            AlertDialog.Builder(this)
                .setTitle("フォント")
                .setSingleChoiceItems(labels.toTypedArray(), values.indexOf(current)) { dialog, which ->
                    prefs.edit().putString(Prefs.FONT_FAMILY, values[which]).apply()
                    show()
                    dialog.dismiss()
                }
                .setNegativeButton("キャンセル", null)
                .show()
        }
    }

    /** サイドバーの左右選択。 */
    private fun bindMenuSide(prefs: SharedPreferences) {
        val button = findViewById<Button>(R.id.menuSideButton)
        fun show() {
            button.text = when (prefs.getString(Prefs.MENU_SIDE, "left")) {
                "right" -> "右"
                "both" -> "両方"
                else -> "左"
            }
        }
        show()
        button.setOnClickListener {
            val labels = listOf("左", "右", "両方")
            val keys = listOf("left", "right", "both")
            val current = keys.indexOf(prefs.getString(Prefs.MENU_SIDE, "left"))
            AlertDialog.Builder(this)
                .setTitle("サイドバーの位置")
                .setSingleChoiceItems(labels.toTypedArray(), current) { dialog, which ->
                    prefs.edit().putString(Prefs.MENU_SIDE, keys[which]).apply()
                    show()
                    dialog.dismiss()
                }
                .setNegativeButton("キャンセル", null)
                .show()
        }
    }

    /**
     * メニュータイルの並び順と表示／非表示。行ごとに ↑↓ と
     * 表示スイッチを付け、変更のたびに保存して一覧を作り直す。
     */
    private fun bindMenuTiles(prefs: SharedPreferences) {
        val container = findViewById<LinearLayout>(R.id.menuTilesContainer)
        val labels = mapOf(
            "back" to "← 戻る", "forward" to "→ 進む", "reload" to "↻ 更新",
            "fontMinus" to "A- 文字を小さく", "fontPlus" to "A+ 文字を大きく",
            "vertical" to "縦書き",
            "fullscreen" to "全画面", "reader" to "本文だけ", "speech" to "読み上げ"
        )
        fun order(): MutableList<String> {
            val saved = (prefs.getString(Prefs.MENU_TILES, "") ?: "")
                .split(",").filter { it in labels }.distinct().toMutableList()
            for (key in labels.keys) if (key !in saved) saved.add(key)
            return saved
        }
        fun hidden(): MutableSet<String> =
            (prefs.getString(Prefs.MENU_HIDDEN, "") ?: "")
                .split(",").filter { it.isNotEmpty() }.toMutableSet()
        fun save(order: List<String>, hidden: Set<String>) {
            prefs.edit()
                .putString(Prefs.MENU_TILES, order.joinToString(","))
                .putString(Prefs.MENU_HIDDEN, hidden.joinToString(","))
                .apply()
        }
        fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
        fun rebuild() {
            container.removeAllViews()
            val ord = order()
            val hid = hidden()
            ord.forEachIndexed { index, key ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(0, dp(6), 0, dp(6))
                }
                row.addView(TextView(this).apply {
                    text = labels[key]
                    textSize = 15f
                    setTextColor(getColor(R.color.m3_on_surface))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                fun moveButton(text: String, delta: Int): Button = Button(this).apply {
                    this.text = text
                    minWidth = 0
                    setPadding(0, 0, 0, 0)
                    setBackgroundResource(R.drawable.btn_tonal)
                    setTextColor(getColor(R.color.m3_on_primary_container))
                    layoutParams = LinearLayout.LayoutParams(dp(40), dp(38)).apply {
                        marginStart = dp(6)
                    }
                    isEnabled = index + delta in ord.indices
                    alpha = if (isEnabled) 1f else 0.35f
                    setOnClickListener {
                        val o = order()
                        val i = o.indexOf(key)
                        val j = i + delta
                        if (j in o.indices) {
                            o[i] = o[j].also { o[j] = o[i] }
                            save(o, hidden())
                            rebuild()
                        }
                    }
                }
                row.addView(moveButton("↑", -1))
                row.addView(moveButton("↓", 1))
                row.addView(Switch(this).apply {
                    isChecked = key !in hid
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = dp(10) }
                    setOnCheckedChangeListener { _, checked ->
                        val h = hidden()
                        if (checked) h.remove(key) else h.add(key)
                        save(order(), h)
                    }
                })
                container.addView(row)
            }
        }
        rebuild()
    }

    /** 見出しタップで中身を開閉する折り畳みセクション。 */
    private fun bindCollapsible(headerId: Int, bodyId: Int, title: String) {
        val header = findViewById<TextView>(headerId)
        val body = findViewById<android.view.View>(bodyId)
        header.setOnClickListener {
            val open = body.visibility != android.view.View.VISIBLE
            body.visibility = if (open) android.view.View.VISIBLE else android.view.View.GONE
            header.text = (if (open) "▾ " else "▸ ") + title
        }
    }

    /** スイッチ1個と設定キー1個の結び付け（読み込み＋変更時の保存）。 */
    private fun bind(sw: Switch, key: String, prefs: SharedPreferences, default: Boolean = false) {
        sw.isChecked = prefs.getBoolean(key, default)
        sw.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(key, checked).apply()
        }
    }

    /** 余白1行分: [-] 値 [+] ステッパー、0〜64px を 4px 刻みで増減する。 */
    private fun bindMargin(
        minusId: Int, plusId: Int, valueId: Int,
        key: String, default: Int, prefs: SharedPreferences
    ) {
        val valueView = findViewById<TextView>(valueId)
        fun current() = prefs.getInt(key, default).coerceIn(0, 64)
        fun show() { valueView.text = "${current()} px" }
        show()
        findViewById<Button>(minusId).setOnClickListener {
            val v = (current() - 4).coerceIn(0, 64)
            prefs.edit().putInt(key, v).apply()
            show()
        }
        findViewById<Button>(plusId).setOnClickListener {
            val v = (current() + 4).coerceIn(0, 64)
            prefs.edit().putInt(key, v).apply()
            show()
        }
    }
}
