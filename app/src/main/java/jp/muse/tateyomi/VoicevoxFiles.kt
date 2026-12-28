package jp.muse.tateyomi

import android.content.Context
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/**
 * VOICEVOX のダウンロード物（OpenJTalk 辞書と音声モデル .vvm）の置き場所と取得。
 *
 * どちらもアプリ内部ストレージに置く。ダウンロードは一時ファイル
 * （.part）に書いてから名前を変えるので、途中で失敗・中断しても
 * 壊れたファイルが完成品として残ることはない。
 */
object VoicevoxFiles {
    private fun rootDir(context: Context): File =
        File(context.filesDir, "voicevox").apply { mkdirs() }

    /** OpenJTalk 辞書ディレクトリ（展開先）。 */
    fun dictDir(context: Context): File = File(rootDir(context), VoicevoxCatalog.DICT_DIR_NAME)

    /** 辞書が使える状態か（代表ファイルの存在と中身で判定）。 */
    fun isDictReady(context: Context): Boolean {
        val dir = dictDir(context)
        val sys = File(dir, "sys.dic")
        val matrix = File(dir, "matrix.bin")
        return sys.isFile && sys.length() > 0 && matrix.isFile && matrix.length() > 0
    }

    /**
     * ダウンロード中にプロセスが殺されて残った一時ファイルを消す。
     * ダウンロードが動いていないときにだけ呼ぶこと。
     */
    fun cleanupStaleParts(context: Context) {
        val root = rootDir(context)
        File(root, "dict.tar.gz.part").delete()
        File(root, "dict.tar.gz").delete()
        File(root, "dict-staging").deleteRecursively()
        File(root, "models").listFiles()?.forEach { file ->
            if (file.name.endsWith(".part")) file.delete()
        }
    }

    /** 音声モデルの保存先ファイル。 */
    fun modelFile(context: Context, fileName: String): File =
        File(File(rootDir(context), "models").apply { mkdirs() }, fileName)

    fun isModelDownloaded(context: Context, fileName: String): Boolean {
        val f = modelFile(context, fileName)
        // 途中ファイルは .part なので、ここにあるものは完成品。
        // 念のため極端に小さいものは未ダウンロード扱いにする。
        return f.isFile && f.length() > 1024 * 1024
    }

    fun deleteModel(context: Context, fileName: String) {
        modelFile(context, fileName).delete()
        File(modelFile(context, fileName).path + ".part").delete()
    }

    fun deleteDict(context: Context) {
        dictDir(context).deleteRecursively()
    }

