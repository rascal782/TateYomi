
ほぼMuseに任せて書いたものなのでコードは流し読みでしか確認してません。使う場合は自己責任で、お願いします。
基本自分用縦読みブラウザです。ハーメルン中心なのでそっちのほうがバグが少ないです。
# 縦読み TateYomi (Android)

インターネットの小説サイトを、広告はそのまま表示しながら、本文を縦書きで読むためのシンプルな WebView アプリです。

## 仕様（大事な設計判断）
- 広告ブロックはしません。`shouldInterceptRequest` での広告除去、本文だけ抽出して広告を捨てる処理は入れていません。サイトが配信するページをそのまま WebView で表示します。
- 縦書きは、ページ読み込み後に JavaScript / CSS (`writing-mode: vertical-rl`) を本文らしい要素にだけ適用します。
  - 優先候補: `#novel_honbun`（小説家になろう系）、`.p-novel__body` など、article / main
  - 見つからなければ、段落が多い要素（広告っぽい id/class の要素は候補から除外）を選びます
  - 広告要素（iframe / ins / ad を含む要素）は非表示にしません
- 縦書き ON/OFF、文字サイズ A- / A+、戻る / 進む / 再読み込み、URL 直接入力に対応

## 動かし方
1. Android Studio (Ladybug 以降推奨) でこのフォルダ `TateYomi` を開く
2. Gradle Sync が終わるのを待つ（初回は Android SDK / 依存のダウンロードがあります）
3. 実機を USB デバッグでつなぐか、エミュレータを選んで Run ▶
4. APK だけ作る場合: Build > Build App Bundle(s) / APK(s) > Build APK(s)
   - 出力先: `app/build/outputs/apk/debug/app-debug.apk`

コマンドラインの場合（Android SDK と JDK 17 がある環境）:
```
./gradlew assembleDebug
```
※このプロジェクトには gradle-wrapper.jar は含まれていません。Android Studio が自動生成します。コマンドラインで使う場合は `gradle wrapper --gradle-version 8.7` を一度実行してください。

## 既知の限界
- サイトごとに本文要素の構造が違うため、縦書きが全体にかかったり、崩れるサイトがあります。その場合は TateYomiJs.kt の selectors にそのサイトの本文セレクタを追加してください。
- 縦書き CSS は横スクロールになります。ページ送り式（スナップ）UI は次のステップで追加できます。
- ログインが必要なサイトは WebView の Cookie / domStorage を有効にしてあるので通常通りログインできますが、外部アプリへの遷移が必要な認証は動かない場合があります。

## 次に足せるもの
- サイト別セレクタ設定画面、しおり / 履歴、ページ送り、背景色・フォント変更、縦書き時のルビ最適化
