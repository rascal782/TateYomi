package jp.muse.tateyomi

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.net.Uri
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.File
import java.io.FileInputStream
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject

/**
 * メイン画面。WebView で小説サイトを表示し、[TateYomiJs] のスクリプトを
 * 注入して本文を縦書きにする。通常モードでは広告はサイトの表示のまま残す。
 *
 * このクラスの責務:
 * - ライフサイクルと表示状態（縦書き／文字サイズ／本文だけ／全画面）の復元・保存
 * - 設定値の読み込み（キーは [Prefs]）
 * - リンク遷移の振り分け（対応サイト内はアプリ内、それ以外は標準ブラウザ）
 * - 本文だけモード・全画面・サイドバーメニューの表示制御
 * - ページめくりアニメーション（スナップショットの折りめくり）とキー／タッチ処理
 */
class MainActivity : Activity() {

    companion object {
        // 閲覧履歴画面（HistoryActivity）への遷移コード
        private const val REQUEST_HISTORY = 1001

        // メニュータイルのキー（デフォルトの並び順）
        val MENU_TILE_KEYS = listOf(
            "back", "forward", "reload", "fontMinus", "fontPlus",
            "vertical", "fullscreen", "reader", "speech"
        )
    }

    // ================================================================
    // 状態と設定値
    // ================================================================

    // ビュー参照
    private lateinit var webView: WebView
    private lateinit var urlEdit: EditText
    private lateinit var flipView: PageFlipView // ページめくりアニメーション用の重ね表示
    private lateinit var progressPanel: View // 読書位置スライダー（中央タップで表示・非表示）
    private lateinit var progressLabel: TextView
    private lateinit var progressSeek: SeekBar
    private var progressDragging = false // スライダーをドラッグ中（位置通知でつまみを上書きしない）

    // 表示状態（終了時に保存し、再起動時に復元する）
    private var verticalEnabled = false // 縦書きON/OFF（初回はOFF）
    private var fontSizePx = 20 // 本文の文字サイズ(px)
    private var isFullscreen = false
    private var isReaderMode = false // 本文だけモード
    private var restoreFullscreen = false // 復元用: 前回終了時に全画面だったか
    private var lastAppliedUrl: String? = null // 縦書きを適用済みのURL（再適用の抑制用）
    // 読書位置の保存用。JSブリッジはバックグラウンドスレッドから呼ばれるため Volatile。
    @Volatile private var lastKnownUrl: String? = null // 位置の通知が属するページのURL
    @Volatile private var lastSavedPosPair: String? = null // 直近に保存した「URL+位置」（重複保存の抑制用）
    private var pendingSettingsReport = false // 設定画面から戻ってきた直後かどうか
    // onCreate の時点でインポート直後フラグが立っていたか。立っていれば
    // onCreate が復元済みの設定・表示状態・last_url を読んで開いている
    // （冷起動）ので、onResume ではフラグを消すだけで遷移し直さない。
    private var restorePendingAtCreate = false

    // 設定値（loadSettings で読み直す。キーは Prefs、デフォルト値もそちら側の慣例に従う）
    private var pageMode = false
    private var menuSidebar = false
    private var menuSideMode = "left" // left / right / both
    private var sidebarRight = false // 今開いている（次に開く）側
    private var menuTilesOrder: List<String> = MENU_TILE_KEYS
    private var menuHidden: Set<String> = emptySet()
    private var volumePageKeys = true
    private var flipAnim = true
    private var swipeRightNext = true // →スワイプで次へ（日本の本の向き、デフォルトON）
    // ページめくり調整（デフォルトは従来の挙動。範囲外の保存値でも破綻しないよう
    // loadSettings でクランプする）
    private var flipSensitivityPercent = 100 // ドラッグ感度（50〜200）
    private var flipCommitPercent = 25 // 確定しきい値（ボックス幅に対する%、10〜50）
    private var flipTiltPercent = 100 // カールの傾き（0〜200）
    private var flipShadowPercent = 100 // カールの影の濃さ（0〜200）
    private var flipDurationMs = 430 // 自動めくりアニメーション時間（150〜900）
    private var bgColorKey = "white" // 背景色
    private var fontFamilyKey = "" // フォント
    private var letterSpacingPercent = 3 // 字間（文字サイズに対する%、-5〜20）
    private var lineHeightPercent = 190 // 行幅（%、120〜260）
    private var marginTop = 16
    private var marginRight = 12
    private var marginBottom = 16
    private var marginLeft = 12
    // サイト別: 各話タイトル／前書き／あとがきを縦書きに含めるか（n=なろう, h=ハーメルン）
    private var nIncTitle = false
    private var nIncMaegaki = false
    private var nIncAtogaki = false
    private var hIncTitle = false
    private var hIncMaegaki = false
    private var hIncAtogaki = false
    // 読み上げ設定
    private var ttsEngine = "" // エンジンのパッケージ名（空=デフォルト）
    private var ttsRatePercent = 100
    private var ttsAutoNext = true
    private var ttsFollow = true

    // 読み上げの状態。システム音声版と VOICEVOX 版を持ち、設定で選ばれた
    // 方を readAloud として使う（どちらも SpeechPlayer の同じ契約）。
    private lateinit var readAloud: SpeechPlayer
    private lateinit var systemReadAloud: ReadAloud
    private lateinit var voicevoxReadAloud: VoicevoxReadAloud
    private var speechNextHref: String? = null // 現在の話の「次へ」URL
    private var speechAutoAdvancePending = false // 次話へ移動後、自動で読み上げを始める

    // ページめくりアニメーションの実行中状態
    private var flipAnimating = false
    private var flipBitmap: Bitmap? = null

    // 指に追従するドラッグめくりの状態（JS のタッチハンドラから駆動される）
    private var dragFlipActive = false
    private var dragFlipSettling = false // 指を離した後の完了／復帰アニメーション中
    private var dragFlipOrig = "" // キャンセル時に戻す元のページ（"P<番号>"）
    private var dragFlipAnimator: ValueAnimator? = null

    // サイドバーの状態と、ツールバー⇔サイドバー切り替え用の退避レイアウト
    private var sidebarOpen = false
    private var savedToolbarState: List<Triple<View, LinearLayout.LayoutParams, Int>>? = null
    private var savedToolbarTexts: List<Pair<Button, CharSequence>>? = null

    // 左端スワイプ検出用（dispatchTouchEvent で使う）
    private var edgeDownX = -1f
    private var edgeDownY = -1f
    private var edgeFired = false

    /** 設定・表示状態の保存先。ファイル名は [Prefs.FILE_NAME] で共通化。 */
    private val prefs: SharedPreferences by lazy {
        getSharedPreferences(Prefs.FILE_NAME, Context.MODE_PRIVATE)
    }

    // ================================================================
    // 設定の読み込み
    // ================================================================

    /** 設定画面で変更された値をフィールドへ読み直す（onCreate と onResume で呼ぶ）。 */
    private fun loadSettings() {
        nIncTitle = prefs.getBoolean(Prefs.NAROU_INC_TITLE, false)
        nIncMaegaki = prefs.getBoolean(Prefs.NAROU_INC_MAEGAKI, false)
        nIncAtogaki = prefs.getBoolean(Prefs.NAROU_INC_ATOGAKI, false)
        pageMode = prefs.getBoolean(Prefs.PAGE_MODE, false)
        menuSidebar = prefs.getBoolean(Prefs.MENU_SIDEBAR, false)
        menuSideMode = prefs.getString(Prefs.MENU_SIDE, "left") ?: "left"
        sidebarRight = menuSideMode == "right"
        menuTilesOrder = parseMenuTiles(prefs.getString(Prefs.MENU_TILES, null))
        menuHidden = (prefs.getString(Prefs.MENU_HIDDEN, "") ?: "")
            .split(",").filter { it.isNotEmpty() }.toSet()
        volumePageKeys = prefs.getBoolean(Prefs.VOLUME_KEYS, true)
        flipAnim = prefs.getBoolean(Prefs.FLIP_ANIM, true)
        swipeRightNext = prefs.getBoolean(Prefs.SWIPE_RIGHT_NEXT, true)
        flipSensitivityPercent = prefs.getInt(Prefs.FLIP_SENSITIVITY, 100).coerceIn(50, 200)
        flipCommitPercent = prefs.getInt(Prefs.FLIP_COMMIT_THRESHOLD, 25).coerceIn(10, 50)
        flipTiltPercent = prefs.getInt(Prefs.FLIP_TILT, 100).coerceIn(0, 200)
        flipShadowPercent = prefs.getInt(Prefs.FLIP_SHADOW, 100).coerceIn(0, 200)
        flipDurationMs = prefs.getInt(Prefs.FLIP_DURATION_MS, 430).coerceIn(150, 900)
        // 余白は設定画面のステッパー範囲（0〜64px）にクランプする
        // （範囲外の保存値・復元値でも本文エリアが破綻しないように）。
        bgColorKey = prefs.getString(Prefs.BG_COLOR, "white") ?: "white"
        fontFamilyKey = prefs.getString(Prefs.FONT_FAMILY, "") ?: ""
        letterSpacingPercent = prefs.getInt(Prefs.LETTER_SPACING, 3).coerceIn(-5, 20)
        lineHeightPercent = prefs.getInt(Prefs.LINE_HEIGHT, 190).coerceIn(120, 260)
        marginTop = prefs.getInt(Prefs.MARGIN_TOP, 16).coerceIn(0, 64)
        marginRight = prefs.getInt(Prefs.MARGIN_RIGHT, 12).coerceIn(0, 64)
        marginBottom = prefs.getInt(Prefs.MARGIN_BOTTOM, 16).coerceIn(0, 64)
        marginLeft = prefs.getInt(Prefs.MARGIN_LEFT, 12).coerceIn(0, 64)
        hIncTitle = prefs.getBoolean(Prefs.HAMELN_INC_TITLE, false)
        hIncMaegaki = prefs.getBoolean(Prefs.HAMELN_INC_MAEGAKI, false)
        hIncAtogaki = prefs.getBoolean(Prefs.HAMELN_INC_ATOGAKI, false)
        ttsEngine = prefs.getString(Prefs.TTS_ENGINE, "") ?: ""
        // 読み上げ速度は設定画面の範囲（50〜200%）にクランプする。
        ttsRatePercent = prefs.getInt(Prefs.TTS_RATE, 100).coerceIn(50, 200)
        ttsAutoNext = prefs.getBoolean(Prefs.TTS_AUTO_NEXT, true)
        ttsFollow = prefs.getBoolean(Prefs.TTS_FOLLOW, true)
    }