    /**
     * [url] を [dest] へダウンロードする。[onProgress] は 0..100
     * （総量不明時は -1）。失敗時は例外を投げ、一時ファイルは消す。
     * バックグラウンドスレッドから呼ぶこと。
     */
    fun download(url: String, dest: File, onProgress: (Int) -> Unit) {
        val part = File(dest.path + ".part")
        part.parentFile?.mkdirs()
        var connection: HttpURLConnection? = null
        try {
            connection = openFollowingRedirects(url)
            val total = connection.contentLengthLong
            BufferedInputStream(connection.inputStream).use { input ->
                FileOutputStream(part).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    var lastPercent = -1
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        done += read
                        val percent = if (total > 0) (done * 100 / total).toInt() else -1
                        if (percent != lastPercent) {
                            lastPercent = percent
                            onProgress(percent)
                        }
                    }
                }
            }
            if (total > 0 && part.length() != total) {
                throw IllegalStateException("ダウンロードが途中で切れました")
            }
            if (!part.renameTo(dest)) {
                try {
                    part.copyTo(dest, overwrite = true)
                } catch (e: Exception) {
                    // 書きかけの完成品を残さない（済み扱いになってしまう）。
                    dest.delete()
                    throw e
                }
                part.delete()
            }
        } catch (e: Exception) {
            part.delete()
            throw e
        } finally {
            connection?.disconnect()
        }
    }

    /**
     * OpenJTalk 辞書（tar.gz）をダウンロードして展開する。
     * 展開は一時ディレクトリに行い、全部終わってから本番へ移す。
     * バックグラウンドスレッドから呼ぶこと。
     */
    fun downloadDict(context: Context, onProgress: (Int) -> Unit) {
        val archive = File(rootDir(context), "dict.tar.gz")
        val staging = File(rootDir(context), "dict-staging")
        download(VoicevoxCatalog.DICT_URL, archive, onProgress)
        try {
            staging.deleteRecursively()
            staging.mkdirs()
            extractTarGz(archive, staging)
            val extracted = File(staging, VoicevoxCatalog.DICT_DIR_NAME)
            if (!File(extracted, "sys.dic").isFile ||
                !File(extracted, "matrix.bin").isFile
            ) {
                throw IllegalStateException("辞書の展開に失敗しました")
            }
            deleteDict(context)
            if (!extracted.renameTo(dictDir(context))) {
                try {
                    extracted.copyRecursively(dictDir(context), overwrite = true)
                } catch (e: Exception) {
                    // 中途半端な辞書を「ダウンロード済み」として残さない。
                    deleteDict(context)
                    throw e
                }
            }
        } finally {
            // 展開に失敗しても中途半端な辞書（最大約100MB）を残さない。
            staging.deleteRecursively()
            archive.delete()
        }
    }

    private fun openFollowingRedirects(url: String): HttpURLConnection {
        var current = url
        repeat(5) {
            val connection = URL(current).openConnection() as HttpURLConnection
            connection.connectTimeout = 30_000
            connection.readTimeout = 60_000
            connection.instanceFollowRedirects = false
            val code = connection.responseCode
            if (code in 300..399) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                if (location.isNullOrEmpty()) {
                    throw IllegalStateException("ダウンロード先が見つかりませんでした")
                }
                // Location が相対URLのこともあるため、現在のURL基準で解決する。
                current = URL(URL(current), location).toString()
            } else if (code == HttpURLConnection.HTTP_OK) {
                return connection
            } else {
                connection.disconnect()
                throw IllegalStateException("ダウンロードに失敗しました（HTTP $code）")
            }
        }
        throw IllegalStateException("ダウンロードに失敗しました")
    }

    /** tar.gz の展開（辞書アーカイブ用に必要な範囲だけの最小実装）。 */
    private fun extractTarGz(archive: File, destDir: File) {
        GZIPInputStream(BufferedInputStream(archive.inputStream())).use { input ->
            val header = ByteArray(512)
            while (true) {
                if (!readFully(input, header)) break
                if (header.all { it == 0.toByte() }) break // 終端ブロック
                val name = header.copyOfRange(0, 100).toString(Charsets.UTF_8)
                    .trimEnd('\u0000', ' ')
                val sizeText = header.copyOfRange(124, 136).toString(Charsets.UTF_8)
                    .trim('\u0000', ' ')
                val size = sizeText.toLongOrNull(8) ?: 0L
                val type = header[156].toInt().toChar()
                // パストラバーサル防止: 展開先の外には書かない。
                // 区切り文字まで含めて比べないと、"dict-staging-evil" の
                // ような同名接頭辞の兄弟ディレクトリを許してしまう。
                val outFile = File(destDir, name)
                val destPath = destDir.canonicalPath
                if (outFile.canonicalPath != destPath &&
                    !outFile.canonicalPath.startsWith(destPath + File.separator)
                ) {
                    skipFully(input, padded(size))
                    continue
                }
                when (type) {
                    '5' -> { // ディレクトリ
                        outFile.mkdirs()
                        skipFully(input, padded(size))
                    }
                    '0', '\u0000' -> { // 通常ファイル
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { output ->
                            var remaining = size
                            val buffer = ByteArray(64 * 1024)
                            while (remaining > 0) {
                                val read = input.read(
                                    buffer, 0, minOf(buffer.size.toLong(), remaining).toInt()
                                )
                                if (read < 0) {
                                    // 途中までを成功扱いにしない。
                                    throw IllegalStateException("辞書の展開に失敗しました")
                                }
                                output.write(buffer, 0, read)
                                remaining -= read
                            }
                        }
                        skipFully(input, padded(size) - size)
                    }
                    else -> skipFully(input, padded(size))
                }
            }
            // gzip の CRC 検証まで行うため、最後まで読み切る。
            val drain = ByteArray(8192)
            while (input.read(drain) >= 0) {
                // 読み捨てるだけ
            }
        }
    }

    private fun padded(size: Long): Long = ((size + 511) / 512) * 512

    private fun readFully(input: InputStream, buffer: ByteArray): Boolean {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read < 0) {
                if (offset == 0) return false
                // ヘッダが途中で切れている。
                throw IllegalStateException("辞書の展開に失敗しました")
            }
            offset += read
        }
        return true
    }

    private fun skipFully(input: InputStream, count: Long) {
        var remaining = count
        val buffer = ByteArray(8192)
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read < 0) throw IllegalStateException("辞書の展開に失敗しました")
            remaining -= read
        }
    }
}
