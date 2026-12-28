package jp.muse.tateyomi

/** URL欄に入力された文字列を、WebView で開けるURLへ整えるユーティリティ。 */
object UrlUtils {
    /** "example.com/x" -> "https://example.com/x", full URLs are kept as-is. */
    fun normalize(input: String): String {
        val t = input.trim()
        if (t.isEmpty()) return "https://example.com/"
        if (t.startsWith("http://") || t.startsWith("https://")) return t
        return "https://" + t
    }
}
