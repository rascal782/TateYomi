package jp.muse.tateyomi

/**
 * VOICEVOX 音声モデル（.vvm）のカタログ。
 *
 * .vvm は1ファイルに複数キャラクター・複数スタイルが同梱されているため、
 * 一覧はファイル単位の行にし、含まれるキャラ／スタイルを列挙する
 * （田中の決定）。対応表とサイズは公式 voicevox_vvm リリース 0.17.1
 * （VOICEVOX CORE 0.17.1 対応）から取得したもの。ソング用 s0.vvm は
 * 読み上げに不要なので含めない。
 */
object VoicevoxCatalog {
    /** キャラクター／スタイル1件。[styleId] は合成時に渡すスタイルID。 */
    data class Style(val speaker: String, val styleName: String, val styleId: Int) {
        val label: String get() = "$speaker（$styleName）"
    }

    /** .vvm ファイル1件。[sizeMb] はダウンロードサイズの目安。 */
    data class ModelFile(val fileName: String, val sizeMb: Double, val styles: List<Style>) {
        /** 行の見出し用: 含まれるキャラクター名（重複なし）。 */
        val speakers: List<String> get() = styles.map { it.speaker }.distinct()
        val downloadUrl: String get() = MODEL_BASE_URL + fileName
    }

    const val MODEL_BASE_URL =
        "https://github.com/VOICEVOX/voicevox_vvm/releases/download/0.17.1/"

    /** OpenJTalk 辞書（公式 Downloader と同じ取得元・バージョン）。 */
    const val DICT_URL =
        "https://github.com/r9y9/open_jtalk/releases/download/v1.11.1/open_jtalk_dic_utf_8-1.11.tar.gz"
    const val DICT_DIR_NAME = "open_jtalk_dic_utf_8-1.11"
    const val DICT_DOWNLOAD_MB = 24 // tar.gz のサイズ目安（展開後は約100MB）

    /** 利用規約の確認先。 */
    const val TERMS_URL = "https://github.com/VOICEVOX/voicevox_vvm#readme"

