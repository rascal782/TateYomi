package jp.muse.tateyomi

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 設定・閲覧履歴・読書位置のバックアップ（エクスポート／インポート）。
 *
 * 保存先は SharedPreferences（[Prefs.FILE_NAME]）の全エントリで、読書位置
 * （pos_*）・閲覧履歴（history_json）・最後に開いていたページ（last_url）を
 * 含む。VOICEVOX の辞書・音声モデル（ファイル）自体は含まない。選択中の
 * 声のキー（vv_model_file 等）は設定として含まれるが、モデル未ダウンロード
 * の状態で読み上げを開始しても VoicevoxReadAloud が辞書・モデルの有無を
 * 確認してエラーメッセージを出すだけなので壊れない。
 *
 * ファイル形式（JSON）:
 * ```
 * {
 *   "app": "TateYomi",
 *   "format": 1,
 *   "exported_at": "2026-12-19T08:40:00+09:00",
 *   "prefs": {
 *     "<キー>": {"t": "boolean"|"int"|"long"|"float"|"string"|"stringset", "v": <値>},
 *     ...
 *   }
 * }
 * ```
 * 型タグ付きで保存するのは、SharedPreferences の型（特に int と long、
 * string と stringset）を復元時に取り違えないため。
 *
 * インポートは [decode] で全体をパース・検証し終えるまで既存の設定に
 * 一切触らない。壊れたファイル・別アプリのJSON・型不一致は例外にして
 * 呼び出し側でエラー表示し、設定は無変更のままにする。既知キー
 * （[Prefs] の定数と pos_*）は、アプリが読む型と一致しないものを拒否する
 * （型の違う値を保存すると、読み取り側の getInt 等が ClassCastException
 * で落ちて起動できなくなるため）。未知キーは前方互換のため許可する。
 *
 * インポート直後フラグ（[Prefs.BACKUP_RESTORE_PENDING]）はバックアップの
 * 中身ではないので、書き出しでは除外し、読み込みでも復元対象から外す。
 * フラグは [apply] の後に呼び出し側が別途立てる。
 */
object Backup {

    /** バックアップファイルの形式バージョン。 */
    const val FORMAT_VERSION = 1

    /** インポートで受け付けるファイルサイズの上限（10MB）。 */
    const val MAX_IMPORT_BYTES = 10 * 1024 * 1024

    /** 受け付けるエントリ数の上限（異常なファイルの歯止め）。 */
    private const val MAX_ENTRIES = 10000

    /**
     * 既知キーと、アプリが読み書きする型。手編集・破損したバックアップで
     * 型の違う値（例: state_font_size が文字列）を復元すると、読み取り側の
     * getInt / getBoolean / getString が ClassCastException で落ち、設定画面
     * にも行けず直せなくなるため、[decode] で不一致を拒否する。
     * キーを追加したらここにも足すこと（pos_* は文字列必須で別扱い）。
     */
    private val KNOWN_TYPES: Map<String, String> = mapOf(
        // boolean
        Prefs.PAGE_MODE to "boolean",
        Prefs.MENU_SIDEBAR to "boolean",
        Prefs.MENU_SIDE to "string",
        Prefs.MENU_TILES to "string",
        Prefs.MENU_HIDDEN to "string",
        Prefs.VOLUME_KEYS to "boolean",
        Prefs.FLIP_ANIM to "boolean",
        Prefs.SWIPE_RIGHT_NEXT to "boolean",
        Prefs.TTS_AUTO_NEXT to "boolean",
        Prefs.TTS_FOLLOW to "boolean",
        Prefs.VV_TERMS_AGREED to "boolean",
        Prefs.NAROU_INC_TITLE to "boolean",
        Prefs.NAROU_INC_MAEGAKI to "boolean",
        Prefs.NAROU_INC_ATOGAKI to "boolean",
        Prefs.HAMELN_INC_TITLE to "boolean",
        Prefs.HAMELN_INC_MAEGAKI to "boolean",
        Prefs.HAMELN_INC_ATOGAKI to "boolean",
        Prefs.STATE_VERTICAL to "boolean",
        Prefs.STATE_READER to "boolean",
        Prefs.STATE_FULLSCREEN to "boolean",
        Prefs.HINT_FULLSCREEN_BACK to "boolean",
        Prefs.HINT_SPEECH_STOP to "boolean",
        Prefs.BACKUP_RESTORE_PENDING to "boolean",
        // int
        Prefs.FLIP_SENSITIVITY to "int",
        Prefs.FLIP_COMMIT_THRESHOLD to "int",
        Prefs.FLIP_TILT to "int",
        Prefs.FLIP_SHADOW to "int",
        Prefs.FLIP_DURATION_MS to "int",
        Prefs.BG_COLOR to "string",
        Prefs.FONT_FAMILY to "string",
        Prefs.LETTER_SPACING to "int",
        Prefs.LINE_HEIGHT to "int",
        Prefs.MARGIN_TOP to "int",
        Prefs.MARGIN_RIGHT to "int",
        Prefs.MARGIN_BOTTOM to "int",
        Prefs.MARGIN_LEFT to "int",
        Prefs.TTS_RATE to "int",
        Prefs.VV_STYLE_ID to "int",
        Prefs.STATE_FONT_SIZE to "int",
        // string
        Prefs.TTS_ENGINE to "string",
        Prefs.VV_MODEL_FILE to "string",
        Prefs.VV_STYLE_LABEL to "string",
        Prefs.LAST_URL to "string",
        Prefs.HISTORY_JSON to "string"
    )

