package jp.muse.tateyomi

import android.content.SharedPreferences
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/**
 * 小説閲覧履歴の保存と読み出し。
 *
 * 作品ごとに1件へまとめ、同じ作品を再び読んだら最新の話で更新して
 * 先頭へ移す。保存先は SharedPreferences の [Prefs.HISTORY_JSON]
 * （JSON配列文字列）で、新しい順に最大 [MAX_ENTRIES] 件まで。
 * データが壊れていたら空の履歴として扱い、クラッシュしない。
 */
object HistoryStore {

    const val MAX_ENTRIES = 200

    /** 履歴1件。[key] は作品の識別子（URLから作る）。 */
    data class Entry(
        val key: String,
        val site: String,
        val work: String,
        val episode: String,
        val url: String,
        val timeMs: Long
    )

    /** 新しい順の履歴一覧。壊れたデータは空として返す。 */
    fun load(prefs: SharedPreferences): List<Entry> {
        val raw = prefs.getString(Prefs.HISTORY_JSON, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<Entry>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val url = o.optString("url")
                if (url.isEmpty()) continue
                list.add(
                    Entry(
                        key = o.optString("key").ifEmpty { url },
                        site = o.optString("site"),
                        work = o.optString("work"),
                        episode = o.optString("episode"),
                        url = url,
                        timeMs = o.optLong("time", 0L)
                    )
                )
            }
            list
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** [entry] を記録する。同じ作品の既存分は置き換えて先頭へ移す。 */
    fun record(prefs: SharedPreferences, entry: Entry) {
        val list = load(prefs).filter { it.key != entry.key }.toMutableList()
        list.add(0, entry)
        save(prefs, list.take(MAX_ENTRIES))
    }

    /** [key] の作品を履歴から消す。 */
    fun remove(prefs: SharedPreferences, key: String) {
        save(prefs, load(prefs).filter { it.key != key })
    }

    /** 履歴をすべて消す。 */
    fun clear(prefs: SharedPreferences) {
        prefs.edit().remove(Prefs.HISTORY_JSON).apply()
    }

    private fun save(prefs: SharedPreferences, list: List<Entry>) {
        val arr = JSONArray()
        for (e in list) {
            arr.put(
                JSONObject()
                    .put("key", e.key)
                    .put("site", e.site)
                    .put("work", e.work)
                    .put("episode", e.episode)
                    .put("url", e.url)
                    .put("time", e.timeMs)
            )
        }
        prefs.edit().putString(Prefs.HISTORY_JSON, arr.toString()).apply()
    }

    // ================================================================
    // URLからのサイト名・作品識別・話番号
    // ================================================================

    /** ドメインからサイト名を判定する。知らないサイトはホスト名そのまま。 */
    fun siteName(url: String): String {
        val host = Uri.parse(url).host?.lowercase() ?: return ""
        return when {
            host.contains("syosetu.org") -> "ハーメルン"
            host == "yomou.syosetu.com" -> "小説を読もう！"
            host.endsWith("syosetu.com") -> "小説家になろう"
            host.endsWith("mitemin.net") -> "みてみん"
            else -> host
        }
    }

    /**
     * 作品の識別子と話番号を URL から取り出す。
     * - ハーメルン: /novel/<作品ID>/<話番号>(.html) → "hameln:<作品ID>"
     * - なろう系: /n<コード>/<話番号> → "narou:<コード>"（話番号なしは短編）
     * - それ以外: クエリ・フラグメントを除いた URL そのもの（URL単位）
     * 話番号が取れない場合は null。
     */
    fun workKeyAndEpisode(url: String): Pair<String, Int?> {
        val uri = Uri.parse(url)
        val host = uri.host?.lowercase() ?: ""
        val path = uri.path ?: ""
        if (host.contains("syosetu.org")) {
            val m = Regex("""/novel/(\d+)/(\d+)(?:\.html)?/?$""").find(path)
            if (m != null) return "hameln:${m.groupValues[1]}" to m.groupValues[2].toIntOrNull()
        }
        if (host.endsWith("syosetu.com")) {
            val m = Regex("""^/(n[a-z0-9]+)(?:/(\d+))?/?$""").find(path)
            if (m != null) {
                return "narou:${m.groupValues[1]}" to m.groupValues[2].toIntOrNull()
            }
        }
        val base = url.substringBefore('?').substringBefore('#')
        return base to null
    }

    /**
     * 2つの URL が同じページを指すか。履歴記録の評価中に別ページへ
     * 遷移した場合に、遷移先のタイトルを遷移元の URL で記録しない
     * ための照合に使う。スキーム・クエリ・フラグメント・末尾スラッシュ
     * の違いは同一ページとみなす（リダイレクトで http→https になる
     * 場合など）。遷移先のページは、その表示完了時に改めて記録される。
     */
    fun samePage(a: String, b: String): Boolean {
        fun norm(u: String): String {
            val uri = Uri.parse(u)
            val host = uri.host?.lowercase() ?: return u.substringBefore('?').substringBefore('#')
            val path = (uri.path ?: "").trimEnd('/')
            return "$host$path"
        }
        return norm(a) == norm(b)
    }
}