    /**
     * バックアップのインポート直後かどうか。型の違う値が入っていても
     * 落ちないよう、getBoolean ではなく値そのもので判定する。
     * フラグが立っている間は、古い画面状態による上書き（表示状態・
     * 読書位置・last_url・閲覧履歴の保存）を止め、復元内容を守る。
     */
    private fun isBackupRestorePending(): Boolean =
        prefs.all[Prefs.BACKUP_RESTORE_PENDING] == true

    /** 表示状態（縦書き・文字サイズ・本文だけ・全画面）を保存値から読み直す。 */
    private fun readDisplayStateFromPrefs() {
        verticalEnabled = prefs.getBoolean(Prefs.STATE_VERTICAL, false)
        // 文字サイズは A−／A+ の範囲（12〜36px）にクランプする。
        fontSizePx = prefs.getInt(Prefs.STATE_FONT_SIZE, 20).coerceIn(12, 36)
        isReaderMode = prefs.getBoolean(Prefs.STATE_READER, false)
        restoreFullscreen = prefs.getBoolean(Prefs.STATE_FULLSCREEN, false)
    }

    /** 縦書きスイッチの変更処理（復元時の同期で付け外しするため切り出す）。 */
    private val verticalToggleListener =
        CompoundButton.OnCheckedChangeListener { _, checked ->
            verticalEnabled = checked
            if (checked) {
                applyVertical()
                if (isReaderMode) webView.evaluateJavascript(TateYomiJs.ENTER_READER, null)
            } else {
                hideProgressPanel()
                if (::readAloud.isInitialized) readAloud.stop()
                if (isReaderMode) exitReader() else webView.evaluateJavascript(TateYomiJs.DISABLE, null)
            }
        }

    /**
     * インポートで復元された表示状態を、今の画面のUIへ同期する。
     * ページ自体はこの後の遷移／リロードで開き直すので、ここでは
     * フィールドとボタン・スイッチ・全画面の見た目だけを合わせる。
     */
    private fun syncRestoredDisplayState(resetApplied: Boolean = true) {
        readDisplayStateFromPrefs()
        // スイッチの setChecked でリスナーが発火して二重適用にならないよう、
        // 一旦外してからチェック状態を合わせ、付け直す。
        val toggle = findViewById<Switch>(R.id.verticalToggle)
        toggle.setOnCheckedChangeListener(null)
        toggle.isChecked = verticalEnabled
        toggle.setOnCheckedChangeListener(verticalToggleListener)
        updateReaderButton()
        if (restoreFullscreen && !isFullscreen) enterFullscreen()
        else if (!restoreFullscreen && isFullscreen) exitFullscreen()
        // 開き直すページへ縦書きを適用し直せるよう、適用済みの印を消す
        // （冷起動では開いているページが既に復元内容なので消さない）。
        // 読書位置の重複保存抑制も、復元前の値で止まらないよう消す。
        if (resetApplied) lastAppliedUrl = null
        lastSavedPosPair = null
    }

    /**
     * インポート直後フラグを消費し、復元した設定・表示状態・ページで
     * 開き直す。設定画面から戻ったとき（通常経路）と、インポート後に
     * アプリを開き直したとき（冷起動）の両方から呼ばれる。
     */
    private fun consumeBackupRestore() {
        val coldStart = restorePendingAtCreate
        restorePendingAtCreate = false
        pendingSettingsReport = false
        // 先にフラグを消してから遷移する（遷移先の表示完了で
        // last_url・履歴が通常どおり記録されるように）。
        prefs.edit().remove(Prefs.BACKUP_RESTORE_PENDING).apply()
        loadSettings()
        applyMenuStyle()
        syncRestoredDisplayState(resetApplied = !coldStart)
        if (coldStart) {
            // onCreate が復元済みの表示状態と last_url で開いているので、
            // 遷移し直さない（ディープリンクで開いた場合もそちらを優先）。
            return
        }
        val restoredUrl = prefs.getString(Prefs.LAST_URL, null)
        if (!restoredUrl.isNullOrEmpty() &&
            (restoredUrl.startsWith("http://") || restoredUrl.startsWith("https://"))
        ) {
            load(restoredUrl)
        } else if (::webView.isInitialized && webView.url != null) {
            webView.reload()
        } else {
            load("https://syosetu.com/")
        }
    }