    /** 検証済みバックアップの中身。 */
    class Decoded(
        /** 復元するキーと値（Boolean / Int / Long / Float / String / Set<String>）。 */
        val entries: Map<String, Any>,
        /** 書き出し日時（ファイルにあれば表示用文字列、無ければ null）。 */
        val exportedAt: String?,
        /** 閲覧履歴の件数（history_json の要素数、無ければ0）。 */
        val historyCount: Int,
        /** 読書位置の件数（pos_* キーの数）。 */
        val positionCount: Int
    )

    /** バックアップとして受け付けられないファイル。メッセージはそのまま表示できる日本語。 */
    class InvalidBackupException(message: String) : Exception(message)

    /**
     * 現在の設定全件をバックアップJSON文字列にする。
     * SharedPreferences に入りうる型は boolean / int / long / float /
     * string / stringset の6種で、全てに対応する。
     */
    fun encode(prefs: SharedPreferences): String {
        val entries = JSONObject()
        // キー順を揃えて、ファイルを見比べやすくする。
        for ((key, value) in prefs.all.toSortedMap()) {
            // インポート直後フラグは一時的な目印で、バックアップの中身ではない。
            if (key == Prefs.BACKUP_RESTORE_PENDING) continue
            val entry = when (value) {
                is Boolean -> JSONObject().put("t", "boolean").put("v", value)
                is Int -> JSONObject().put("t", "int").put("v", value)
                is Long -> JSONObject().put("t", "long").put("v", value)
                is Float -> JSONObject().put("t", "float").put("v", value.toDouble())
                is String -> JSONObject().put("t", "string").put("v", value)
                is Set<*> -> {
                    val arr = JSONArray()
                    for (item in value) arr.put(item.toString())
                    JSONObject().put("t", "stringset").put("v", arr)
                }
                // 想定外の型・null は書き出さない（復元できないものを混ぜない）。
                else -> continue
            }
            entries.put(key, entry)
        }
        val exportedAt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(Date())
        return JSONObject()
            .put("app", "TateYomi")
            .put("format", FORMAT_VERSION)
            .put("exported_at", exportedAt)
            .put("prefs", entries)
            .toString(2)
    }

