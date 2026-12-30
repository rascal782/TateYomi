package jp.muse.tateyomi

/**
 * SharedPreferences の保存先ファイル名とキー名の定義。
 * MainActivity と SettingsActivity の両方から参照する。
 *
 * 注意: ファイル名・キー文字列は、既存端末に保存済みの設定を引き継ぐための
 * 互換性情報なので変更してはいけない。各キーのデフォルト値は、読み書きする
 * 側（getBoolean / getInt の呼び出し側）に置いてある。
 */
object Prefs {
    /** SharedPreferences のファイル名。 */
    const val FILE_NAME = "tateyomi_prefs"

    // ---- 設定画面で変更するキー ----
    const val PAGE_MODE = "page_mode" // ページめくりモード
    const val MENU_SIDEBAR = "menu_sidebar" // メニューをサイドバーにする
    const val MENU_SIDE = "menu_side" // サイドバーの左右（left/right）
    const val MENU_TILES = "menu_tiles" // メニュータイルの並び順（カンマ区切り）
    const val MENU_HIDDEN = "menu_hidden" // 非表示のメニュータイル（カンマ区切り）
    const val VOLUME_KEYS = "volume_keys" // 音量ボタンでページ送り（デフォルトON）
    const val FLIP_ANIM = "flip_anim" // ページめくりアニメーション（デフォルトON）
    const val SWIPE_RIGHT_NEXT = "swipe_right_next" // →スワイプで次のページ（デフォルトON、OFFは←で次へ）
    // ページめくり調整（デフォルトは従来の挙動と一致。範囲は読み取り側でクランプ）
    const val FLIP_SENSITIVITY = "flip_sensitivity" // ドラッグ感度（パーセント、デフォルト100、50〜200）
    const val FLIP_COMMIT_THRESHOLD = "flip_commit_threshold" // 確定しきい値（ボックス幅に対するパーセント、デフォルト25、10〜50）
    const val FLIP_TILT = "flip_tilt" // カールの傾き（パーセント、デフォルト100、0〜200）
    const val FLIP_SHADOW = "flip_shadow" // カールの影の濃さ（パーセント、デフォルト100、0〜200）
    const val FLIP_DURATION_MS = "flip_duration_ms" // 自動めくりアニメーション時間（ms、デフォルト430、150〜900）
    const val BG_COLOR = "bg_color" // 本文の背景色（white/cream/green/blue/dark）
    const val FONT_FAMILY = "font_family" // フォント（空=デフォルト、serif、sans-serif、file:<パス>）
    const val LETTER_SPACING = "letter_spacing" // 字間（文字サイズに対するパーセント、デフォルト3、-5〜20）
    const val LINE_HEIGHT = "line_height" // 行幅（パーセント、デフォルト190、120〜260）
    const val MARGIN_TOP = "margin_top" // 本文エリアの余白（上）
    const val MARGIN_RIGHT = "margin_right" // 余白（右＝本文の始まり側）
    const val MARGIN_BOTTOM = "margin_bottom" // 余白（下）
    const val MARGIN_LEFT = "margin_left" // 余白（左＝本文の終わり側）

    // 読み上げ
    const val TTS_ENGINE = "tts_engine" // 読み上げエンジンのパッケージ名（空=デフォルト）
    const val TTS_RATE = "tts_rate" // 読み上げ速度（パーセント、デフォルト100）
    const val TTS_AUTO_NEXT = "tts_auto_next" // 終わったら自動で次の話へ（デフォルトON）
    const val TTS_FOLLOW = "tts_follow" // 読み上げ位置に合わせてページをめくる（デフォルトON）
    // TTS_ENGINE に入れる特別な値。システムのエンジン（パッケージ名）ではなく
    // アプリ内蔵の VOICEVOX CORE で読み上げることを表す。
    const val TTS_ENGINE_VOICEVOX = "voicevox"
    const val VV_MODEL_FILE = "vv_model_file" // VOICEVOX: 使う音声モデル（.vvmファイル名）
    const val VV_STYLE_ID = "vv_style_id" // VOICEVOX: 使うスタイルID（デフォルト-1=未選択）
    const val VV_STYLE_LABEL = "vv_style_label" // VOICEVOX: 選択中のキャラ／スタイル名（表示用）
    const val VV_TERMS_AGREED = "vv_terms_agreed" // VOICEVOX利用規約への同意済みか

    // サイト別: 各話タイトル／前書き／あとがきを縦書きに含めるか（小説家になろう）
    const val NAROU_INC_TITLE = "narou_inc_title"
    const val NAROU_INC_MAEGAKI = "narou_inc_maegaki"
    const val NAROU_INC_ATOGAKI = "narou_inc_atogaki"

    // サイト別: 同上（ハーメルン）
    const val HAMELN_INC_TITLE = "hameln_inc_title"
    const val HAMELN_INC_MAEGAKI = "hameln_inc_maegaki"
    const val HAMELN_INC_ATOGAKI = "hameln_inc_atogaki"

    // ---- MainActivity が保存する表示状態と履歴 ----
    const val STATE_VERTICAL = "state_vertical" // 縦書きON/OFF
    const val STATE_FONT_SIZE = "state_font_size" // 文字サイズ(px)
    const val STATE_READER = "state_reader" // 本文だけモード
    const val STATE_FULLSCREEN = "state_fullscreen" // 全画面
    const val LAST_URL = "last_url" // 最後に表示していたページ
    // 読書位置: キーは POS_PREFIX + URL のハッシュ値、値は「URL\n位置文字列」。
    // 位置文字列はページ分割方式では "P<ページ番号>"、スクロール方式では
    // "S<割合(0..1)>"（TateYomiJs の __tateyomiGetPos が返す形式）。
    const val POS_PREFIX = "pos_"
    const val HINT_FULLSCREEN_BACK = "hint_fullscreen_back" // 全画面の終了方法トースト表示済みか
    const val HINT_SPEECH_STOP = "hint_speech_stop" // 読み上げ停止方法（長押し）トースト表示済みか
    // 小説閲覧履歴: JSON配列文字列（要素は HistoryStore.Entry）。作品ごとに1件、
    // 新しい順、最大200件。壊れていたら空として扱う（HistoryStore 参照）。
    const val HISTORY_JSON = "history_json"
    // バックアップのインポート直後であることを示す一時フラグ（boolean）。
    // インポート成功後に立て、MainActivity が復元内容へ画面を同期して
    // 消費する（消す）までの間、古い画面状態による上書きを止める。
    // バックアップファイル自体には含めない（Backup.encode で除外し、
    // decode でも復元対象から外す）。
    const val BACKUP_RESTORE_PENDING = "backup_restore_pending"
}