    // ================================================================
    // ライフサイクル
    // ================================================================

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // Keep all content (incl. the reader-mode text columns) clear of the
        // system status/navigation bars: pad the root view by the window insets.
        val contentRoot = findViewById<View>(android.R.id.content)
        contentRoot.setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION")
            v.setPadding(
                insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                insets.systemWindowInsetRight, insets.systemWindowInsetBottom
            )
            insets
        }
        contentRoot.requestApplyInsets()

        loadSettings()
        // インポート直後に開き直された場合は、ここで読む設定・表示状態・
        // last_url が既に復元済みの内容。onResume のフラグ消費では
        // 遷移し直さないよう、そのことを覚えておく。
        restorePendingAtCreate = isBackupRestorePending()
        // Restore the display state from when the app was last closed:
        // vertical writing, font size, reader mode, fullscreen.
        readDisplayStateFromPrefs()
        webView = findViewById(R.id.webView)
        urlEdit = findViewById(R.id.urlEdit)
        setupProgressPanel()
        // Tapping the URL field opens a pulldown of supported sites' home pages.
        urlEdit.setOnClickListener { showSiteMenu() }

        with(webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadsImagesAutomatically = true
            builtInZoomControls = true
            displayZoomControls = false
            // Fit wide (PC-style) layouts to the screen width on load. Without
            // this, pages wider than the viewport open at 100% scale, which
            // looks slightly zoomed-in, especially on tablets.
            useWideViewPort = true
            loadWithOverviewMode = true
            // Ads are intentionally NOT blocked: no shouldInterceptRequest ad filtering.
        }
        webView.webChromeClient = WebChromeClient()
        webView.addJavascriptInterface(PageBridge(), "TateYomiBridge")
        // Page-flip overlay (snapshot animation), hidden until a turn runs.
        flipView = PageFlipView(this)
        flipView.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        flipView.visibility = View.GONE
        (webView.parent.parent as FrameLayout).addView(flipView, FrameLayout.LayoutParams(1, 1))
        webView.webViewClient = object : WebViewClient() {
            // 端末フォント配信用の自前URLだけに応答する。広告など
            // サイトのリクエストには一切触らない。
            override fun shouldInterceptRequest(
                view: WebView?, request: WebResourceRequest?
            ): WebResourceResponse? {
                val url = request?.url ?: return null
                if (url.host != "tateyomi-font.local") return null
                val path = fontFamilyKey.removePrefix("file:")
                val file = File(path)
                if (!fontFamilyKey.startsWith("file:") || !file.isFile) {
                    return WebResourceResponse("text/plain", "utf-8", 404, "Not Found", null, null)
                }
                return try {
                    WebResourceResponse("font/ttf", null, FileInputStream(file))
                } catch (e: Exception) {
                    null
                }
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                hideProgressPanel()
                if (url != null) {
                    urlEdit.setText(url)
                    lastKnownUrl = url
                }
                // 読み上げ中の手動遷移では止める。自動で次話へ進む遷移
                // （speechAutoAdvancePending）のときだけ止めない。
                // エンジン初期化待ち（isStarting、VOICEVOXの初回は数秒
                // かかることがある）も止める。止めないと遷移先のページで
                // 前の話を読み始めてしまう。
                if (!speechAutoAdvancePending && ::readAloud.isInitialized &&
                    (readAloud.state != ReadAloud.State.IDLE || readAloud.isStarting)
                ) {
                    readAloud.stop()
                }
            }
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val target = request?.url ?: return false
                return handleNavigation(target)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                // インポート直後（フラグ消費前）に古いページの読み込み完了が
                // 割り込んでも、復元した last_url と閲覧履歴を上書きしない。
                val restorePending = isBackupRestorePending()
                // Remember the last shown page so a relaunch reopens it.
                if (url != null) {
                    if (!restorePending) {
                        prefs.edit().putString(Prefs.LAST_URL, url).apply()
                    }
                    lastKnownUrl = url
                }
                // 復元する読書位置は、適用処理（ページ分割の初期化で位置が
                // 一度先頭に戻る）より前に読み取っておく。
                val restorePos = savedReadingPos(url)
                // Reader mode needs the vertical pass first (it marks the body
                // element), even when the vertical toggle itself is OFF.
                if (verticalEnabled || isReaderMode) {
                    applyVertical()
                    lastAppliedUrl = url
                }
                if (isReaderMode) webView.evaluateJavascript(TateYomiJs.ENTER_READER, null)
                if (restorePos != null && (verticalEnabled || isReaderMode)) {
                    webView.evaluateJavascript(
                        "if (window.__tateyomiSetPos) window.__tateyomiSetPos('$restorePos');", null
                    )
                    // スクロール方式は、遅れて効くレイアウト調整で復元位置が
                    // ずれることがあるため、少し遅らせてもう一度だけ復元する。
                    // ユーザーが既に読み始めていたら邪魔しないよう、その時点の
                    // 位置が「先頭」か「復元位置そのもの」のときだけ行う。
                    if (restorePos.startsWith("S")) {
                        webView.postDelayed({
                            webView.evaluateJavascript(
                                "window.__tateyomiGetPos ? window.__tateyomiGetPos() : ''"
                            ) { cur ->
                                val now = cur?.trim()?.removeSurrounding("\"")
                                if (now.isNullOrEmpty() || now == restorePos) {
                                    webView.evaluateJavascript(
                                        "if (window.__tateyomiSetPos) window.__tateyomiSetPos('$restorePos');",
                                        null
                                    )
                                }
                            }
                        }, 1200)
                    }
                }
                // 読み上げが終わって自動で次話へ来た場合は、そのまま
                // 先頭から読み上げを続ける。
                if (speechAutoAdvancePending) {
                    speechAutoAdvancePending = false
                    if (verticalEnabled || isReaderMode) startSpeech(fromBeginning = true)
                }
                // 話ページなら閲覧履歴に記録する（非話ページはJS側が弾く）。
                // インポート直後は復元した履歴を古いページで上書きしない。
                if (url != null && !restorePending) recordHistory(url)
            }
        }

        // ツールバーの各ボタンの動作
        findViewById<Button>(R.id.goButton).setOnClickListener { load(urlEdit.text.toString()) }
        urlEdit.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_GO || event?.keyCode == KeyEvent.KEYCODE_ENTER) {
                load(urlEdit.text.toString()); true
            } else false
        }
        findViewById<Button>(R.id.backButton).setOnClickListener { if (webView.canGoBack()) webView.goBack() }
        findViewById<Button>(R.id.forwardButton).setOnClickListener { if (webView.canGoForward()) webView.goForward() }
        findViewById<Button>(R.id.reloadButton).setOnClickListener { webView.reload() }
        findViewById<Switch>(R.id.verticalToggle).isChecked = verticalEnabled
        findViewById<Switch>(R.id.verticalToggle)
            .setOnCheckedChangeListener(verticalToggleListener)
        findViewById<Button>(R.id.fontMinus).setOnClickListener {
            fontSizePx = (fontSizePx - 2).coerceAtLeast(12); if (verticalEnabled || isReaderMode) applyVertical()
        }
        findViewById<Button>(R.id.fontPlus).setOnClickListener {
            fontSizePx = (fontSizePx + 2).coerceAtMost(36); if (verticalEnabled || isReaderMode) applyVertical()
        }
        findViewById<Button>(R.id.fullscreenButton).setOnClickListener {
            closeSidebar()
            enterFullscreen()
        }
        findViewById<Button>(R.id.readerButton).setOnClickListener {
            closeSidebar()
            if (isReaderMode) exitReader() else enterReader()
        }
        systemReadAloud = ReadAloud(this, speechListener)
        voicevoxReadAloud = VoicevoxReadAloud(this, speechListener)
        readAloud = systemReadAloud
        SpeechService.controller = speechController
        findViewById<Button>(R.id.speechButton).setOnClickListener { toggleSpeech() }
        findViewById<Button>(R.id.speechButton).setOnLongClickListener {
            // エンジン初期化待ちの開始要求も長押しで取り消せるようにする。
            if (readAloud.state != ReadAloud.State.IDLE || readAloud.isStarting) {
                speechAutoAdvancePending = false
                readAloud.stop()
                Toast.makeText(this, "読み上げを止めました", Toast.LENGTH_SHORT).show()
            }
            true
        }
        findViewById<Button>(R.id.settingsButton).setOnClickListener {
            closeSidebar()
            pendingSettingsReport = true
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<Button>(R.id.menuButton).setOnClickListener { openSidebar(false) }
        findViewById<Button>(R.id.menuButtonRight).setOnClickListener { openSidebar(true) }
        findViewById<Button>(R.id.drawerClose).setOnClickListener { closeSidebar() }
        findViewById<View>(R.id.drawerScrim).setOnClickListener { closeSidebar() }
        applyMenuStyle()

        // 起動時に開くページ: ディープリンク > 前回の表示ページ > なろうトップ。
        val startUrl = intent?.dataString ?: savedInstanceState?.getString("url")
            ?: prefs.getString(Prefs.LAST_URL, null)
            ?: "https://syosetu.com/"
        load(startUrl)
        if (isReaderMode) updateReaderButton()
        if (restoreFullscreen) enterFullscreen()
        Toast.makeText(this, "縦書きはデフォルトOFF。話を開いたらスイッチONで縦書き（広告はそのまま）", Toast.LENGTH_LONG).show()
    }

    override fun onResume() {
        super.onResume()
        // バックアップのインポート直後は、通常の設定反映より優先して
        // 復元したページ・表示状態で開き直す（古い画面のまま戻ると
        // 復元した last_url・表示状態が上書きで消えてしまうため）。
        if (isBackupRestorePending()) {
            consumeBackupRestore()
            return
        }
        // Returning from the settings screen: pick up any changes and re-apply.
        loadSettings()
        applyMenuStyle()
        if (!::webView.isInitialized || webView.url == null) return
        if (pendingSettingsReport) {
            pendingSettingsReport = false
            if (verticalEnabled || isReaderMode) {
                // Reload the page so the new settings are applied to a fresh
                // page. Re-applying them in place left the screen in an odd
                // state (moved blocks and scroll positions half-updated).
                // onPageFinished re-applies vertical/reader mode.
                webView.reload()
            } else {
                Toast.makeText(this, "設定を保存しました。縦書きONにすると反映されます", Toast.LENGTH_LONG).show()
            }
        } else if ((verticalEnabled || isReaderMode) && webView.url != lastAppliedUrl) {
            // Ordinary resume (e.g. the page was restored): re-apply only if
            // this page was not applied yet, so the reading position of an
            // already-applied page is not reset.
            applyVertical()
            if (isReaderMode) webView.evaluateJavascript(TateYomiJs.ENTER_READER, null)
        }
    }

    override fun onPause() {
        super.onPause()
        // ドラッグめくりの途中で画面を離れたら、元のページへ戻して片付ける
        // （重ね表示と下のページがずれたまま残らないように）。
        if (dragFlipActive && !dragFlipSettling) endDragFlip(false)
        // JSからの逐次通知を取りこぼした場合に備え、最終位置を取得して保存する。
        if (::webView.isInitialized) {
            val url = webView.url
            webView.evaluateJavascript(
                "window.__tateyomiGetPos ? window.__tateyomiGetPos() : ''"
            ) { value ->
                // 復元が済む前に閉じられた場合などに、先頭位置で保存済みの
                // 読書位置を上書きしない（意図して先頭へ戻った場合は
                // ページめくり時の onPosition で既に保存されている）。
                saveReadingPos(url, value?.trim()?.removeSurrounding("\""), allowStart = false)
            }
        }
        saveUiState()
    }

    /** 読書位置をURLごとに保存する。値は「URL\n位置文字列」で持つ。 */
    private fun saveReadingPos(url: String?, pos: String?, allowStart: Boolean = true) {
        // インポート直後は、古いページの位置（onPause の非同期取得含む）で
        // 復元した読書位置を上書きしない。
        if (isBackupRestorePending()) return
        if (url.isNullOrEmpty() || pos.isNullOrEmpty()) return
        if (!allowStart && (pos == "P0" || pos == "C0")) return
        val pair = url + "\n" + pos
        if (pair == lastSavedPosPair) return
        lastSavedPosPair = pair
        prefs.edit().putString(Prefs.POS_PREFIX + url.hashCode(), pair).apply()
    }

    /** 保存済みの読書位置を取り出す。URLが一致し、形式が正しい場合のみ返す。 */
    private fun savedReadingPos(url: String?): String? {
        if (url.isNullOrEmpty()) return null
        val raw = prefs.getString(Prefs.POS_PREFIX + url.hashCode(), null) ?: return null
        val sep = raw.indexOf('\n')
        if (sep < 0 || raw.substring(0, sep) != url) return null
        val pos = raw.substring(sep + 1)
        // C<文字数> の末尾に挿絵ページの印 i<連続枚数> が付くことがある。
        return if (pos.matches(Regex("(?:[PS][0-9.]+|C[0-9]+(?:i[0-9]+)?)"))) pos else null
    }

    /** 表示状態を保存し、再起動時に復元できるようにする。 */
    private fun saveUiState() {
        // インポート直後は、メモリ上の古い表示状態で復元内容を上書きしない。
        if (isBackupRestorePending()) return
        prefs.edit()
            .putBoolean(Prefs.STATE_VERTICAL, verticalEnabled)
            .putInt(Prefs.STATE_FONT_SIZE, fontSizePx)
            .putBoolean(Prefs.STATE_READER, isReaderMode)
            .putBoolean(Prefs.STATE_FULLSCREEN, isFullscreen)
            .apply()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("url", webView.url)
    }

    override fun onDestroy() {
        if (SpeechService.controller === speechController) SpeechService.controller = null
        speechServiceStopHandler.removeCallbacks(speechServiceStopRunnable)
        SpeechService.stop(this)
        if (::systemReadAloud.isInitialized) systemReadAloud.shutdown()
        if (::voicevoxReadAloud.isInitialized) voicevoxReadAloud.shutdown()
        super.onDestroy()
    }

    // 戻るボタンの優先順位: スライダーを閉じる > サイドバーを閉じる >
    // 全画面を抜ける > 本文だけを抜ける > 履歴を戻る。
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::progressPanel.isInitialized && progressPanel.visibility == View.VISIBLE) hideProgressPanel()
        else if (sidebarOpen) closeSidebar()
        else if (isFullscreen) exitFullscreen()
        else if (isReaderMode) exitReader()
        else if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }

    // ================================================================
    // WebView の読み込みと遷移判定
    // ================================================================

    /** URL欄の内容を読み込む。読み込み時はキーボードを閉じ、URL欄をタップ専用に戻す。 */
    private fun load(raw: String) {
        // Any navigation ends URL editing: hide the keyboard and make the
        // field tap-for-menu only again.
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(urlEdit.windowToken, 0)
        urlEdit.clearFocus()
        urlEdit.isFocusable = false
        urlEdit.isFocusableInTouchMode = false
        hideProgressPanel()
        webView.loadUrl(UrlUtils.normalize(raw))
    }

    // ================================================================
    // 読書位置スライダー（画面中央タップで表示・非表示）
    // ================================================================

    /**
     * 下部スライダーの初期化。日本の本に合わせて右端が話の先頭、
     * 左へドラッグするほど後ろの位置になる（電子書籍アプリと同じ向き）。
     * ドラッグ中は移動先の割合だけ表示し、指を離した時点でその位置へ
     * ジャンプする（ドラッグ中の逐次ジャンプはページ再組み立てが重いため）。
     */
    private fun setupProgressPanel() {
        progressPanel = findViewById(R.id.progressPanel)
        progressLabel = findViewById(R.id.progressLabel)
        progressSeek = findViewById(R.id.progressSeek)
        progressSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val ratio = (seekBar!!.max - progress).toDouble() / seekBar.max
                progressLabel.text = "${(ratio * 100).toInt()}%へ移動"
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                progressDragging = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                progressDragging = false
                val ratio = (seekBar!!.max - seekBar.progress).toDouble() / seekBar.max
                // 先頭へのジャンプは割合0だと JS 側が「位置なし」とみなすため
                // 文字数0で指定する。先頭が挿絵ページの場合に飛ばさないよう
                // 挿絵の印も付ける（先頭が本文なら印は無視される）。
                val pos = if (ratio <= 0.0) "C0i1" else "S$ratio"
                webView.evaluateJavascript(
                    "if (window.__tateyomiSetPos) window.__tateyomiSetPos('$pos');" +
                        " if (window.__tateyomiReportPos) window.__tateyomiReportPos();",
                    null
                )
                refreshProgress()
            }
        })
    }

    private fun toggleProgressPanel() {
        if (!::progressPanel.isInitialized) return
        if (progressPanel.visibility == View.VISIBLE) {
            hideProgressPanel()
        } else if (verticalEnabled || isReaderMode) {
            progressPanel.visibility = View.VISIBLE
            refreshProgress()
        }
    }

    private fun hideProgressPanel() {
        if (::progressPanel.isInitialized) progressPanel.visibility = View.GONE
    }

    /** JS から現在の進捗（割合・現在ページ・総ページ）を取得して表示に反映する。 */
    private fun refreshProgress() {
        if (!::progressPanel.isInitialized || progressPanel.visibility != View.VISIBLE) return
        if (progressDragging) return
        webView.evaluateJavascript(
            "window.__tateyomiProgress ? window.__tateyomiProgress() : ''"
        ) { value ->
            val text = value?.trim('"') ?: return@evaluateJavascript
            val parts = text.split("|")
            if (parts.size != 3) {
                // 本文が無いページではスライダーを出さない。
                hideProgressPanel()
                return@evaluateJavascript
            }
            val ratio = parts[0].toDoubleOrNull() ?: return@evaluateJavascript
            val page = parts[1].toIntOrNull() ?: 0
            val total = parts[2].toIntOrNull() ?: 0
            if (progressDragging) return@evaluateJavascript
            progressSeek.progress =
                ((1.0 - ratio.coerceIn(0.0, 1.0)) * progressSeek.max).toInt()
            val percent = (ratio.coerceIn(0.0, 1.0) * 100).toInt()
            progressLabel.text = when {
                total > 0 -> "${total}ページ中 ${page}ページ・${percent}%"
                page > 0 -> "${page}ページ・${percent}%"
                else -> "${percent}%"
            }
        }
    }

    /**
     * Navigation policy: moving around inside the current site (same
     * registrable domain, e.g. ncode.syosetu.com <-> syosetu.com) stays in
     * the app. Anything that leaves the site — ad clicks, links to other
     * services — opens in the device's default browser instead.
     * Returns true when the navigation was handled (not loaded in WebView).
     */
    private fun handleNavigation(target: Uri): Boolean {
        val scheme = target.scheme?.lowercase() ?: return false
        if (scheme != "http" && scheme != "https") {
            // tel:, mailto:, intent: etc. — hand them to the system and
            // never load them in the WebView.
            try {
                startActivity(Intent(Intent.ACTION_VIEW, target))
            } catch (e: ActivityNotFoundException) {
                // No app can handle it; just swallow the navigation.
            }
            return true
        }
        val targetHost = target.host ?: return false
        // The novel services' own domains always stay in the app, wherever
        // the user currently is. The Narou group spans several subdomains
        // (ncode / yomou / mypage / noc / mnlt / mid ...) plus the partner
        // illustration site Mitemin; Hameln lives on syosetu.org.
        if (isServiceHost(targetHost)) return false
        val currentHost = webView.url?.let { Uri.parse(it).host } ?: return false
        if (sameSiteFamily(currentHost, targetHost)) return false
        return try {
            startActivity(Intent(Intent.ACTION_VIEW, target))
            true
        } catch (e: ActivityNotFoundException) {
            false // No browser available: fall back to loading in the WebView.
        }
    }

    /** 対応小説サービスのドメイン（グループサイトを含む）。 */
    private val serviceDomains = listOf("syosetu.com", "syosetu.org", "mitemin.net")

    private fun isServiceHost(host: String): Boolean {
        val h = host.lowercase()
        return serviceDomains.any { h == it || h.endsWith(".$it") }
    }

    /** Registrable-domain comparison: subdomains count as the same site. */
    private fun sameSiteFamily(a: String, b: String): Boolean {
        fun family(host: String): String {
            val parts = host.lowercase().split(".")
            return if (parts.size >= 2) parts.takeLast(2).joinToString(".") else host.lowercase()
        }
        return family(a) == family(b)
    }

    // ================================================================
    // URL欄とサイト選択メニュー
    // ================================================================

    /** URL欄タップで出す、対応サイトのホームへのプルダウンメニュー。 */
    private fun showSiteMenu() {
        val menu = PopupMenu(this, urlEdit)
        menu.menu.add(0, 1, 0, "小説家になろう（ホーム）")
        menu.menu.add(0, 2, 0, "ハーメルン（ホーム）")
        menu.menu.add(0, 3, 0, "閲覧履歴")
        menu.menu.add(0, 4, 0, "URLを直接入力…")
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> { load("https://syosetu.com/"); true }
                2 -> { load("https://syosetu.org/"); true }
                // URL欄はサイドバー方式でも常時表示されるので、どちらの
                // メニュー方式でもここから履歴を開ける。
                3 -> {
                    @Suppress("DEPRECATION")
                    startActivityForResult(
                        Intent(this, HistoryActivity::class.java), REQUEST_HISTORY
                    )
                    true
                }
                4 -> { focusUrlEdit(); true }
                else -> false
            }
        }
        menu.show()
    }

    /** 閲覧履歴画面で選ばれた話をアプリ内で開く（読書位置も復元される）。 */
    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_HISTORY && resultCode == RESULT_OK) {
            val url = data?.getStringExtra(HistoryActivity.EXTRA_URL)
            if (!url.isNullOrEmpty()) {
                closeSidebar()
                load(url)
            }
        }
    }

    /**
     * 表示したページが話ページなら閲覧履歴に記録する。
     * 判定とタイトル取得は [TateYomiJs.HISTORY_INFO]（読み取り専用）が行い、
     * 非話ページでは空文字列が返る。話タイトルが取れなければ URL の
     * 話番号で「第N話」と補う。
     */
    private fun recordHistory(url: String) {
        if (isBackupRestorePending()) return
        if (!url.startsWith("http://") && !url.startsWith("https://")) return
        webView.evaluateJavascript(TateYomiJs.HISTORY_INFO) { raw ->
            // 評価中にインポートが割り込んだ場合も、復元した履歴を守る。
            if (isBackupRestorePending()) return@evaluateJavascript
            // evaluateJavascript の戻り値はJSONエンコードされた文字列。
            // 読み上げ抽出と同じ方式でデコードする。
            val jsonText = try {
                if (raw.isNullOrEmpty() || raw == "null") ""
                else org.json.JSONArray("[$raw]").getString(0)
            } catch (e: Exception) {
                ""
            }
            if (jsonText.isEmpty()) return@evaluateJavascript
            val data = try {
                JSONObject(jsonText)
            } catch (e: Exception) {
                return@evaluateJavascript
            }
            // 評価中に別ページへ遷移していたら、返ってきたタイトルは
            // 遷移先のものなので記録しない（遷移先はその表示完了時に
            // 改めて記録される）。次話へ素早く進んだ場合などに、
            // 前の話の URL で次の話のタイトルを記録しないため。
            val href = data.optString("href")
            if (href.isEmpty() || !HistoryStore.samePage(url, href)) return@evaluateJavascript
            val (key, episodeNo) = HistoryStore.workKeyAndEpisode(url)
            val episode = data.optString("episode").ifEmpty {
                if (episodeNo != null) "第${episodeNo}話" else ""
            }
            HistoryStore.record(
                prefs,
                HistoryStore.Entry(
                    key = key,
                    site = HistoryStore.siteName(url),
                    work = data.optString("work"),
                    episode = episode,
                    url = url,
                    timeMs = System.currentTimeMillis()
                )
            )
        }
    }

    private fun focusUrlEdit() {
        // The URL field is normally not focusable (a tap just opens the site
        // menu, no keyboard). Only direct input makes it editable.
        urlEdit.isFocusable = true
        urlEdit.isFocusableInTouchMode = true
        urlEdit.requestFocus()
        urlEdit.selectAll()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(urlEdit, InputMethodManager.SHOW_IMPLICIT)
    }

    // ================================================================
    // 縦書きの適用
    // ================================================================

    private fun bgColorCss(): String = when (bgColorKey) {
        "cream" -> "#f7f0dd"
        "green" -> "#e6f2e4"
        "blue" -> "#e3edf7"
        "dark" -> "#121212"
        else -> "#ffffff"
    }

    private fun textColorCss(): String = if (bgColorKey == "dark") "#e8e8e8" else "#1c1b1f"

    private fun fontFamilyCss(): String = when {
        fontFamilyKey.startsWith("file:") -> "'TateYomiUserFont', serif"
        fontFamilyKey == "serif" -> "serif"
        fontFamilyKey == "sans-serif" -> "sans-serif"
        else -> "inherit"
    }

    /** 現在の設定値で [TateYomiJs.enable] をページに注入する。 */
    private fun applyVertical() {
        webView.evaluateJavascript(
            TateYomiJs.enable(
                fontSizePx, lineHeightPercent / 100.0, letterSpacingPercent / 100.0,
                bgColorCss(), textColorCss(), fontFamilyCss(), fontFamilyKey.startsWith("file:"),
                nIncTitle, nIncMaegaki, nIncAtogaki,
                hIncTitle, hIncMaegaki, hIncAtogaki,
                pageMode, flipAnim, swipeRightNext,
                flipSensitivityPercent, flipCommitPercent, menuSidebar, menuSideMode,
                marginTop, marginRight, marginBottom, marginLeft,
                // 初回適用・縦書きOFF→ON直後の位置復元用（形式は検証済み）
                savedReadingPos(webView.url) ?: ""
            ),
            null
        )
    }

    // ================================================================
    // 本文だけモードと全画面
    // ================================================================

    private fun enterReader() {
        // Vertical first (marks the body element), then hide everything else
        // in the page. The app's own top UI stays visible so font size etc.
        // can still be adjusted; only the Fullscreen button hides the UI.
        applyVertical()
        webView.evaluateJavascript(TateYomiJs.ENTER_READER) { value ->
            if (value?.contains("no-target") == true) {
                // This page has no novel body: do not stay in reader mode.
                isReaderMode = false
                updateReaderButton()
                Toast.makeText(this, "このページでは本文が見つかりませんでした", Toast.LENGTH_SHORT).show()
            }
        }
        isReaderMode = true
        updateReaderButton()
    }

    private fun exitReader() {
        webView.evaluateJavascript(TateYomiJs.EXIT_READER, null)
        isReaderMode = false
        updateReaderButton()
        if (!verticalEnabled) webView.evaluateJavascript(TateYomiJs.DISABLE, null)
    }

    /** 本文だけボタンの見た目: モード中はプライマリ塗り、通常時はトーナル。 */
    private fun updateReaderButton() {
        // The reader button lives in the toolbar now; while active it uses
        // the filled primary style, otherwise the tonal style.
        val btn = findViewById<Button>(R.id.readerButton)
        if (isReaderMode) {
            btn.setBackgroundResource(R.drawable.btn_primary)
            btn.setTextColor(Color.WHITE)
        } else {
            btn.setBackgroundResource(R.drawable.btn_tonal)
            btn.setTextColor(Color.parseColor("#1D192B"))
        }
    }

    private fun enterFullscreen() {
        isFullscreen = true
        // Hide the whole header container (URL bar + both toolbar rows) as
        // one view, so rows added later are hidden automatically too.
        findViewById<View>(R.id.headerBar).visibility = View.GONE
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
        // There is no on-screen exit button (it overlapped the text):
        // fullscreen is exited with the Back button. Say so once.
        if (!prefs.getBoolean(Prefs.HINT_FULLSCREEN_BACK, false)) {
            prefs.edit().putBoolean(Prefs.HINT_FULLSCREEN_BACK, true).apply()
            Toast.makeText(this, "全画面を終わるには、戻るボタンを押してね", Toast.LENGTH_LONG).show()
        }
    }

    private fun exitFullscreen() {
        isFullscreen = false
        findViewById<View>(R.id.headerBar).visibility = View.VISIBLE
        window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
    }

    // ================================================================
    // サイドバーメニュー
    // ================================================================

    /**
     * Menu placement (setting): the controls block (both toolbar rows)
     * either sits under the URL bar as before, or moves into a left
     * sidebar. The block itself is reparented, so all listeners and
     * states (switch, reader-button highlight) carry over as-is.
     */
    /** 保存された並び順を検証し、足りないタイルは末尾に補う。 */
    private fun parseMenuTiles(raw: String?): List<String> {
        val saved = (raw ?: "").split(",").filter { it in MENU_TILE_KEYS }.distinct()
        return saved + MENU_TILE_KEYS.filter { it !in saved }
    }

    private fun tileView(key: String): View = findViewById(
        when (key) {
            "back" -> R.id.backButton
            "forward" -> R.id.forwardButton
            "reload" -> R.id.reloadButton
            "fontMinus" -> R.id.fontMinus
            "fontPlus" -> R.id.fontPlus
            "vertical" -> R.id.verticalTile
            "fullscreen" -> R.id.fullscreenButton
            "reader" -> R.id.readerButton
            else -> R.id.speechButton
        }
    )

    /**
     * タイルの並び順と表示／非表示を適用する。ツールバー方式では
     * 見えているタイルを上段6個・下段残りに詰め直し、サイドバー
     * 方式では縦並びの順序として効く（組み替えはこの後で行う）。
     */
    private fun applyMenuTiles() {
        val toolBar = findViewById<LinearLayout>(R.id.toolBar)
        val toolBar2 = findViewById<LinearLayout>(R.id.toolBar2)
        val tiles = menuTilesOrder.map { it to tileView(it) }
        tiles.forEach { (_, v) -> (v.parent as? ViewGroup)?.removeView(v) }
        val visible = tiles.filter { (key, _) -> key !in menuHidden }
        visible.forEachIndexed { index, (key, v) ->
            v.visibility = View.VISIBLE
            val bar = if (menuSidebar || index < 6) toolBar else toolBar2
            bar.addView(v)
            if (!menuSidebar) {
                v.layoutParams = LinearLayout.LayoutParams(
                    0, if (bar === toolBar) dp(44) else dp(48),
                    if (key == "vertical") 1.4f else 1f
                ).apply { if (bar.childCount > 1) marginStart = dp(6) }
            }
        }
        tiles.filter { (key, _) -> key in menuHidden }.forEach { (_, v) ->
            v.visibility = View.GONE
            toolBar2.addView(v)
        }
        toolBar.visibility = if (visible.isEmpty()) View.GONE else View.VISIBLE
        toolBar2.visibility =
            if (!menuSidebar && visible.size > 6) View.VISIBLE else View.GONE
        if (menuSidebar) toolBar2.visibility = View.GONE
    }

    /** サイドバーの左右（両方モード含む）と、☰ボタンの位置を適用する。 */
    private fun applyMenuSide() {
        val sidebar = findViewById<LinearLayout>(R.id.sidebar)
        (sidebar.layoutParams as android.widget.FrameLayout.LayoutParams).gravity =
            if (sidebarRight) android.view.Gravity.END else android.view.Gravity.START
        sidebar.layoutParams = sidebar.layoutParams
        val urlBar = findViewById<LinearLayout>(R.id.urlBar)
        val btn = findViewById<Button>(R.id.menuButton)
        val btnRight = findViewById<Button>(R.id.menuButtonRight)
        (btn.parent as? ViewGroup)?.removeView(btn)
        (btnRight.parent as? ViewGroup)?.removeView(btnRight)
        when (menuSideMode) {
            "right" -> {
                urlBar.addView(btnRight)
                urlBar.addView(btn)
                btn.visibility = if (menuSidebar) View.VISIBLE else View.GONE
                btnRight.visibility = View.GONE
            }
            "both" -> {
                urlBar.addView(btn, 0)
                urlBar.addView(btnRight)
                val vis = if (menuSidebar) View.VISIBLE else View.GONE
                btn.visibility = vis
                btnRight.visibility = vis
            }
            else -> {
                urlBar.addView(btn, 0)
                urlBar.addView(btnRight)
                btn.visibility = if (menuSidebar) View.VISIBLE else View.GONE
                btnRight.visibility = View.GONE
            }
        }
        (btn.layoutParams as LinearLayout.LayoutParams).apply {
            marginStart = if (menuSideMode == "right") dp(8) else 0
            marginEnd = if (menuSideMode == "right") 0 else dp(8)
        }
        (btnRight.layoutParams as LinearLayout.LayoutParams).apply {
            marginStart = dp(8)
            marginEnd = 0
        }
    }

    /**
     * 設定ボタンは並び替え・非表示の対象にせず、固定の場所に置く。
     * 非表示にできると設定画面へ二度と入れなくなるため。
     * サイドバー方式ではサイドバーの一番下、ツールバー方式では
     * URLバーの右端（開くボタンの右）。
     */
    private fun applySettingsButtonPlace() {
        val btn = findViewById<Button>(R.id.settingsButton)
        (btn.parent as? ViewGroup)?.removeView(btn)
        if (menuSidebar) {
            val slot = findViewById<LinearLayout>(R.id.sidebarSettingsSlot)
            slot.addView(btn)
            btn.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48)
            )
            btn.gravity = android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START
            btn.setPadding(dp(16), 0, dp(8), 0)
            btn.text = "⚙ 設定"
        } else {
            val urlBar = findViewById<LinearLayout>(R.id.urlBar)
            urlBar.addView(btn)
            btn.layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                marginStart = dp(8)
            }
            btn.gravity = android.view.Gravity.CENTER
            btn.setPadding(0, 0, 0, 0)
            btn.text = "⚙"
        }
        btn.visibility = View.VISIBLE
    }

    private fun applyMenuStyle() {
        val controls = findViewById<LinearLayout>(R.id.controlsBar)
        val header = findViewById<LinearLayout>(R.id.headerBar)
        val slot = findViewById<LinearLayout>(R.id.sidebarSlot)
        val btn = findViewById<Button>(R.id.menuButton)
        applyMenuSide()
        applyMenuTiles()
        applySettingsButtonPlace()
        if (menuSidebar) {
            if (controls.parent !== slot) {
                (controls.parent as? ViewGroup)?.removeView(controls)
                slot.addView(controls)
            }
            restyleControlsForSidebar()
        } else {
            if (sidebarOpen) closeSidebar()
            if (controls.parent !== header) {
                (controls.parent as? ViewGroup)?.removeView(controls)
                header.addView(controls)
            }
            restoreToolbarControls()
            findViewById<View>(R.id.sidebar).visibility = View.GONE
            findViewById<View>(R.id.drawerScrim).visibility = View.GONE
        }
    }

    // The toolbar rows are built for a wide horizontal bar; moved into
    // the narrow sidebar as-is they look cramped (user feedback). In
    // sidebar mode the same controls are restyled into a vertical list
    // of full-width labeled rows; the original layout is saved once and
    // restored when the controls move back to the toolbar.
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    /** サイドバー用に、ボタン群を縦並びの全幅ラベル付き行へ組み替える。 */
    private fun restyleControlsForSidebar() {
        val toolBar = findViewById<LinearLayout>(R.id.toolBar)
        val toolBar2 = findViewById<LinearLayout>(R.id.toolBar2)
        if (savedToolbarState == null) {
            val state = mutableListOf<Triple<View, LinearLayout.LayoutParams, Int>>()
            listOf(toolBar, toolBar2).forEach { bar ->
                state.add(Triple(bar, LinearLayout.LayoutParams(bar.layoutParams as LinearLayout.LayoutParams), bar.orientation))
                for (i in 0 until bar.childCount) {
                    val child = bar.getChildAt(i)
                    val ori = if (child is LinearLayout) child.orientation else -1
                    state.add(Triple(child, LinearLayout.LayoutParams(child.layoutParams as LinearLayout.LayoutParams), ori))
                }
            }
            savedToolbarState = state
            savedToolbarTexts = listOf(
                R.id.backButton, R.id.forwardButton, R.id.reloadButton,
                R.id.fontMinus, R.id.fontPlus
            ).map { id -> findViewById<Button>(id).let { btn -> btn to btn.text } }
        }
        listOf(toolBar, toolBar2).forEach { bar ->
            bar.orientation = LinearLayout.VERTICAL
            bar.layoutParams = (bar.layoutParams as LinearLayout.LayoutParams).apply {
                width = LinearLayout.LayoutParams.MATCH_PARENT
                height = LinearLayout.LayoutParams.WRAP_CONTENT
            }
            for (i in 0 until bar.childCount) {
                val child = bar.getChildAt(i)
                val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48))
                if (i > 0) lp.topMargin = dp(6)
                child.layoutParams = lp
                if (child is Button) {
                    child.gravity = android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START
                    child.setPadding(dp(16), 0, dp(8), 0)
                }
            }
        }
        findViewById<Button>(R.id.backButton).text = "← 戻る"
        findViewById<Button>(R.id.forwardButton).text = "→ 進む"
        findViewById<Button>(R.id.reloadButton).text = "↻ 更新"
        findViewById<Button>(R.id.fontMinus).text = "A- 文字を小さく"
        findViewById<Button>(R.id.fontPlus).text = "A+ 文字を大きく"
    }

    /** サイドバー用に組み替えたボタン群を、ツールバーの元のレイアウトへ戻す。 */
    private fun restoreToolbarControls() {
        val state = savedToolbarState ?: return
        state.forEach { (view, lp, orientation) ->
            view.layoutParams = LinearLayout.LayoutParams(lp)
            if (orientation >= 0 && view is LinearLayout) view.orientation = orientation
            if (view is Button) {
                view.gravity = android.view.Gravity.CENTER
                view.setPadding(0, 0, 0, 0)
            }
        }
        savedToolbarTexts?.forEach { (btn, text) -> btn.text = text }
    }

    private fun openSidebar(right: Boolean = sidebarRight) {
        if (!menuSidebar || sidebarOpen) return
        sidebarRight = right
        applyMenuSide()
        sidebarOpen = true
        val sidebar = findViewById<View>(R.id.sidebar)
        val scrim = findViewById<View>(R.id.drawerScrim)
        scrim.visibility = View.VISIBLE
        sidebar.visibility = View.VISIBLE
        sidebar.post {
            val w = sidebar.width.toFloat()
            if (w > 0) {
                sidebar.translationX = if (sidebarRight) w else -w
                sidebar.animate().translationX(0f).setDuration(200).start()
            }
            scrim.alpha = 0f
            scrim.animate().alpha(1f).setDuration(200).start()
        }
    }

    private fun closeSidebar() {
        if (!sidebarOpen) return
        sidebarOpen = false
        val sidebar = findViewById<View>(R.id.sidebar)
        val scrim = findViewById<View>(R.id.drawerScrim)
        val w = sidebar.width.toFloat()
        if (w > 0) {
            sidebar.animate().translationX(if (sidebarRight) w else -w).setDuration(180).withEndAction {
                sidebar.visibility = View.GONE
                scrim.visibility = View.GONE
                sidebar.translationX = 0f
            }.start()
            scrim.animate().alpha(0f).setDuration(180).start()
        } else {
            sidebar.visibility = View.GONE
            scrim.visibility = View.GONE
        }
    }

    // ================================================================
    // 読み上げ
    // ================================================================

    /** 読み上げエンジンからの通知（別スレッドのことがあるので UI スレッドへ寄せる）。 */
    private val speechListener = object : ReadAloud.Listener {
        override fun onChunkStart(offset: Int, length: Int) {
            runOnUiThread {
                // 読み上げ位置に合わせてページをめくり、今読んでいる
                // ところをハイライトする（座標は読書位置と同じ）。
                val js = StringBuilder()
                if (ttsFollow) {
                    js.append("if (window.__tateyomiSetPos) window.__tateyomiSetPos('C$offset');")
                }
                js.append("if (window.__tateyomiHighlightSpeech) window.__tateyomiHighlightSpeech($offset, $length);")
                webView.evaluateJavascript(js.toString(), null)
            }
        }

        override fun onFinishedAll() {
            runOnUiThread {
                val next = speechNextHref
                if (ttsAutoNext && !next.isNullOrEmpty()) {
                    // 「次へ」を押して次の話へ。読み込み完了後に自動で続ける。
                    speechAutoAdvancePending = true
                    load(next)
                } else {
                    Toast.makeText(this@MainActivity, "読み上げ終わり", Toast.LENGTH_SHORT).show()
                }
            }
        }

        override fun onStateChanged() {
            runOnUiThread {
                updateSpeechButton()
                updateSpeechNotification()
            }
        }

        override fun onError(message: String) {
            runOnUiThread {
                speechAutoAdvancePending = false
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    // 通知サービスの停止予約。次話への自動遷移では一度 IDLE を経由するので、
    // すぐ止めず少し待って、再開しなかった場合だけ止める（画面オフ時に
    // サービスを止めてしまうと、背景から再開できなくなることがあるため）。
    private val speechServiceStopHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val speechServiceStopRunnable = Runnable { SpeechService.stop(this) }

    /** 読み上げ状態に合わせて通知（再生／停止ボタン付き）を出し入れする。 */
    private fun updateSpeechNotification() {
        if (!::readAloud.isInitialized) return
        when (readAloud.state) {
            ReadAloud.State.PLAYING, ReadAloud.State.PAUSED -> {
                speechServiceStopHandler.removeCallbacks(speechServiceStopRunnable)
                SpeechService.update(
                    this,
                    webView.title?.ifEmpty { "読み上げ" } ?: "読み上げ",
                    playing = readAloud.state == ReadAloud.State.PLAYING
                )
            }
            ReadAloud.State.IDLE -> {
                // ハイライトを消し、通知は少し遅らせて止める。
                webView.evaluateJavascript(
                    "if (window.__tateyomiClearSpeechHighlight) window.__tateyomiClearSpeechHighlight();",
                    null
                )
                speechServiceStopHandler.removeCallbacks(speechServiceStopRunnable)
                speechServiceStopHandler.postDelayed(speechServiceStopRunnable, 3000)
            }
        }
    }

    /** 通知の再生／停止ボタンからの操作。 */
    private val speechController = object : SpeechService.Controller {
        override fun onPlayPause() {
            runOnUiThread { toggleSpeech(fromNotification = true) }
        }

        override fun onStop() {
            runOnUiThread {
                speechAutoAdvancePending = false
                readAloud.stop()
            }
        }
    }

    /**
     * 設定で選ばれたエンジン（システム音声／アプリ内蔵VOICEVOX）で
     * 読み上げを始める。エンジンが変わったら前の方を止める。
     */
    private fun startReadAloud(chunks: List<ReadAloud.Chunk>, startIndex: Int) {
        val player: SpeechPlayer =
            if (ttsEngine == Prefs.TTS_ENGINE_VOICEVOX) voicevoxReadAloud else systemReadAloud
        if (readAloud !== player &&
            (readAloud.state != ReadAloud.State.IDLE || readAloud.isStarting)
        ) {
            readAloud.stop()
        }
        readAloud = player
        readAloud.start(chunks, startIndex, ttsEngine, ttsRatePercent / 100f)
    }

    /**
     * 読み上げボタン: 押すたびに開始／停止（オフ）の切り替え。
     * 通知のボタンだけは一時停止／再開として働く。
     */
    private fun toggleSpeech(fromNotification: Boolean = false) {
        if (fromNotification) {
            if (readAloud.isStarting) return // 初期化待ちの二重開始を防ぐ
            when (readAloud.state) {
                ReadAloud.State.PLAYING -> readAloud.pause()
                ReadAloud.State.PAUSED -> readAloud.resume(ttsRatePercent / 100f)
                // 通知は話の終了後も数秒残る。その間に一時停止を押しても
                // 読み直しを始めない（開始はアプリ内のボタンからだけ）。
                ReadAloud.State.IDLE -> Unit
            }
            return
        }
        if (readAloud.state != ReadAloud.State.IDLE || readAloud.isStarting) {
            // 再生中・一時停止中・初期化待ち中にもう一度押したらオフにする。
            speechAutoAdvancePending = false
            readAloud.stop()
        } else {
            startSpeech(fromBeginning = false)
        }
    }

    /** 通知に再生／停止ボタンを出すための許可（Android 13+）。無くても読み上げは動く。 */
    private fun requestNotificationPermission() {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    /**
     * ダブルタップした行の位置（本文先頭からの文字数）から読み上げを始める。
     * 再生中・一時停止中ならその位置へジャンプして読み直す。
     */
    private fun startSpeechAtOffset(offset: Int) {
        // チャンクは覚えておかず毎回抽出し直す。本文だけモードの出入りや
        // 設定変更で本文の構成（前へ/次へボタンや前書きの有無）が変わると、
        // 覚えていたチャンクの文字数座標がずれて別の文を読み始めてしまうため。
        startSpeech(fromBeginning = false, explicitOffset = offset)
    }

    /**
     * [offset] を含む文（チャンク）から始まる一覧にする。文の途中を
     * 指しても、その文の先頭から読み、ハイライトも1文まるごとを指す。
     */
    private fun chunksFromOffset(
        chunks: List<ReadAloud.Chunk>, offset: Int
    ): List<ReadAloud.Chunk> {
        var idx = 0
        for (i in chunks.indices) {
            if (chunks[i].offset <= offset) idx = i else break
        }
        return chunks.subList(idx, chunks.size)
    }

    /**
     * 現在の話の本文を抽出して読み上げを始める。[fromBeginning] が false の
     * ときは、今表示している位置（読書位置）を含むチャンクから始める。
     * [explicitOffset] が 0 以上なら、その文字数位置から始める（行のダブルタップ）。
     */
    private fun startSpeech(fromBeginning: Boolean, explicitOffset: Int = -1) {
        if (!verticalEnabled && !isReaderMode) {
            Toast.makeText(this, "縦書きをONにしてから押してね", Toast.LENGTH_SHORT).show()
            return
        }
        requestNotificationPermission()
        webView.evaluateJavascript(
            "window.__tateyomiExtractSpeech ? window.__tateyomiExtractSpeech() : ''"
        ) { raw ->
            // evaluateJavascript の戻り値は JS 文字列を JSON 符号化したもの。
            // 外側の文字列として正しく復号してから中身の JSON を読む。
            val data = try {
                if (raw.isNullOrEmpty() || raw == "null") null
                else JSONObject(org.json.JSONArray("[$raw]").getString(0))
            } catch (e: Exception) {
                null
            }
            if (data == null) {
                Toast.makeText(this, "このページでは本文が見つかりませんでした", Toast.LENGTH_SHORT).show()
                return@evaluateJavascript
            }
            speechNextHref = data.optString("next").ifEmpty { null }
            val paras = mutableListOf<Pair<String, Int>>()
            val arr = data.optJSONArray("paras")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val p = arr.optJSONObject(i) ?: continue
                    paras.add(p.optString("t") to p.optInt("o"))
                }
            }
            val chunks = chunkParagraphs(paras)
            if (chunks.isEmpty()) {
                Toast.makeText(this, "読み上げる本文がありませんでした", Toast.LENGTH_SHORT).show()
                return@evaluateJavascript
            }
            if (!prefs.getBoolean(Prefs.HINT_SPEECH_STOP, false)) {
                prefs.edit().putBoolean(Prefs.HINT_SPEECH_STOP, true).apply()
                Toast.makeText(this, "読み上げボタンをもう一度押すと停止、一時停止は通知から", Toast.LENGTH_LONG).show()
            }
            if (explicitOffset >= 0) {
                val sliced = chunksFromOffset(chunks, explicitOffset)
                if (sliced.isNotEmpty()) {
                    startReadAloud(sliced, 0)
                }
            } else if (fromBeginning) {
                startReadAloud(chunks, 0)
            } else {
                // 今の表示位置から読み始めるため、現在の読書位置を取得する。
                webView.evaluateJavascript(
                    "window.__tateyomiGetPos ? window.__tateyomiGetPos() : ''"
                ) { posRaw ->
                    val pos = posRaw?.trim()?.removeSurrounding("\"") ?: ""
                    val startIndex = speechStartIndex(chunks, pos)
                    startReadAloud(chunks, startIndex)
                }
            }
        }
    }

    /** 読書位置文字列から、読み始めのチャンク番号を求める。 */
    private fun speechStartIndex(chunks: List<ReadAloud.Chunk>, pos: String): Int {
        val total = (chunks.lastOrNull()?.let { it.offset + it.text.length } ?: 0).coerceAtLeast(1)
        val offset = when {
            // 挿絵ページの印 i<連続枚数> が付くことがある。
            pos.startsWith("C") -> pos.substring(1).substringBefore('i').toIntOrNull() ?: 0
            pos.startsWith("S") -> ((pos.substring(1).toDoubleOrNull() ?: 0.0) * total).toInt()
            else -> 0
        }
        if (offset <= 0) return 0
        // 挿絵ページから読み始める場合は、挿絵より前の文を読み直さず、
        // 挿絵の後ろの最初の文から始める。
        if (pos.contains('i')) {
            val next = chunks.indexOfFirst { it.offset >= offset }
            if (next >= 0) return next
        }
        var index = 0
        for (i in chunks.indices) {
            if (chunks[i].offset <= offset) index = i else break
        }
        return index
    }

    /**
     * 段落テキストを読み上げチャンクに分ける。文の切れ目（。！？）で切り、
     * 1文を1チャンクにする（ハイライトが1文を指す）。長すぎる文だけ読点か文字数で割る。
     */
    private fun chunkParagraphs(paras: List<Pair<String, Int>>): List<ReadAloud.Chunk> {
        val chunks = mutableListOf<ReadAloud.Chunk>()
        for ((text, baseOffset) in paras) {
            // 文への分割（開始位置も覚える）。読み上げの区切りは1文単位にし、
            // ハイライトも1文まるごとを指すようにする。
            val sentences = mutableListOf<Pair<String, Int>>()
            var start = 0
            var i = 0
            while (i < text.length) {
                if (text[i] in "。！？!?") {
                    // 「！？」のような連続や閉じ括弧までを同じ文に含める
                    // （「？」だけの文ができて読み飛ばされるのを防ぐ）。
                    var end = i + 1
                    while (end < text.length && text[end] in "。！？!?」』）)】") end++
                    sentences.add(text.substring(start, end) to start)
                    start = end
                    i = end
                } else {
                    i++
                }
            }
            if (start < text.length) sentences.add(text.substring(start) to start)

            var firstInPara = true
            fun addChunk(t: String, offset: Int) {
                val trimmed = t.trim()
                // 「＊＊＊」「―――」のような記号だけの文は読み上げ対象にしない。
                // エンジンによってはエラーになったり、完了通知が来ずに
                // 次話への自動遷移まで止まってしまうことがあるため。
                if (trimmed.any { it.isLetterOrDigit() }) {
                    // 先頭の空白を落とした分だけ開始位置も進める
                    // （ハイライトが文頭からずれないように）。
                    val leading = t.length - t.trimStart().length
                    chunks.add(
                        ReadAloud.Chunk(trimmed, offset + leading, paraStart = firstInPara)
                    )
                    firstInPara = false
                }
            }
            for ((sentence, sStart) in sentences) {
                var rest = sentence
                var restStart = sStart
                while (rest.length > 110) {
                    // 長すぎる文だけは、70文字付近の読点か文字数で割る。
                    var cut = rest.lastIndexOf('、', 70)
                    if (cut < 30) cut = 70 else cut += 1
                    addChunk(rest.substring(0, cut), baseOffset + restStart)
                    rest = rest.substring(cut)
                    restStart += cut
                }
                addChunk(rest, baseOffset + restStart)
            }
        }
        return chunks
    }

    /** 読み上げボタンの見た目: 読み上げ中／一時停止中はプライマリ塗り。 */
    private fun updateSpeechButton() {
        val btn = findViewById<Button>(R.id.speechButton)
        if (::readAloud.isInitialized &&
            (readAloud.state != ReadAloud.State.IDLE || readAloud.isStarting)
        ) {
            btn.setBackgroundResource(R.drawable.btn_primary)
            btn.setTextColor(Color.WHITE)
        } else {
            btn.setBackgroundResource(R.drawable.btn_tonal)
            btn.setTextColor(Color.parseColor("#1D192B"))
        }
    }

    // ================================================================
    // ページめくり（アニメーションとブリッジ）
    // ================================================================

    /** Bridge called from the page's pager (tap / swipe page turns). */
    private inner class PageBridge {
        @JavascriptInterface
        fun onPageTurn(dir: Int) {
            runOnUiThread { animatePageTurn(dir) }
        }

        /**
         * 指に追従するドラッグめくりの開始。dest／orig は "P<ページ番号>"、
         * 形状は読み上げボックスの矩形と innerWidth（CSS px）。
         * ブリッジ呼び出しは JS 側が待つ同期呼び出しだが、ここでは UI
         * スレッドへ投げるだけにしてすぐ戻る。開始→移動→終了の順序は
         * JS からの呼び出し順に UI スレッドのキューへ積まれることで保たれる。
         */
        @JavascriptInterface
        fun onDragFlipStart(
            dir: Int, dest: String, orig: String,
            left: Double, top: Double, width: Double, height: Double, innerWidth: Double,
            touchYRatio: Double
        ) {
            runOnUiThread {
                startDragFlip(dir, dest, orig, left, top, width, height, innerWidth, touchYRatio)
            }
        }

        /** ドラッグ中の進行度（0..1）と指のY位置（ボックス内の割合0..1）。 */
        @JavascriptInterface
        fun onDragFlipMove(progress: Double, touchYRatio: Double) {
            runOnUiThread {
                if (dragFlipActive && !dragFlipSettling) {
                    flipView.progress = progress.toFloat().coerceIn(0f, 1f)
                    if (touchYRatio.isFinite()) {
                        flipView.touchYRatio = touchYRatio.toFloat().coerceIn(0f, 1f)
                    }
                    flipView.invalidate()
                }
            }
        }

        /** 指を離した。commit=true ならめくり完了、false なら元のページへ戻す。 */
        @JavascriptInterface
        fun onDragFlipEnd(commit: Boolean) {
            runOnUiThread { endDragFlip(commit) }
        }

        /** 読書位置が変わるたびに JS から通知される（ページめくり／スクロール停止時）。 */
        @JavascriptInterface
        fun onPosition(pos: String) {
            saveReadingPos(lastKnownUrl, pos)
            runOnUiThread { refreshProgress() }
        }

        /** 本文の中央をシングルタップしたとき、読書位置スライダーを出し入れする。 */
        @JavascriptInterface
        fun onCenterTap() {
            runOnUiThread { toggleProgressPanel() }
        }

        /** 行をダブルタップしたとき、その位置（本文先頭からの文字数）が通知される。 */
        @JavascriptInterface
        fun onTapSpeech(offset: Int) {
            runOnUiThread { startSpeechAtOffset(offset) }
        }
    }

    /** One page turn: book-style flip animation when enabled, else smooth scroll. */
    private fun turnPage(dir: Int) {
        if (flipAnim) {
            animatePageTurn(dir)
        } else {
            webView.evaluateJavascript("if (window.__tateyomiTurn) window.__tateyomiTurn($dir);", null)
        }
    }

    /**
     * Book-style page turn: snapshot the reading box, jump the WebView's
     * scroll to the destination page underneath, then flip the snapshot
     * away in 3D on the overlay view.
     *
     * JS から受け取る情報は TateYomiJs 側の __tateyomiPageTurnInfo が返す
     * "移動先|left|top|幅|高さ|innerWidth" の文字列（詳細は TateYomiJs の
     * プロトコル説明を参照）。移動先はスクロール方式ではスクロール量、
     * ページ分割方式では "P<ページ番号>" になる。
     */
    private fun animatePageTurn(dir: Int) {
        if (flipAnimating || !::webView.isInitialized || !::flipView.isInitialized) return
        flipAnimating = true
        webView.evaluateJavascript(
            "window.__tateyomiPageTurnInfo ? window.__tateyomiPageTurnInfo($dir) : ''"
        ) { result ->
            val parts = result?.trim()?.removeSurrounding("\"")?.split("|")
            // parts[0] is the destination: a scroll offset in scroll
            // mode, or "P<page index>" in paginated mode — not numeric
            // in the latter case, so only the geometry parts (1..5)
            // are validated as numbers.
            val nums = parts?.drop(1)?.map { it.toDoubleOrNull() }
            if (parts == null || parts.size < 6 || nums == null || nums.any { it == null }) {
                flipAnimating = false
                return@evaluateJavascript
            }
            val dest = parts[0]
            if (!prepareFlipOverlay(dir, nums[0]!!, nums[1]!!, nums[2]!!, nums[3]!!, nums[4]!!)) {
                // The box is barely visible: skip the flip, just jump.
                webView.evaluateJavascript("window.__tateyomiJumpTo && window.__tateyomiJumpTo(\"$dest\")", null)
                flipAnimating = false
                return@evaluateJavascript
            }
            // Move the real content underneath, then run the flip.
            webView.evaluateJavascript("window.__tateyomiJumpTo && window.__tateyomiJumpTo(\"$dest\")", null)
            val animator = ValueAnimator.ofFloat(0f, 1f)
            animator.duration = flipDurationMs.toLong()
            animator.interpolator = DecelerateInterpolator()
            animator.addUpdateListener { a ->
                val p = a.animatedValue as Float
                flipView.progress = p
                // 自動めくりでは仮想のドラッグ点を下の角から上へ移動させ、
                // 斜めの折り目でめくれるカールの見た目にする。
                flipView.touchYRatio = 0.9f - 0.4f * p
                flipView.invalidate()
            }
            animator.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    finishFlipOverlay()
                }
                override fun onAnimationCancel(animation: Animator) {
                    onAnimationEnd(animation)
                }
            })
            animator.start()
        }
    }

    /**
     * 読み上げボックスのスナップショットを撮って重ね表示をボックスの位置に
     * 出す（進行度0）。形状は CSS px で、innerWidth で実ピクセルへ換算する。
     * ボックスがほとんど見えていない場合は false（呼び出し側でただの
     * ジャンプに切り替える）。
     */
    private fun prepareFlipOverlay(
        dir: Int, left: Double, top: Double, width: Double, height: Double, innerWidth: Double
    ): Boolean {
        if (innerWidth <= 0) return false
        val scale = webView.width.toDouble() / innerWidth
        var srcL = left * scale
        var srcT = top * scale
        var srcR = srcL + width * scale
        var srcB = srcT + height * scale
        // Clip the box rect to the visible WebView area.
        srcL = srcL.coerceAtLeast(0.0); srcT = srcT.coerceAtLeast(0.0)
        srcR = srcR.coerceAtMost(webView.width.toDouble())
        srcB = srcB.coerceAtMost(webView.height.toDouble())
        val bw = (srcR - srcL).toInt()
        val bh = (srcB - srcT).toInt()
        if (bw < 50 || bh < 50) return false
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val snapshotCanvas = Canvas(bmp)
        snapshotCanvas.translate(-srcL.toFloat(), -srcT.toFloat())
        webView.draw(snapshotCanvas)
        // Position the overlay exactly over the box.
        val wloc = IntArray(2); webView.getLocationInWindow(wloc)
        val root = flipView.parent as FrameLayout
        val rloc = IntArray(2); root.getLocationInWindow(rloc)
        val lp = FrameLayout.LayoutParams(bw, bh)
        lp.leftMargin = (wloc[0] - rloc[0] + srcL).toInt()
        lp.topMargin = (wloc[1] - rloc[1] + srcT).toInt()
        flipView.layoutParams = lp
        flipBitmap?.recycle()
        flipBitmap = bmp
        // A Japanese (right-bound) book: forward turns sweep the page
        // to the right over the right-hand spine, backward mirrored.
        flipView.setFlip(bmp, mirror = dir < 0)
        // カールの傾き・影の濃さ（設定値。描画側でもクランプされる）
        flipView.tiltScale = flipTiltPercent / 100f
        flipView.shadowScale = flipShadowPercent / 100f
        flipView.visibility = View.VISIBLE
        return true
    }

    /** 重ね表示を片付けて、めくり中フラグを下ろす。 */
    private fun finishFlipOverlay() {
        flipView.visibility = View.GONE
        flipView.clearFlip()
        flipBitmap?.recycle()
        flipBitmap = null
        flipAnimating = false
    }

    /**
     * 指に追従するドラッグめくりの開始。現在のページをスナップショットして
     * 重ね、下の実コンテンツを移動先ページへジャンプさせる。この時点では
     * まだキャンセルで戻る可能性があるため、位置通知は抑制してジャンプし、
     * 確定／復帰のどちらかで最終位置を通知し直す。
     */
    private fun startDragFlip(
        dir: Int, dest: String, orig: String,
        left: Double, top: Double, width: Double, height: Double, innerWidth: Double,
        touchYRatio: Double
    ) {
        if (flipAnimating || dragFlipActive ||
            !::webView.isInitialized || !::flipView.isInitialized
        ) return
        // dest / orig は "P<ページ番号>" のみ受け付ける（JS側と両側で検証）。
        if (!dest.matches(Regex("P[0-9]+")) || !orig.matches(Regex("P[0-9]+"))) return
        flipAnimating = true
        dragFlipActive = true
        dragFlipSettling = false
        dragFlipOrig = orig
        if (!prepareFlipOverlay(dir, left, top, width, height, innerWidth)) {
            // ボックスがほとんど見えていない: 追従表示はせず、ただ移動先へ
            // ジャンプして確定扱いにする（以降の move/end は無視される）。
            dragFlipActive = false
            webView.evaluateJavascript(
                "window.__tateyomiJumpTo && window.__tateyomiJumpTo(\"$dest\")", null
            )
            flipAnimating = false
            return
        }
        if (touchYRatio.isFinite()) {
            flipView.touchYRatio = touchYRatio.toFloat().coerceIn(0f, 1f)
        }
        webView.evaluateJavascript(
            "window.__tateyomiJumpTo && window.__tateyomiJumpTo(\"$dest\", true)", null
        )
    }

    /**
     * ドラッグ終了。確定なら残りをめくり切り、キャンセルなら元のページの
     * 見た目へ戻してから下の実コンテンツも元のページへ戻す。どちらでも
     * 最終位置を通知し直すので、読書位置の記録は結果と一致する。
     */
    private fun endDragFlip(commit: Boolean) {
        if (!dragFlipActive || dragFlipSettling) return
        dragFlipSettling = true
        val from = flipView.progress
        val to = if (commit) 1f else 0f
        val animator = ValueAnimator.ofFloat(from, to)
        animator.duration = (flipDurationMs * Math.abs(to - from)).toLong()
            .coerceIn(minOf(120, flipDurationMs).toLong(), flipDurationMs.toLong())
        animator.interpolator = DecelerateInterpolator()
        animator.addUpdateListener { a ->
            flipView.progress = a.animatedValue as Float
            flipView.invalidate()
        }
        var settled = false
        fun settle() {
            if (settled) return
            settled = true
            dragFlipAnimator = null
            if (commit) {
                // 下は既に移動先ページ。抑制していた位置通知をここで出す。
                webView.evaluateJavascript(
                    "window.__tateyomiReportPos && window.__tateyomiReportPos()", null
                )
                dragFlipActive = false
                dragFlipSettling = false
                finishFlipOverlay()
            } else {
                // 下の実コンテンツを元のページへ戻してから重ね表示を消す。
                // 先に消すと移動先ページが一瞬見えてしまうため、JS の実行
                // 完了を待ってから片付ける。
                webView.evaluateJavascript(
                    "window.__tateyomiJumpTo && window.__tateyomiJumpTo(\"$dragFlipOrig\", true);" +
                        "window.__tateyomiReportPos && window.__tateyomiReportPos();"
                ) {
                    flipView.postDelayed({
                        dragFlipActive = false
                        dragFlipSettling = false
                        finishFlipOverlay()
                    }, 32)
                }
            }
        }
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) { settle() }
            override fun onAnimationCancel(animation: Animator) { settle() }
        })
        dragFlipAnimator = animator
        animator.start()
    }

    // ================================================================
    // キー入力とタッチ処理
    // ================================================================

    /**
     * Volume keys turn pages while reading (setting, ON by default):
     * volume up = previous page, volume down = next page. Only while
     * vertical writing / reader mode is active; elsewhere the keys keep
     * their normal volume role.
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (volumePageKeys && (verticalEnabled || isReaderMode)) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> { turnPage(-1); return true }
                KeyEvent.KEYCODE_VOLUME_DOWN -> { turnPage(1); return true }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    /**
     * Edge swipe: a rightward drag starting at the very left edge of
     * the screen opens the sidebar (sidebar mode only). The page's own
     * pager would read the same gesture as a "previous page" swipe, so
     * the JS pager is told to ignore this one gesture.
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (menuSidebar && !sidebarOpen) {
            val density = resources.displayMetrics.density
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    edgeDownX = ev.x; edgeDownY = ev.y; edgeFired = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val screenW = resources.displayMetrics.widthPixels.toFloat()
                    val fromRight = edgeDownX > screenW - 32 * density
                    val fromLeft = edgeDownX in 0f..(32 * density)
                    val atEdge = when (menuSideMode) {
                        "right" -> fromRight
                        "both" -> fromLeft || fromRight
                        else -> fromLeft
                    }
                    if (!edgeFired && atEdge) {
                        val dx = ev.x - edgeDownX
                        val dy = Math.abs(ev.y - edgeDownY)
                        val toward = if (fromRight) -dx else dx
                        if (toward > 44 * density && dy < 56 * density) {
                            edgeFired = true
                            openSidebar(fromRight)
                            if (::webView.isInitialized) {
                                webView.evaluateJavascript(
                                    "window.__tateyomiSuppressTurnUntil = Date.now() + 600;", null
                                )
                            }
                        }
                    }
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }
}