    /**
     * バックアップJSONを完全にパース・検証する。問題があれば
     * [InvalidBackupException] を投げ、呼び出し側は設定に触らないこと。
     */
    fun decode(json: String): Decoded {
        val root = try {
            JSONObject(json)
        } catch (e: Exception) {
            throw InvalidBackupException("JSONとして読み取れませんでした")
        }
        if (root.optString("app") != "TateYomi") {
            throw InvalidBackupException("TateYomiのバックアップファイルではありません")
        }
        val format = root.opt("format")
        if (format !is Number || format.toDouble() != FORMAT_VERSION.toDouble()) {
            throw InvalidBackupException("対応していないバックアップ形式です")
        }
        val prefsObj = root.optJSONObject("prefs")
            ?: throw InvalidBackupException("設定データが含まれていません")
        if (prefsObj.length() > MAX_ENTRIES) {
            throw InvalidBackupException("設定データが多すぎます")
        }

        val entries = LinkedHashMap<String, Any>()
        val keys = prefsObj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key.isEmpty()) throw InvalidBackupException("空のキー名が含まれています")
            val entry = prefsObj.optJSONObject(key)
                ?: throw InvalidBackupException("「$key」の形式が正しくありません")
            val type = entry.optString("t")
            if (!entry.has("v")) {
                throw InvalidBackupException("「$key」に値がありません")
            }
            val v = entry.get("v")
            entries[key] = when (type) {
                "boolean" -> v as? Boolean
                    ?: throw InvalidBackupException("「$key」の型が一致しません")
                "int" -> {
                    val n = integralNumber(v)
                        ?: throw InvalidBackupException("「$key」の型が一致しません")
                    if (n < Int.MIN_VALUE || n > Int.MAX_VALUE) {
                        throw InvalidBackupException("「$key」の値が範囲外です")
                    }
                    n.toInt()
                }
                "long" -> integralNumber(v)
                    ?: throw InvalidBackupException("「$key」の型が一致しません")
                "float" -> {
                    val n = (v as? Number)?.toDouble()
                        ?: throw InvalidBackupException("「$key」の型が一致しません")
                    if (n.isNaN() || n.isInfinite()) {
                        throw InvalidBackupException("「$key」の値が正しくありません")
                    }
                    n.toFloat()
                }
                "string" -> v as? String
                    ?: throw InvalidBackupException("「$key」の型が一致しません")
                "stringset" -> {
                    val arr = v as? JSONArray
                        ?: throw InvalidBackupException("「$key」の型が一致しません")
                    val set = LinkedHashSet<String>()
                    for (i in 0 until arr.length()) {
                        set.add(
                            arr.opt(i) as? String
                                ?: throw InvalidBackupException("「$key」の型が一致しません")
                        )
                    }
                    set
                }
                else -> throw InvalidBackupException("「$key」の型が不明です")
            }
        }

        // 既知キーはアプリが読む型と一致すること、読書位置（pos_*）は
        // 文字列であることを確認する。未知キーは前方互換のため許可する
        // （将来の版が書いたキーを古い版で復元しても壊れないように）。
        for ((key, value) in entries) {
            val expected = KNOWN_TYPES[key]
                ?: if (key.startsWith(Prefs.POS_PREFIX)) "string" else null
                ?: continue
            val matches = when (expected) {
                "boolean" -> value is Boolean
                "int" -> value is Int
                else -> value is String
            }
            if (!matches) {
                throw InvalidBackupException("「$key」の型が一致しません")
            }
        }
        // インポート直後フラグはバックアップの中身ではないので復元しない
        // （型検証だけ済ませて外す。フラグは apply 後に呼び出し側が立てる）。
        entries.remove(Prefs.BACKUP_RESTORE_PENDING)

        // 閲覧履歴は中身もJSON配列として読めることまで確認する
        // （壊れた履歴で今の履歴を上書きしないため）。
        var historyCount = 0
        val history = entries[Prefs.HISTORY_JSON]
        if (history != null) {
            if (history !is String) {
                throw InvalidBackupException("閲覧履歴の形式が正しくありません")
            }
            historyCount = try {
                JSONArray(history).length()
            } catch (e: Exception) {
                throw InvalidBackupException("閲覧履歴の形式が正しくありません")
            }
        }
        val positionCount = entries.keys.count { it.startsWith(Prefs.POS_PREFIX) }
        val exportedAt = root.optString("exported_at").ifEmpty { null }
        return Decoded(entries, exportedAt, historyCount, positionCount)
    }

    /** 整数として読める数値だけを Long で返す。小数・文字列・真偽値は null。 */
    private fun integralNumber(v: Any?): Long? = when (v) {
        is Int -> v.toLong()
        is Long -> v
        is Double -> if (v % 1.0 == 0.0 && v >= Long.MIN_VALUE.toDouble() &&
            v <= Long.MAX_VALUE.toDouble()
        ) v.toLong() else null
        else -> null
    }

    /**
     * 検証済みバックアップで設定を置き換える（全消し→全件書き込み）。
     * ディスクへの書き込みまで終えてから成否を返す。
     */
    fun apply(prefs: SharedPreferences, decoded: Decoded): Boolean {
        val editor = prefs.edit().clear()
        for ((key, value) in decoded.entries) {
            when (value) {
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is String -> editor.putString(key, value)
                is Set<*> -> {
                    @Suppress("UNCHECKED_CAST")
                    editor.putStringSet(key, value as Set<String>)
                }
            }
        }
        return editor.commit()
    }
}