    val files: List<ModelFile> = listOf(
        ModelFile("0.vvm", 56.6, listOf(Style("四国めたん", "ノーマル", 2), Style("四国めたん", "あまあま", 0), Style("四国めたん", "ツンツン", 6), Style("四国めたん", "セクシー", 4), Style("ずんだもん", "ノーマル", 3), Style("ずんだもん", "あまあま", 1), Style("ずんだもん", "ツンツン", 7), Style("ずんだもん", "セクシー", 5), Style("春日部つむぎ", "ノーマル", 8), Style("雨晴はう", "ノーマル", 10))),
        ModelFile("1.vvm", 57.8, listOf(Style("冥鳴ひまり", "ノーマル", 14))),
        ModelFile("2.vvm", 56.6, listOf(Style("九州そら", "ノーマル", 16), Style("九州そら", "あまあま", 15), Style("九州そら", "ツンツン", 18), Style("九州そら", "セクシー", 17))),
        ModelFile("3.vvm", 60.4, listOf(Style("波音リツ", "ノーマル", 9), Style("波音リツ", "クイーン", 65), Style("中国うさぎ", "ノーマル", 61), Style("中国うさぎ", "おどろき", 62), Style("中国うさぎ", "こわがり", 63), Style("中国うさぎ", "へろへろ", 64))),
        ModelFile("4.vvm", 56.6, listOf(Style("玄野武宏", "ノーマル", 11), Style("剣崎雌雄", "ノーマル", 21))),
        ModelFile("5.vvm", 54.9, listOf(Style("四国めたん", "ささやき", 36), Style("四国めたん", "ヒソヒソ", 37), Style("ずんだもん", "ささやき", 22), Style("ずんだもん", "ヒソヒソ", 38), Style("九州そら", "ささやき", 19))),
        ModelFile("6.vvm", 56.6, listOf(Style("No.7", "ノーマル", 29), Style("No.7", "アナウンス", 30), Style("No.7", "読み聞かせ", 31))),
        ModelFile("7.vvm", 55.6, listOf(Style("後鬼", "人間ver.", 27), Style("後鬼", "ぬいぐるみver.", 28))),
        ModelFile("8.vvm", 56.6, listOf(Style("WhiteCUL", "ノーマル", 23), Style("WhiteCUL", "たのしい", 24), Style("WhiteCUL", "かなしい", 25), Style("WhiteCUL", "びえーん", 26))),
        ModelFile("9.vvm", 55.6, listOf(Style("白上虎太郎", "ふつう", 12), Style("白上虎太郎", "わーい", 32), Style("白上虎太郎", "びくびく", 33), Style("白上虎太郎", "おこ", 34), Style("白上虎太郎", "びえーん", 35))),
        ModelFile("10.vvm", 55.6, listOf(Style("玄野武宏", "喜び", 39), Style("玄野武宏", "ツンギレ", 40), Style("玄野武宏", "悲しみ", 41), Style("ちび式じい", "ノーマル", 42))),
        ModelFile("11.vvm", 58.8, listOf(Style("櫻歌ミコ", "ノーマル", 43), Style("櫻歌ミコ", "第二形態", 44), Style("櫻歌ミコ", "ロリ", 45), Style("ナースロボ＿タイプＴ", "ノーマル", 47), Style("ナースロボ＿タイプＴ", "楽々", 48), Style("ナースロボ＿タイプＴ", "恐怖", 49), Style("ナースロボ＿タイプＴ", "内緒話", 50))),
        ModelFile("12.vvm", 56.6, listOf(Style("†聖騎士 紅桜†", "ノーマル", 51), Style("雀松朱司", "ノーマル", 52), Style("麒ヶ島宗麟", "ノーマル", 53))),
        ModelFile("13.vvm", 58.8, listOf(Style("春歌ナナ", "ノーマル", 54), Style("猫使アル", "ノーマル", 55), Style("猫使アル", "おちつき", 56), Style("猫使アル", "うきうき", 57), Style("猫使ビィ", "ノーマル", 58), Style("猫使ビィ", "おちつき", 59), Style("猫使ビィ", "人見知り", 60))),
        ModelFile("14.vvm", 63.2, listOf(Style("栗田まろん", "ノーマル", 67), Style("あいえるたん", "ノーマル", 68), Style("満別花丸", "ノーマル", 69), Style("満別花丸", "元気", 70), Style("満別花丸", "ささやき", 71), Style("満別花丸", "ぶりっ子", 72), Style("満別花丸", "ボーイ", 73), Style("琴詠ニア", "ノーマル", 74))),
        ModelFile("15.vvm", 64.1, listOf(Style("ずんだもん", "ヘロヘロ", 75), Style("ずんだもん", "なみだめ", 76), Style("青山龍星", "ノーマル", 13), Style("青山龍星", "熱血", 81), Style("青山龍星", "不機嫌", 82), Style("青山龍星", "喜び", 83), Style("青山龍星", "しっとり", 84), Style("青山龍星", "かなしみ", 85), Style("青山龍星", "囁き", 86), Style("もち子さん", "ノーマル", 20), Style("もち子さん", "セクシー／あん子", 66), Style("もち子さん", "泣き", 77), Style("もち子さん", "怒り", 78), Style("もち子さん", "喜び", 79), Style("もち子さん", "のんびり", 80), Style("小夜/SAYO", "ノーマル", 46))),
        ModelFile("16.vvm", 56.6, listOf(Style("後鬼", "人間（怒り）ver.", 87), Style("後鬼", "鬼ver.", 88))),
        ModelFile("17.vvm", 56.6, listOf(Style("Voidoll", "ノーマル", 89))),
        ModelFile("18.vvm", 59.6, listOf(Style("ぞん子", "ノーマル", 90), Style("ぞん子", "低血圧", 91), Style("ぞん子", "覚醒", 92), Style("ぞん子", "実況風", 93), Style("中部つるぎ", "ノーマル", 94), Style("中部つるぎ", "怒り", 95), Style("中部つるぎ", "ヒソヒソ", 96), Style("中部つるぎ", "おどおど", 97), Style("中部つるぎ", "絶望と敗北", 98))),
        ModelFile("19.vvm", 57.2, listOf(Style("離途", "ノーマル", 99), Style("離途", "シリアス", 101), Style("黒沢冴白", "ノーマル", 100))),
        ModelFile("20.vvm", 57.7, listOf(Style("ユーレイちゃん", "ノーマル", 102), Style("ユーレイちゃん", "甘々", 103), Style("ユーレイちゃん", "哀しみ", 104), Style("ユーレイちゃん", "ささやき", 105), Style("ユーレイちゃん", "ツクモちゃん", 106))),
        ModelFile("21.vvm", 60.3, listOf(Style("猫使アル", "つよつよ", 110), Style("猫使アル", "へろへろ", 111), Style("猫使ビィ", "つよつよ", 112), Style("東北ずん子", "ノーマル", 107), Style("東北きりたん", "ノーマル", 108), Style("東北イタコ", "ノーマル", 109))),
        ModelFile("22.vvm", 60.5, listOf(Style("あんこもん", "ノーマル", 113), Style("あんこもん", "つよつよ", 114), Style("あんこもん", "よわよわ", 115), Style("あんこもん", "けだるげ", 116))),
        ModelFile("23.vvm", 57.2, listOf(Style("あんこもん", "ささやき", 117))),
        ModelFile("24.vvm", 57.2, listOf(Style("夜語トバリ", "ノーマル", 118), Style("夜語トバリ", "明るい", 119), Style("夜語トバリ", "哀しみ", 120), Style("夜語トバリ", "呆れ", 121), Style("暁記ミタマ", "ノーマル", 122), Style("暁記ミタマ", "怒り", 123), Style("暁記ミタマ", "哀しみ", 124), Style("暁記ミタマ", "ささやき", 125), Style("里石ユカ", "つぼみ", 126))),
        ModelFile("25.vvm", 57.2, listOf(Style("ブイブイ・コバコ", "ノーマル", 127))),
        ModelFile("n0.vvm", 71.7, listOf(Style("女声1", "ノーマル", 10005), Style("女声2", "ノーマル", 10007), Style("女声3", "ノーマル", 10004), Style("女声4", "ノーマル", 10003), Style("女声5", "ノーマル", 10008), Style("女声6", "ノーマル", 10006), Style("男声1", "ノーマル", 10001), Style("男声2", "ノーマル", 10000), Style("男声3", "ノーマル", 10002))),
    )

    fun fileByName(fileName: String?): ModelFile? =
        files.firstOrNull { it.fileName == fileName }
}
