package jp.muse.tateyomi

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 小説閲覧履歴の一覧画面。
 *
 * 作品ごとに1行で、サイト名・作品タイトル・読了話・最終閲覧日時を
 * 新しい順に表示する。行をタップすると [EXTRA_URL] にその話の URL を
 * 入れて RESULT_OK で戻り、MainActivity がアプリ内で開く（読書位置
 * 記録により続きから再開できる）。行ごとの削除と全削除もできる。
 */
class HistoryActivity : Activity() {

    companion object {
        const val EXTRA_URL = "history_url"
    }

    private lateinit var listLayout: LinearLayout

    private val prefs by lazy {
        getSharedPreferences(Prefs.FILE_NAME, Context.MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this)
        scroll.setBackgroundColor(Color.parseColor("#FFFBFE"))
        listLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        scroll.addView(listLayout)
        setContentView(scroll)
        rebuild()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun textView(text: String, sizeSp: Float, color: String, bold: Boolean = false) =
        TextView(this).apply {
            this.text = text
            textSize = sizeSp
            setTextColor(Color.parseColor(color))
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun rebuild() {
        listLayout.removeAllViews()
        val entries = HistoryStore.load(prefs)

        // 見出し行: タイトルと全削除ボタン
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            textView("閲覧履歴", 20f, "#1C1B1F", bold = true),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        if (entries.isNotEmpty()) {
            header.addView(Button(this).apply {
                text = "すべて削除"
                setOnClickListener { confirmClearAll() }
            })
        }
        listLayout.addView(header)

        if (entries.isEmpty()) {
            listLayout.addView(textView(
                "まだ履歴がありません。\n話ページを開くと、ここに作品ごとに記録されます。",
                15f, "#49454F"
            ).apply { setPadding(0, dp(24), 0, 0) })
            return
        }

        val dateFormat = SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.JAPAN)
        for (entry in entries) {
            listLayout.addView(row(entry, dateFormat))
            listLayout.addView(View(this).apply {
                setBackgroundColor(Color.parseColor("#E7E0EC"))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(1)
                ).apply { topMargin = dp(8); bottomMargin = dp(8) }
            })
        }
    }

    /** 履歴1行: タイトル（太字）＋サイト・読了話・日時、右端に削除ボタン。 */
    private fun row(entry: HistoryStore.Entry, dateFormat: SimpleDateFormat): View {
        val rowLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            setOnClickListener {
                setResult(RESULT_OK, Intent().putExtra(EXTRA_URL, entry.url))
                finish()
            }
        }
        texts.addView(textView(
            entry.work.ifEmpty { entry.url }, 16f, "#1C1B1F", bold = true
        ))
        val sub = listOf(
            entry.site,
            entry.episode,
            if (entry.timeMs > 0) dateFormat.format(Date(entry.timeMs)) else ""
        ).filter { it.isNotEmpty() }.joinToString(" ・ ")
        if (sub.isNotEmpty()) {
            texts.addView(textView(sub, 13f, "#49454F").apply {
                setPadding(0, dp(2), 0, 0)
            })
        }
        rowLayout.addView(
            texts,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        rowLayout.addView(Button(this).apply {
            text = "削除"
            setOnClickListener {
                HistoryStore.remove(prefs, entry.key)
                rebuild()
            }
        })
        return rowLayout
    }

    private fun confirmClearAll() {
        AlertDialog.Builder(this)
            .setTitle("閲覧履歴をすべて削除しますか？")
            .setPositiveButton("削除") { _, _ ->
                HistoryStore.clear(prefs)
                rebuild()
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }
}
