package jp.muse.tateyomi

/**
 * WebView のページへ注入する JavaScript 一式。
 *
 * - [enable]: 縦書きの有効化（本文検出→スタイル適用→追加要素の取り込み→ページャ設置）
 * - [ENTER_READER] / [EXIT_READER]: 本文だけモードの入場／退場
 * - [DISABLE]: 縦書きの無効化（注入したものをすべて元に戻す）
 *
 * JS ↔ Kotlin 間のプロトコル（ページめくりアニメーション用）:
 * - タップ／スワイプでページをめくるとき、JS はブリッジ "TateYomiBridge" の
 *   onPageTurn(dir) を呼ぶ（dir: 1=次へ, -1=前へ）。
 * - Kotlin は window.__tateyomiPageTurnInfo(dir) を呼んで
 *   "移動先|left|top|幅|高さ|innerWidth" という "|" 区切りの文字列を受け取る。
 *   移動先は、スクロール方式ではスクロール量(px)、ページ分割方式では
 *   "P<ページ番号>"（例: "P1"）という形式になる。めくれない場合は空文字列。
 * - スナップショット表示後、Kotlin は window.__tateyomiJumpTo(移動先) を呼んで
 *   実コンテンツ側を移動先へジャンプさせる。
 * - 音量キーでのページ送りは window.__tateyomiTurn(dir) を直接呼ぶ。
 * - 指に追従するドラッグめくり（ページ分割方式＋アニメーションONのみ）では、
 *   JS がドラッグ開始時に onDragFlipStart(dir, 移動先, 元のページ, left, top,
 *   幅, 高さ, innerWidth, 指のY位置0..1) を、移動のたびに
 *   onDragFlipMove(進行度0..1, 指のY位置0..1) を、
 *   指を離したら onDragFlipEnd(めくり確定か) をブリッジで呼ぶ。移動先・
 *   元のページはどちらも "P<ページ番号>"。Kotlin は開始時にスナップショットを
 *   重ねて下の実コンテンツを移動先へジャンプさせ（このとき位置通知は抑制）、
 *   確定時は完了後に __tateyomiReportPos() で位置を通知させ、キャンセル時は
 *   元のページへジャンプし直して位置を復元する。
 *
 * 読書位置のプロトコル:
 * - window.__tateyomiGetPos() は現在位置を文字列で返す。ページ分割方式では
 *   "C<本文先頭からの文字数>"（v0.48.3〜。ページ番号で持つと全画面切替や
 *   回転で1ページ分の文字数が変わったときに位置がずれるため）、
 *   スクロール方式では "S<割合(0..1)>"。旧形式 "P<ページ番号>" も復元のみ対応。
 *   文字を持たない挿絵ページでは次の本文ページとオフセットが重なるため、
 *   "C<文字数>i<連続する挿絵ページの何枚目か>" と印を付ける（v0.58.5〜）。
 * - 位置が変わると JS はブリッジの onPosition(位置文字列) で Kotlin へ通知し、
 *   Kotlin は URL ごとに保存する。再訪時は Kotlin が
 *   window.__tateyomiSetPos(位置文字列) を呼んで復元する。
 *
 * 読み上げのプロトコル:
 * - Kotlin は window.__tateyomiExtractSpeech() を呼び、JSON 文字列
 *   {next: 次の話URL, paras: [{t: 段落テキスト, o: 本文先頭からの文字数}]}
 *   を受け取る。o は読書位置の "C<文字数>" と同じ座標系。
 *
 * 閲覧履歴のプロトコル:
 * - Kotlin はページ表示完了時に [HISTORY_INFO] を評価し、話ページなら
 *   JSON 文字列 {work: 作品タイトル, episode: 話タイトル, href: URL} を、
 *   非話ページなら空文字列を受け取る。読み取り専用でページは変更しない。
 *   href が表示完了時の URL と違う場合（評価中に遷移した）は記録しない。
 */
object TateYomiJs {
    /**
     * Vertical-writing injection.
     * Design rule (user request): do NOT remove or hide ads.
     * - We never hide iframes, ins, or elements whose id/class contains "ad".
     * - We only restyle the main novel/text container to vertical-rl.
     * - Everything outside that container (headers, menus, ads) stays as the site made it.
     */
    fun enable(
        fontSizePx: Int = 20,
        lineHeight: Double = 1.9,
        // 字間（em単位、0.03=従来通り）。設定画面で調節できる。
        letterSpacingEm: Double = 0.03,
        // 背景色・文字色・フォント（設定画面で選ぶ）。useUserFont のときは
        // 端末フォントをアプリ側の配信URLから @font-face で読み込む。
        bgColorCss: String = "#ffffff",
        textColorCss: String = "#1c1b1f",
        fontFamilyCss: String = "inherit",
        useUserFont: Boolean = false,
        nTitle: Boolean = false,
        nMaegaki: Boolean = false,
        nAtogaki: Boolean = false,
        hTitle: Boolean = false,
        hMaegaki: Boolean = false,
        hAtogaki: Boolean = false,
        pageMode: Boolean = false,
        flipAnim: Boolean = true,
        // →スワイプで次のページ（日本の本の向き）。false は従来の←で次へ。
        swipeRightNext: Boolean = true,
        // ドラッグ感度（パーセント、100=従来通り）と確定しきい値
        // （ボックス幅に対するパーセント、25=従来通り）。設定画面で調節できる。
        dragSensitivityPercent: Int = 100,
        dragCommitPercent: Int = 25,
        // サイドバーメニュー使用中か。左端からの右ドラッグをサイドバー操作に
        // 譲るのはこのときだけで、ツールバー方式では左端（日本の本の自由端）を
        // 掴んでのドラッグめくりをそのまま始める。
        menuSidebar: Boolean = false,
        menuRight: Boolean = false,
        marginTop: Int = 16,
        marginRight: Int = 12,
        marginBottom: Int = 16,
        marginLeft: Int = 12,
        // 保存済みの読書位置（"C<文字数>" / "S<割合>"、旧 "P<番号>" も可）。ページ内から現在位置を
        // 取得できない場合（初回適用・縦書きOFF→ON直後）の復元に使う。
        restorePos: String = ""
    ): String = """
    (function() {
      // 再適用（文字サイズ変更・本文だけ入場前の applyVertical 等）では、
      // 適用し直す前の読書位置を覚えておき、最後に戻す。これがないと
      // 再分割／scrollLeft=0 で先頭に戻ってしまう（v0.48.0 修正）。
      // ページ内から位置を取得できない場合（初回適用・OFF→ON直後）は
      // Kotlin 側で保存済みの位置を使う。
      var keepPosOnApply = '';
      try {
        if (window.__tateyomiGetPos) keepPosOnApply = window.__tateyomiGetPos() || '';
        else keepPosOnApply = '$restorePos';
        if (!keepPosOnApply || keepPosOnApply === 'C0') {
          keepPosOnApply = window.__tateyomiLastPos || keepPosOnApply;
        }
      } catch (e) {}
      // ページ分割中は現在のページ以外が display:none になっており、
      // innerText が1ページ分しか取れない。そのまま本文検出を行うと
      // 文字数不足で検出に失敗し、縦書きスタイルが外れて横書きに
      // 戻ってしまう（本文だけ入場時・文字サイズ変更時に発生）。
      // 検出の前に分割を解いて、本文全体が見える状態に戻しておく。
      if (window.__tateyomiDepaginate) window.__tateyomiDepaginate();
      // ---- 縦書き用スタイルの注入（再適用時は入れ直す） ----
      var OLD = document.getElementById('tateyomi-style');
      if (OLD) OLD.remove();
      var style = document.createElement('style');
      style.id = 'tateyomi-style';
      style.textContent = `
        ${if (useUserFont) "@font-face { font-family: 'TateYomiUserFont'; src: url('https://tateyomi-font.local/font'); }" else ""}
        .tateyomi-main {
          writing-mode: vertical-rl !important;
          text-orientation: mixed !important;
          -webkit-writing-mode: vertical-rl !important;
          width: 100% !important;
          max-width: 100% !important;
          height: calc(100vh - 24px) !important;
          max-height: calc(100vh - 24px) !important;
          overflow-x: auto !important;
          overflow-y: hidden !important;
          background: ${bgColorCss} !important;
          color: ${textColorCss} !important;
          font-family: ${fontFamilyCss} !important;
          --tateyomi-bg: ${bgColorCss};
          --tateyomi-text: ${textColorCss};
          font-size: ${fontSizePx}px !important;
          line-height: ${lineHeight} !important;
          letter-spacing: ${letterSpacingEm}em !important;
          padding: ${marginTop}px ${marginRight}px ${marginBottom}px 0px !important;
          box-sizing: border-box !important;
        }
        .tateyomi-main .tateyomi-end-spacer {
          display: block !important;
          writing-mode: horizontal-tb !important;
          width: ${marginLeft}px !important;
          min-width: ${marginLeft}px !important;
          height: 1px !important;
          visibility: hidden !important;
        }
        .tateyomi-main .tateyomi-page {
          display: block;
          width: 100% !important;
          height: 100% !important;
          overflow: hidden !important;
          box-sizing: border-box !important;
        }
        .tateyomi-main p, .tateyomi-main div, .tateyomi-main span, .tateyomi-main ruby {
          writing-mode: vertical-rl !important;
          text-orientation: mixed !important;
        }
        .tateyomi-main img, .tateyomi-main iframe, .tateyomi-main ins { writing-mode: horizontal-tb !important; }
        /* 遅延読み込みで寸法が分からず挿絵判定をすり抜けた画像も、
           後から大きくなって画面外へはみ出さないよう上限だけ付ける。
           広告内の画像は対象外（通常モードの広告はそのまま）。 */
        .tateyomi-main img {
          max-width: calc(100vw - ${marginLeft + marginRight}px) !important;
          max-height: var(--tateyomi-illust-max-h, calc(100vh - ${marginTop + marginBottom + 24}px)) !important;
        }
        .tateyomi-main .tateyomi-ad img {
          max-width: none !important;
          max-height: none !important;
        }
        /* 挿絵は本文の列に混ぜず、画面内に収まる大きさで表示する。
           ページ方式では独立した1ページになる（分割側で振り分ける）。
           高さの上限は % だけでは足りない: リンクや figure に包まれた
           挿絵では包み側の高さが不定で % が効かず、縦長画像が見切れる。
           そのため本文ボックスの実高さを JS が CSS 変数で渡し、
           ページ方式ではページ自体の高さ（確定値）を上限にする。 */
        .tateyomi-main img.tateyomi-illustration {
          display: block !important;
          max-width: calc(100vw - ${marginLeft + marginRight}px) !important;
          max-height: var(--tateyomi-illust-max-h, calc(100vh - ${marginTop + marginBottom + 24}px)) !important;
          width: auto !important;
          height: auto !important;
          object-fit: contain !important;
          margin: auto !important;
        }
        .tateyomi-main figure img.tateyomi-illustration {
          max-height: calc(var(--tateyomi-illust-max-h, calc(100vh - ${marginTop + marginBottom + 24}px)) - 3em) !important;
        }
        .tateyomi-main .tateyomi-page > a:has(img.tateyomi-illustration),
        .tateyomi-main .tateyomi-page > figure:has(img.tateyomi-illustration) {
          display: block !important;
          height: 100% !important;
          max-width: 100% !important;
          max-height: 100% !important;
        }
        .tateyomi-main .tateyomi-page img.tateyomi-illustration {
          max-width: 100% !important;
          max-height: 100% !important;
        }
        .tateyomi-main .tateyomi-page figure img.tateyomi-illustration {
          max-height: calc(100% - 3em) !important;
        }
        .tateyomi-main .tateyomi-ad, .tateyomi-main .tateyomi-ad * { writing-mode: horizontal-tb !important; text-orientation: mixed !important; }
        .tateyomi-speech-hl { background: #ffe082 !important; border-radius: 3px; }
        /* 前書き／あとがきと本文の境界線。横書きでは前書きの下線などで
           区切られているが、縦書きにするとその線は本文の列の流れに
           沿わなくなって消えてしまうため、境界に縦の線を1本入れる。
           本文中の区切り線 hr も同じく縦の線にする。 */
        .tateyomi-main hr {
          display: block !important;
          width: 0 !important;
          height: 100% !important;
          border: none !important;
          border-left: 1px solid #999 !important;
          margin: 0 0.7em !important;
          padding: 0 !important;
        }
        /* 境界線は前書き／あとがき要素自体の論理ボーダーで引く。
           サイト側の横書き用ボーダーは先に消して二重にならないようにする。 */
        .tateyomi-main .tateyomi-boundary-end {
          border: none !important;
          border-block-end: 1px solid #999 !important;
          margin-block-end: 0.7em !important;
          padding-block-end: 0.7em !important;
        }
        .tateyomi-main .tateyomi-boundary-start {
          border: none !important;
          border-block-start: 1px solid #999 !important;
          margin-block-start: 0.7em !important;
          padding-block-start: 0.7em !important;
        }
        .tateyomi-main { touch-action: manipulation !important; }
        /* ハーメルンの脚注（《ref》タグ、*1 等のマーカー）表示。
           サイト側のポップアップは横書き前提の配置のため、縦書きの
           本文内では1列のまま画面下へはみ出して見切れてしまう。
           そのためマーカーのタップはアプリ側で受け、脚注文を複製して
           画面下部の横書きシートで表示する（元の文章には触らない）。
           長い脚注はシート内をスクロールして最後まで読める。 */
        .tateyomi-footnote-pop {
          display: none !important;
          position: fixed !important;
          left: 16px !important; right: 16px !important; bottom: 16px !important;
          max-height: 60vh !important;
          overflow-y: auto !important;
          overscroll-behavior: contain !important;
          writing-mode: horizontal-tb !important;
          text-orientation: mixed !important;
          background: #fff !important; color: #1c1b1f !important;
          border: 1px solid #79747e !important; border-radius: 16px !important;
          box-shadow: 0 8px 32px rgba(0,0,0,0.35) !important;
          padding: 16px 48px 16px 16px !important;
          font-size: min(${fontSizePx}px, 20px) !important;
          line-height: 1.7 !important;
          letter-spacing: normal !important;
          z-index: 2147483647 !important;
          box-sizing: border-box !important;
        }
        .tateyomi-footnote-pop.tateyomi-footnote-open { display: block !important; }
        .tateyomi-footnote-pop * {
          writing-mode: horizontal-tb !important;
          text-orientation: mixed !important;
        }
        .tateyomi-footnote-pop img { max-width: 100% !important; height: auto !important; }
        .tateyomi-footnote-label {
          font-weight: bold !important; color: #6750a4 !important; margin-bottom: 4px !important;
        }
        .tateyomi-footnote-close {
          position: absolute !important; top: 8px !important; right: 8px !important;
          width: 36px !important; height: 36px !important;
          border: none !important; border-radius: 50% !important;
          background: #e8def8 !important; color: #21005d !important;
          font-size: 16px !important; line-height: 1 !important;
        }
        /* アプリ側シートで脚注を出せた後は、サイト側ポップアップが
           hover 等で遅れて出てきても重ねて表示しない（表示自体を消す）。
           ただし本文内の footnote 系クラスは脚注一覧の文そのもの
           （隣セル等）でありうるため対象にしない。本文内へ出る
           ポップアップは hover／タッチ開始を渡さないことで防ぐ。 */
        html.tateyomi-footnote-on body > [class*="footnote"]:not(.tateyomi-footnote-pop),
        html.tateyomi-footnote-on body > [class*="tooltip"] {
          display: none !important;
        }
      `;
      document.head.appendChild(style);

      // ---- 本文の検出 ----
      // Novel-body detection. Vertical writing is applied ONLY on pages
      // that actually contain a novel body; on home / ranking / list
      // pages nothing is applied at all.
      function linkRatio(el){
        var total = (el.innerText || '').length;
        if (total === 0) return 1;
        var linkText = 0;
        el.querySelectorAll('a').forEach(function(a){ linkText += (a.innerText || '').length; });
        return linkText / total;
      }
      function looksLikeBody(el, minLen, maxLinkRatio, needStructure, maxAnchors){
        if (!el || !el.innerText) return false;
        if (el.innerText.length < minLen) return false;
        if (linkRatio(el) > maxLinkRatio) return false;
        // List / management pages (favorites, mypage, ...) are full of
        // form controls (checkboxes, setting buttons); a novel body
        // essentially never contains any.
        if (el.querySelectorAll('input, select, textarea, button').length > 3) return false;
        if (maxAnchors && el.querySelectorAll('a').length > maxAnchors) return false;
        if (needStructure) {
          var lines = el.innerText.split('\n').filter(function(s){ return s.trim().length > 0; }).length;
          if (el.querySelectorAll('p').length < 3 && lines < 10) return false;
        }
        return true;
      }
      // Tier 1: site-specific body selectors. The element IS the body by
      // site design, so for the exact IDs/classes no length floor is
      // needed at all -- that floor used to leave very short episodes
      // (interludes under ~500 chars) horizontal (fixed in v0.48.3).
      // Only the loose pattern selector keeps the old floor, since it
      // could match a short blurb on a non-episode page.
      var strongSelectors = [
        '#honbun',
        '#novel_honbun', '#novel_contents .novel_view', '.p-novel__body', '.p-novel__text'
      ];
      var target = null;
      for (var i = 0; i < strongSelectors.length; i++) {
        var el1 = document.querySelector(strongSelectors[i]);
        if (looksLikeBody(el1, 1, 0.4, false)) { target = el1; break; }
      }
      if (!target) {
        var el1b = document.querySelector('[class*="novel"] [class*="body"]');
        if (looksLikeBody(el1b, 500, 0.4, false)) target = el1b;
      }
      // On the two known sites, generic detection runs only on pages
      // whose URL looks like an episode page. List pages (favorites,
      // mypage, rankings) keep Tier 1's explicit body IDs only, which
      // never match there.
      var genericOk = true;
      if (location.hostname.indexOf('syosetu.org') >= 0) {
        // Hameln: episode pages are /novel/<work id>/<episode> (the .html
        // suffix is present on syosetu.org but not on h.syosetu.org);
        // everything else is a ?mode=<type> page (favo / rank / login...).
        genericOk = /\/novel\/\d+\/\d+(\.html)?\/?$/.test(location.pathname);
      } else if (location.hostname.indexOf('ncode.syosetu.com') >= 0) {
        genericOk = /^\/n[a-z0-9]+(\/\d+)?\/?$/.test(location.pathname);
      }
      // Tier 2: generic containers, held to a stricter standard so that
      // link-heavy list pages never qualify.
      if (!target && genericOk) {
        var weakSelectors = ['article', 'main', '#content', '.content'];
        for (var j = 0; j < weakSelectors.length; j++) {
          var el2 = document.querySelector(weakSelectors[j]);
          if (looksLikeBody(el2, 1000, 0.3, true, 8)) { target = el2; break; }
        }
      }
      if (!target && genericOk) {
        // Last resort scan: the largest prose-like element on the page.
        var bestLen = 0;
        document.querySelectorAll('div,article,section').forEach(function(el){
          var idc = ((el.id||'') + ' ' + (el.className||'')).toLowerCase();
          if (idc.indexOf('ad') >= 0 || idc.indexOf('banner') >= 0 || idc.indexOf('sponsor') >= 0) return;
          if (!looksLikeBody(el, 1000, 0.3, true, 8)) return;
          if (el.innerText.length > bestLen) { bestLen = el.innerText.length; target = el; }
        });
      }
      if (target) {
        // Narou check (2026-12-09): the body lives in <article>, and the page
        // contains many ad iframes (7 labelled ads, 17 iframes total), some inside
        // the article. Protect ad containers so ads stay horizontal / as-is.
        target.querySelectorAll('iframe, ins').forEach(function(ad){
          ad.classList.add('tateyomi-ad');
          if (ad.parentElement) ad.parentElement.classList.add('tateyomi-ad');
        });
        target.classList.add('tateyomi-main');
        // ---- 追加要素（各話タイトル／前書き／あとがき）の取り込み ----
        // Optional extras (settings screen, per site): also verticalize the
        // title, preface (まえがき) and/or afterword (あとがき) blocks.
        // The two sites have different page structures, so elements are
        // looked up with site-specific selectors chosen by hostname.
        // Narou: #novel_p / #novel_a are siblings of #novel_honbun.
        // Hameln: #maegaki is a sibling of #honbun; #atogaki sits INSIDE
        // #honbun, so when it is not included it is protected like an ad.
        function describe(el){
          if (!el) return '';
          var d = el.tagName;
          if (el.id) d += '#' + el.id;
          else if (el.className && typeof el.className === 'string' && el.className.trim()) d += '.' + el.className.trim().split(/\s+/)[0];
          return d;
        }
        var isHameln = location.hostname.indexOf('syosetu.org') >= 0;
        var incT = isHameln ? ${hTitle} : ${nTitle};
        var incM = isHameln ? ${hMaegaki} : ${nMaegaki};
        var incA = isHameln ? ${hAtogaki} : ${nAtogaki};
        var titleEl, maeEl, atoEl;
        if (isHameln) {
          maeEl = document.querySelector('#maegaki') || document.querySelector('[id*="maegaki"]') || document.querySelector('[class*="maegaki"]');
          atoEl = document.querySelector('#atogaki') || document.querySelector('[id*="atogaki"]') || document.querySelector('[class*="atogaki"]');
        } else {
          maeEl = document.querySelector('#novel_p');
          atoEl = document.querySelector('#novel_a');
        }
        // The episode title usually sits as a short, link-free block shortly
        // before the body element, whatever the site's markup calls it.
        // Preface/afterword elements are explicitly skipped.
        function findSubtitleBefore(){
          var el = target.previousElementSibling;
          var hops = 0;
          while (el && hops < 6) {
            var t = (el.textContent || '').trim();
            var related = el === maeEl || el === atoEl
              || (maeEl && (maeEl.contains(el) || el.contains(maeEl)))
              || (atoEl && (atoEl.contains(el) || el.contains(atoEl)));
            if (!related && t.length >= 1 && t.length <= 80 && el.tagName !== 'TABLE' && el.tagName !== 'HR'
                && el.querySelectorAll('a').length === 0 && el.querySelectorAll('iframe, ins').length === 0) return el;
            el = el.previousElementSibling;
            hops++;
          }
          return null;
        }
        // Template-independent fallback: the episode title is a short,
        // link-free block just before the body, set in a larger or bold
        // type than the body text. The closest such block before the body
        // wins (the work title is excluded because it contains a link).
        function findSubtitleByStyle(){
          var bodyFs = parseFloat(getComputedStyle(document.body).fontSize) || 16;
          var all = document.querySelectorAll('div, span, h1, h2, h3, p');
          var best = null;
          for (var i = 0; i < all.length; i++) {
            var el = all[i];
            if (target.contains(el) || el.contains(target)) continue;
            if (el === maeEl || el === atoEl) continue;
            if (maeEl && maeEl.contains(el)) continue;
            var t = (el.textContent || '').trim();
            if (t.length < 2 || t.length > 60) continue;
            if (el.querySelectorAll('a, img, table, iframe, ins').length) continue;
            if (!(el.compareDocumentPosition(target) & Node.DOCUMENT_POSITION_FOLLOWING)) continue;
            var cs = getComputedStyle(el);
            var fs = parseFloat(cs.fontSize) || 0;
            var bold = cs.fontWeight === 'bold' || parseInt(cs.fontWeight) >= 600;
            if (fs >= bodyFs * 1.15 || bold) best = el;
          }
          return best;
        }
        // "Title" means the EPISODE title (subtitle). The work title is
        // intentionally left alone (the user does not need it included).
        // The first selector is the exact one used by the long-maintained
        // Tategaki Novel userscript for Hameln's episode pages.
        if (isHameln) {
          titleEl = document.querySelector('#maind .ss > span[style="font-size:120%"]')
            || document.querySelector('span[style*="120%"]')
            || document.querySelector('#maind h2') || findSubtitleByStyle() || findSubtitleBefore();
        } else {
          titleEl = document.querySelector('.p-novel__subtitle') || findSubtitleByStyle() || findSubtitleBefore();
        }
        if (titleEl === maeEl || titleEl === atoEl) titleEl = null;
        // Included blocks are MOVED INTO the body element so they flow as the
        // first/last columns of the text itself (and travel with the body in
        // reader mode), instead of becoming separate scrollers. Original
        // positions are kept as comment placeholders and restored on DISABLE.
        if (!window.__tateyomiMoved) window.__tateyomiMoved = [];
        function moveIn(el, atStart){
          if (!el || el === target) return;
          for (var i = 0; i < window.__tateyomiMoved.length; i++) {
            if (window.__tateyomiMoved[i].el === el) return;
          }
          if (!el.parentNode) return;
          var ph = document.createComment('tateyomi-moved-placeholder');
          el.parentNode.insertBefore(ph, el);
          el.classList.add('tateyomi-moved');
          window.__tateyomiMoved.push({ el: el, ph: ph });
          if (atStart) target.insertBefore(el, target.firstChild);
          else target.appendChild(el);
        }
        var startEls = [];
        if (incT && titleEl) startEls.push(titleEl);
        if (incM && maeEl) startEls.push(maeEl);
        for (var s = startEls.length - 1; s >= 0; s--) moveIn(startEls[s], true);
        if (incA) moveIn(atoEl, false);
        else if (atoEl && target.contains(atoEl) && !window.__tateyomiMoved.some(function(r){ return r.el === atoEl; })) atoEl.classList.add('tateyomi-ad');
        // 前書き／あとがきと本文の境界に縦の線を入れる。横書きで
        // 前書きの下線等として見えていた区切りが縦書きでは消えて
        // しまうため。要素自体の論理ボーダー（縦書きでは左／右辺）
        // で引く。隣に本文側の hr がある場合はそちらが境界線になる
        // ので、ボーダーを足して二重にしない。
        // 要素の端（atEnd=true なら末尾、false なら先頭）にある hr を探す。
        // 空白や br は読み飛ばし、本文テキストに当たったら端ではない。
        function edgeHr(el, atEnd){
          if (!el || el.nodeType !== 1) return null;
          if (el.tagName === 'HR') return el;
          var kids = el.childNodes;
          for (var i = 0; i < kids.length; i++) {
            var n = kids[atEnd ? kids.length - 1 - i : i];
            if (n.nodeType === 3) {
              if ((n.nodeValue || '').trim()) return null;
              continue;
            }
            if (n.nodeType !== 1) continue;
            if (n.tagName === 'BR') continue;
            if (n.tagName === 'HR') return n;
            var found = edgeHr(n, atEnd);
            if (found) return found;
            if ((n.textContent || '').trim()) return null;
          }
          return null;
        }
        function addBoundary(refEl, after){
          if (!refEl || !target.contains(refEl)) return;
          if (!(refEl.textContent || '').trim()) return;
          // サイト側の区切り線（hr）が境界の端にあれば、それをそのまま
          // 境界線として使う。こちらで線を足すと二重になるため
          // （田中提案 2026-12-28）。hr が無いときだけボーダーで引く。
          if (edgeHr(refEl, after)) return;
          var sib = after ? refEl.nextElementSibling : refEl.previousElementSibling;
          if (sib && edgeHr(sib, !after)) return;
          refEl.classList.add(after ? 'tateyomi-boundary-end' : 'tateyomi-boundary-start');
        }
        if (incM) addBoundary(maeEl, true);
        if (incA) addBoundary(atoEl, false);
        // 挿絵に印を付ける（スクロール方式でも画面内に収めるため。
        // ページ方式では分割時にもう一度判定する）。
        target.querySelectorAll('img').forEach(function(img){
          if (img.closest && img.closest('.tateyomi-ad, .tateyomi-nav')) return;
          var r = img.getBoundingClientRect();
          var w = Math.max(r.width, img.naturalWidth || 0, parseInt(img.getAttribute('width'), 10) || 0);
          var h = Math.max(r.height, img.naturalHeight || 0, parseInt(img.getAttribute('height'), 10) || 0);
          if (w >= 80 || h >= 80) img.classList.add('tateyomi-illustration');
        });
        function snippet(el){ if (!el) return ''; return (el.textContent || '').trim().substring(0, 12).replace(/[|:]/g, ' '); }
        // In-page scroll area (the classic embedded scroll-box pattern,
        // rotated to horizontal): the body stays in the page flow as a
        // bordered area; the page scrolls vertically around it and the
        // area itself scrolls sideways. The area's width is pinned by CSS
        // (width/max-width: 100%): with vertical-rl the box otherwise
        // sizes itself to its content, becomes wider than the screen,
        // and its internal scrolling never engages (the page pans over
        // it instead, and the overflow gets clipped by the page edge).
        function findNavEl(){
          var links = document.querySelectorAll('a');
          var cand = null;
          for (var i = 0; i < links.length; i++) {
            var a = links[i];
            if (target.contains(a)) continue;
            var t = a.textContent || '';
            if (t.indexOf('次の話') >= 0 || t.indexOf('前の話') >= 0 || t.indexOf('次へ') >= 0 || t.indexOf('前へ') >= 0) { cand = a; break; }
          }
          if (!cand) return null;
          var el = cand;
          for (var j = 0; j < 5 && el.parentElement; j++) {
            el = el.parentElement;
            var r = el.getBoundingClientRect();
            if (r.width >= window.innerWidth * 0.7 && r.height > 0 && r.height <= 120) return el;
          }
          return cand.closest('table') || cand.parentElement;
        }
        // End-side (left) margin: padding at the scroll end of a scroll
        // box is clipped by the browser, so the space is provided by a
        // trailing spacer element instead. Start-side (right) padding
        // works normally and stays padding.
        var endSpacer = target.querySelector('.tateyomi-end-spacer');
        if (!endSpacer) {
          endSpacer = document.createElement('div');
          endSpacer.className = 'tateyomi-end-spacer';
        }
        target.appendChild(endSpacer);
        // Reserve room for the site's prev/next bar, so when the reader
        // scrolls the page until that bar is at the top, the area below
        // it fills the rest of the screen.
        var navEl2 = findNavEl();
        var navReserve = navEl2 ? Math.ceil(navEl2.getBoundingClientRect().height) : 0;
        function fitHeight(){
          if (!target.classList.contains('tateyomi-main')) return;
          if (target.classList.contains('tateyomi-reader')) return;
          if (window.__tateyomiReaderSaved) return;
          var avail = window.innerHeight - navReserve - 12;
          if (avail < 240) avail = 240;
          target.style.setProperty('height', avail + 'px', 'important');
          target.style.setProperty('max-height', avail + 'px', 'important');
          // 挿絵の高さ上限は本文ボックスの実高さ（余白を除く）で渡す。
          target.style.setProperty('--tateyomi-illust-max-h',
            Math.max(avail - ${marginTop} - ${marginBottom}, 120) + 'px');
        }
        fitHeight();
        setTimeout(fitHeight, 800);
        setTimeout(fitHeight, 2000);
        // Keep the box fitted when the viewport changes (entering or
        // leaving fullscreen resizes the WebView). fitHeight itself
        // no-ops in reader mode and when vertical writing is off.
        window.__tateyomiFit = fitHeight;
        if (!window.__tateyomiResizeBound) {
          window.__tateyomiResizeBound = true;
          var rszT = null;
          var lastWinW = window.innerWidth, lastWinH = window.innerHeight;
          window.addEventListener('resize', function(){
            if (rszT) clearTimeout(rszT);
            rszT = setTimeout(function(){
              if (window.__tateyomiFit) window.__tateyomiFit();
              // サイズが実際には変わっていない resize（広告の遅延表示等）
              // では再分割しない。再分割は読書位置を揺らす一番の原因。
              if (window.innerWidth !== lastWinW || window.innerHeight !== lastWinH) {
                lastWinW = window.innerWidth; lastWinH = window.innerHeight;
                if (window.__tateyomiRepaginate) window.__tateyomiRepaginate();
              }
              if (window.__tateyomiFitPaging) window.__tateyomiFitPaging();
            }, 150);
          });
        }
        // ---- Page-turn mode: book-style paging over the same box. ----
        // One page = the box width rounded down to a whole number of text
        // columns, so a page break never cuts a column in half. Tap zones
        // stay fixed (left side = next, right side = previous); the slide
        // direction follows the setting (default: swipe right = next,
        // like turning a Japanese right-bound book). Handlers are bound
        // once per element and read the live flags, so toggling the
        // setting needs no rebind.
        window.__tateyomiPageMode = ${pageMode};
        window.__tateyomiFlipAnim = ${flipAnim};
        window.__tateyomiSwipeRightNext = ${swipeRightNext};
        window.__tateyomiDragSensitivity = ${dragSensitivityPercent};
        window.__tateyomiDragCommitPercent = ${dragCommitPercent};
        window.__tateyomiMenuSidebar = ${menuSidebar};
        window.__tateyomiMenuRight = ${menuRight};
        window.__tateyomiColPitch = ${fontSizePx} * ${lineHeight};
        window.__tateyomiMargins = { t: ${marginTop}, r: ${marginRight}, b: ${marginBottom}, l: ${marginLeft} };
        window.__tateyomiBasePadR = ${marginRight};
        if (!target.__tateyomiPagerBound) {
          target.__tateyomiPagerBound = true;
          var touchX = null, touchMoved = false, startPos = 0;
          var fittedStep = 0;
          // Page mode only: grow the start-side (right) padding by less
          // than one column so the visible width becomes an exact
          // multiple of the column pitch. Pages then tile perfectly and
          // no column is ever cut in half at the page edge.
          function fitPaging(){
            if (window.__tateyomiPages) return;
            if (!window.__tateyomiPageMode) {
              if (fittedStep) { target.style.removeProperty('padding-right'); fittedStep = 0; }
              return;
            }
            var pitch = window.__tateyomiColPitch || 38;
            var w = target.clientWidth;
            if (!w || !pitch) return;
            var basePadR = window.__tateyomiBasePadR || 0;
            var rem = (w - basePadR) % pitch;
            target.style.setProperty('padding-right', (basePadR + rem) + 'px', 'important');
            fittedStep = w - basePadR - rem;
          }
          window.__tateyomiFitPaging = fitPaging;
          function pageStep(){
            var pitch = window.__tateyomiColPitch || 38;
            if (window.__tateyomiPageMode && fittedStep > 0) return Math.max(fittedStep, pitch);
            var w = target.clientWidth;
            var step = Math.floor(w / pitch) * pitch;
            return step > 0 ? step : w;
          }
          function clampPos(p){
            var max = target.scrollWidth - target.clientWidth;
            if (p < 0) p = 0; if (p > max) p = max;
            return p;
          }
          function goTo(pos){
            target.scrollTo({ left: -clampPos(pos), behavior: 'smooth' });
          }
          function turnFrom(basePos, dir){
            if (window.__tateyomiPages) return;
            var step = pageStep();
            goTo((Math.round(basePos / step) + dir) * step);
          }
          // Exposed for the app's volume-key page turning.
          window.__tateyomiTurn = function(dir){
            if (window.__tateyomiPages) { navPage(dir); return; }
            turnFrom(clampPos(-target.scrollLeft), dir);
          };
          // Animated turns go through the Android bridge: the app
          // snapshots the box, jumps the scroll underneath, and flips
          // the snapshot away. Falls back to a smooth scroll.
          function requestTurn(dir, basePos){
            if (window.__tateyomiPages) {
              if (window.__tateyomiFlipAnim && window.TateYomiBridge) {
                TateYomiBridge.onPageTurn(dir);
              } else {
                navPage(dir);
              }
              return;
            }
            if (window.__tateyomiFlipAnim && window.TateYomiBridge) {
              window.__tateyomiTurnBase = basePos;
              TateYomiBridge.onPageTurn(dir);
            } else {
              turnFrom(basePos, dir);
            }
          }
          // Kotlin側アニメーション用の情報取得。戻り値は
          // "移動先|left|top|幅|高さ|innerWidth" の "|" 区切り文字列。
          // 移動先はスクロール方式ではスクロール量(px)、ページ分割方式
          // では "P<ページ番号>"。めくれない場合は空文字列を返す。
          window.__tateyomiPageTurnInfo = function(dir){
            if (window.__tateyomiPages) {
              var destI = pageIndex + dir;
              if (destI < 0) return '';
              ensurePage(destI);
              if (destI >= pages.length) {
                if (pageQueue.length) return '';
                destI = pages.length - 1;
              }
              if (destI === pageIndex) return '';
              var rr = target.getBoundingClientRect();
              return 'P' + destI + '|' + rr.left + '|' + rr.top + '|' + rr.width + '|' + rr.height
                + '|' + window.innerWidth;
            }
            var max = target.scrollWidth - target.clientWidth;
            if (max <= 0) return '';
            var cur = clampPos(-target.scrollLeft);
            if (dir > 0 && cur >= max) return '';
            if (dir < 0 && cur <= 0) return '';
            var base = (typeof window.__tateyomiTurnBase === 'number')
              ? window.__tateyomiTurnBase : cur;
            window.__tateyomiTurnBase = null;
            var step = pageStep();
            var dest = clampPos((Math.round(base / step) + dir) * step);
            if (dest === cur) return '';
            var r = target.getBoundingClientRect();
            return dest + '|' + r.left + '|' + r.top + '|' + r.width + '|' + r.height
              + '|' + window.innerWidth;
          };
          // suppress=true のときは位置通知を出さない。ドラッグめくりで
          // 下のページだけ先に移動先へ寄せるとき（キャンセルで戻る可能性が
          // ある）に、保存済みの読書位置を移動先で上書きしないため。
          window.__tateyomiJumpTo = function(pos, suppress){
            if (typeof pos === 'string' && pos.charAt(0) === 'P') {
              if (suppress) suppressPosReport = true;
              showPage(parseInt(pos.substring(1), 10));
              if (suppress) suppressPosReport = false;
              return;
            }
            target.scrollTo({ left: -parseFloat(pos) });
          };
          // ---- 読書位置の記録と復元 ----
          // 位置は文字列で表す: ページ分割方式では "C<本文先頭からの文字数>"
          // （現在のページの先頭位置）、スクロール方式では "S<割合(0..1)>"。
          // ページ番号で持つと、全画面切替・回転・文字サイズ変更で1ページ分の
          // 文字数が変わったとき、深い位置ほど大きくずれてしまう（v0.48.3で
          // 文字数基準に変更。旧形式 "P<ページ番号>" は復元のみ対応）。
          // Kotlin側はこの文字列をURLごとに保存し、再訪時に
          // __tateyomiSetPos へ渡して復元する。
          // 文字を持たない挿絵だけのページか。キャプション付き figure は
          // 文字数で位置が決まるので対象外。
          function isIllustrationPage(pg){
            return !!(pg && pg.textContent.length === 0 && pg.querySelector &&
              pg.querySelector('img.tateyomi-illustration'));
          }
          // ページの文字数（本文だけモードの前へ／しおり／次へナビは除く）。
          // ナビの文字数を含めると、しおり送信で再読み込みしたとき等に
          // オフセットがナビ分ずれて1ページ戻ってしまう。
          function pageTextLen(pg){
            var len = pg.textContent.length;
            if (pg.querySelectorAll) {
              var navs = pg.querySelectorAll('.tateyomi-nav');
              for (var i = 0; i < navs.length; i++) len -= navs[i].textContent.length;
            }
            return len;
          }
          function currentPos(){
            if (paginated) {
              var off = 0;
              for (var i = 0; i < pageIndex && i < pages.length; i++) {
                off += pageTextLen(pages[i]);
              }
              // 挿絵ページは文字数が0で、次の本文ページの先頭と
              // オフセットが同じになる。そのまま保存すると復元時に
              // 挿絵を飛ばして次のページへ着地してしまうため、
              // 「C<文字数>i<連続する挿絵ページの何枚目か>」と印を付ける。
              if (isIllustrationPage(pages[pageIndex])) {
                var run = 1;
                for (var k = pageIndex - 1; k >= 0 && isIllustrationPage(pages[k]); k--) run++;
                return 'C' + off + 'i' + run;
              }
              return 'C' + off;
            }
            var mx = target.scrollWidth - target.clientWidth;
            if (mx <= 0) return '';
            var r = (-target.scrollLeft) / mx;
            if (r <= 0.001) return ''; // 先頭は記録しない（復元不要）
            return 'S' + r.toFixed(4);
          }
          window.__tateyomiGetPos = function(){ return currentPos(); };
          // 読書位置スライダー用の進捗。"<割合0..1>|<現在ページ>|<総ページ>"
          // を返す。総ページは全ページ組み立て済みのときだけ正確で、
          // 組み立て中は 0（アプリ側はページ番号と割合だけ表示する）。
          // 割合はページ方式では本文先頭からの文字数基準、スクロール
          // 方式ではスクロール量基準。
          function progressInfo(){
            if (paginated) {
              var off = 0;
              for (var i = 0; i < pageIndex && i < pages.length; i++) {
                off += pageTextLen(pages[i]);
              }
              var total = 0;
              for (var j = 0; j < savedChildren.length; j++) {
                if (savedChildren[j].textContent) total += savedChildren[j].textContent.length;
              }
              var ratio = total > 0 ? off / total : 0;
              var totalPages = pageQueue.length ? 0 : pages.length;
              if (totalPages > 1) ratio = pageIndex / (totalPages - 1);
              else if (totalPages === 1) ratio = 0;
              return ratio.toFixed(4) + '|' + (pageIndex + 1) + '|' + totalPages;
            }
            var mx = target.scrollWidth - target.clientWidth;
            var r = mx > 0 ? (-target.scrollLeft) / mx : 0;
            if (r < 0) r = 0; if (r > 1) r = 1;
            return r.toFixed(4) + '|0|0';
          }
          window.__tateyomiProgress = function(){ return progressInfo(); };
          window.__tateyomiSetPos = function(s){
            if (!s || typeof s !== 'string') return;
            if (s.charAt(0) === 'C') {
              var off2 = parseInt(s.substring(1), 10) || 0;
              // 挿絵ページの印（currentPos 参照）。連続する挿絵ページの
              // 何枚目かも持つ。印が無ければ0。
              var illustRun = 0;
              var im = /i([0-9]*)$/.exec(s);
              if (im) illustRun = parseInt(im[1], 10) || 1;
              if (paginated) {
                // 文字数オフセットを含むページまで順に組み立てて表示する。
                // 全ページ組み立て済み（pageQueue が空）でも、組み立て済み
                // ページを最後まで走査すること。ここで早期に止めると
                // 常に先頭ページへ戻ってしまう（読み上げ追従でも発生）。
                var acc = 0, idx = 0, guard2 = 0, illustSeen = 0;
                while (guard2++ < 10000) {
                  ensurePage(idx);
                  if (idx >= pages.length) { idx = pages.length - 1; break; }
                  var len = pageTextLen(pages[idx]);
                  if (illustRun && isIllustrationPage(pages[idx]) &&
                      acc <= off2 && off2 - acc <= 16) {
                    // 本文だけモードの前へ／次へボタンの文字数分だけ
                    // オフセットがずれる場合（退場時）も挿絵へ着地する。
                    illustSeen++;
                    if (illustSeen >= illustRun) break;
                  } else if (off2 < acc + len) break;
                  else if (!pageQueue.length && idx >= pages.length - 1) break;
                  acc += len;
                  idx++;
                }
                if (idx >= 0) showPage(idx);
              } else {
                var total = target.textContent.length;
                var mx2 = target.scrollWidth - target.clientWidth;
                if (total > 0 && mx2 > 0) target.scrollLeft = -Math.round((off2 / total) * mx2);
              }
              return;
            }
            if (s.charAt(0) === 'P') {
              if (paginated) showPage(parseInt(s.substring(1), 10) || 0);
              return;
            }
            if (s.charAt(0) === 'S') {
              var r = parseFloat(s.substring(1));
              if (!(r > 0)) return;
              if (paginated) {
                // 割合しかない場合は全ページを組み立ててからページ番号へ換算する。
                var guard = 0;
                while (pageQueue.length && guard++ < 2000) pages.push(buildOnePage());
                if (pages.length > 1) showPage(Math.round(r * (pages.length - 1)));
              } else {
                var mx = target.scrollWidth - target.clientWidth;
                if (mx > 0) target.scrollLeft = -Math.round(r * mx);
              }
            }
          };
          // 位置が変わったらアプリ側へ通知して保存してもらう。
          // 初期化・再分割の途中経過（先頭ページ表示など）は通知しない:
          // 保存済みの読書位置を先頭位置（「C0」）で上書きしてしまうため（v0.48.0）。
          var suppressPosReport = false;
          function reportPos(){
            if (suppressPosReport) return;
            try {
              var s = currentPos();
              // 最後に確定した位置を覚えておく。再分割・再適用の途中で
              // 現在位置が先頭（C0）や取得不能になっても、ここから戻す。
              if (s) window.__tateyomiLastPos = s;
              if (s && window.TateYomiBridge && TateYomiBridge.onPosition) TateYomiBridge.onPosition(s);
            } catch (e) {}
          }
          // ドラッグめくり確定後など、抑制していた位置通知を後から出す用。
          window.__tateyomiReportPos = function(){ reportPos(); };
          var posTimer = null;
          target.addEventListener('scroll', function(){
            if (paginated) return;
            if (posTimer) clearTimeout(posTimer);
            posTimer = setTimeout(reportPos, 400);
          }, { passive: true });
          // ---- 指に追従するドラッグめくり ----
          // ページ分割方式＋めくりアニメーションONのときだけ、横ドラッグで
          // 現在ページのスナップショットが指に追従してめくれる。進む向きは
          // 設定に従う（デフォルトは日本の本に合わせて右ドラッグ=次へ、
          // 左ドラッグ=前へ。OFFで従来の左ドラッグ=次へ）。開始・移動・
          // 終了をブリッジで Kotlin へ伝え、描画は Kotlin 側の重ね表示が
          // 担う。スクロール方式とアニメーションOFF時はスワイプのまま
          // （向きは同じ設定に従う）。
          var touchY = null;
          var dragFlip = null; // {dir, signX, width, top, height, samples:[{t,x}]} ドラッグ中のみ
          var dragRejected = false; // このタッチではドラッグめくりを始めない
          // 横移動 dx からページ方向（1=次へ, -1=前へ）を決める。
          function dirFromDx(dx){
            var sign = dx > 0 ? 1 : -1;
            return window.__tateyomiSwipeRightNext ? sign : -sign;
          }
          function dragProgress(dx){
            // 感度設定（パーセント、100=従来通り）。範囲外でも破綻しないよう
            // ここでもクランプする。100のときはボックス幅の0.8倍ドラッグで完了。
            var sens = window.__tateyomiDragSensitivity;
            if (typeof sens !== 'number' || !isFinite(sens)) sens = 100;
            sens = Math.max(50, Math.min(200, sens)) / 100;
            var p = (dx * dragFlip.signX * sens) / (dragFlip.width * 0.8);
            return Math.max(0, Math.min(1, p));
          }
          // 指のY位置をボックス内の割合（0=上端, 1=下端）にする。
          // カールの折り目の傾きを決めるのに Kotlin 側で使う。
          function dragYRatio(cy){
            var r = (cy - dragFlip.top) / dragFlip.height;
            return Math.max(0, Math.min(1, r));
          }
          function endDragFlip(commit){
            if (!dragFlip) return;
            dragFlip = null;
            if (window.TateYomiBridge && TateYomiBridge.onDragFlipEnd) {
              TateYomiBridge.onDragFlipEnd(commit);
            }
          }
          target.addEventListener('touchstart', function(e){
            // 脚注シート表示中は、シート外のドラッグ／スワイプで
            // 背後のページをめくらない（閉じるのはタップ／✕）。
            if (typeof footnotePop !== 'undefined' && footnotePop &&
                footnotePop.classList.contains('tateyomi-footnote-open')) {
              touchX = null; touchY = null; return;
            }
            if (e.touches.length > 1) {
              // 2本目の指が触れたらドラッグめくりは取り消す（ピンチ等）。
              endDragFlip(false);
              touchX = null;
              return;
            }
            touchX = e.touches[0].clientX;
            touchY = e.touches[0].clientY;
            touchMoved = false;
            dragRejected = false;
            startPos = clampPos(-target.scrollLeft);
          }, { passive: true });
          target.addEventListener('touchmove', function(e){
            if (touchX === null || e.touches.length !== 1) return;
            var cx = e.touches[0].clientX, cy = e.touches[0].clientY;
            var dx = cx - touchX, dy = cy - touchY;
            if (Math.abs(dx) > 12) touchMoved = true;
            if (dragFlip) {
              // ドラッグ中はページ自体のスクロールや選択を止める。
              e.preventDefault();
              var now = Date.now();
              dragFlip.samples.push({ t: now, x: cx });
              while (dragFlip.samples.length > 2 &&
                     now - dragFlip.samples[0].t > 120) dragFlip.samples.shift();
              if (window.TateYomiBridge && TateYomiBridge.onDragFlipMove) {
                TateYomiBridge.onDragFlipMove(dragProgress(dx), dragYRatio(cy));
              }
              return;
            }
            if (dragRejected) return;
            if (!window.__tateyomiPageMode || !window.__tateyomiFlipAnim || !paginated) return;
            if (Math.abs(dx) < 24) return;
            // 縦の動きが大きいときはページ送りではなくスクロール等の意図。
            if (Math.abs(dy) > Math.abs(dx) * 0.7) { dragRejected = true; return; }
            var dir = dirFromDx(dx);
            // 左端からの右ドラッグは、サイドバー方式のときだけサイドバーを
            // 開く操作と重なるためドラッグめくりを始めない（開かなかった
            // 場合は touchend のスワイプでめくれる）。ツールバー方式では
            // 左端は日本の本の自由端そのものなので、そのまま掴んでめくれる。
            if (window.__tateyomiMenuSidebar &&
                ((!window.__tateyomiMenuRight && dx > 0 && touchX < 40) ||
                 (window.__tateyomiMenuRight && dx < 0 && touchX > window.innerWidth - 40))) {
              dragRejected = true; return;
            }
            if (window.__tateyomiSuppressTurnUntil &&
                Date.now() < window.__tateyomiSuppressTurnUntil) {
              dragRejected = true; return;
            }
            // テキスト選択中は選択操作を優先する（長押しコピーを邪魔しない）。
            var sel = window.getSelection ? window.getSelection() : null;
            if (sel && !sel.isCollapsed) { dragRejected = true; return; }
            if (!window.TateYomiBridge || !TateYomiBridge.onDragFlipStart) {
              dragRejected = true; return;
            }
            // めくれない方向（最初／最後のページ）では開始しない。
            var destI = pageIndex + dir;
            if (destI < 0) { dragRejected = true; return; }
            ensurePage(destI);
            if (destI >= pages.length) {
              if (pageQueue.length) { dragRejected = true; return; }
              destI = pages.length - 1;
            }
            if (destI === pageIndex) { dragRejected = true; return; }
            var r = target.getBoundingClientRect();
            dragFlip = { dir: dir, signX: dx > 0 ? 1 : -1, width: r.width,
              top: r.top, height: r.height, samples: [{ t: Date.now(), x: cx }] };
            touchMoved = true; // ドラッグ後の click で二重にめくらない
            TateYomiBridge.onDragFlipStart(dir, 'P' + destI, 'P' + pageIndex,
              r.left, r.top, r.width, r.height, window.innerWidth, dragYRatio(cy));
            e.preventDefault();
          }, { passive: false });
          target.addEventListener('touchend', function(e){
            if (touchX === null) return;
            var dx = e.changedTouches[0].clientX - touchX;
            touchX = null;
            if (dragFlip) {
              // ドラッグ距離がボックス幅の確定しきい値（設定、デフォルト25%）
              // 以上、または勢いよく弾いたら確定。それ未満は元のページへ戻す。
              var dist = dx * dragFlip.signX;
              // 離した瞬間の位置をサンプルに加え、120msより古いものを捨てる。
              // 弾いてから指を止めて離した場合に、止める前の勢いで確定して
              // しまわないようにするため。
              var nowT = Date.now();
              dragFlip.samples.push({ t: nowT, x: e.changedTouches[0].clientX });
              while (dragFlip.samples.length > 1 &&
                     nowT - dragFlip.samples[0].t > 120) dragFlip.samples.shift();
              var samples = dragFlip.samples;
              var vel = 0;
              if (samples.length > 1) {
                var first = samples[0], last = samples[samples.length - 1];
                var dt = last.t - first.t;
                if (dt > 0) {
                  vel = ((last.x - first.x) * dragFlip.signX) / dt;
                }
              }
              var commitPct = window.__tateyomiDragCommitPercent;
              if (typeof commitPct !== 'number' || !isFinite(commitPct)) commitPct = 25;
              commitPct = Math.max(10, Math.min(50, commitPct));
              // 見た目上めくり切っている（進行度1）なら、感度としきい値の
              // 組み合わせにかかわらず確定する。めくり切ったページが戻るのは
              // 不自然なため。
              var commit = dragProgress(dx) >= 1 ||
                dist >= dragFlip.width * commitPct / 100 ||
                (dist > dragFlip.width * 0.04 && vel > 0.45);
              endDragFlip(commit);
              return;
            }
            // The app's edge swipe (opens the sidebar) starts at the
            // screen edge and would otherwise also turn a page.
            if (window.__tateyomiSuppressTurnUntil && Date.now() < window.__tateyomiSuppressTurnUntil) return;
            if (!window.__tateyomiPageMode) return;
            if (Math.abs(dx) >= 48) requestTurn(dirFromDx(dx), startPos);
            else turnFrom(clampPos(-target.scrollLeft), 0);
          });
          target.addEventListener('touchcancel', function(e){
            touchX = null;
            endDragFlip(false);
          });
          // ---- タップ（ページめくり）とダブルタップ（その行から読み上げ） ----
          // 長押しはテキスト選択・コピーに残すため、読み上げ開始は
          // ダブルタップにする。区別するためページめくりは少し待つ。
          var lastTapTime = 0, lastTapX = 0, lastTapY = 0;
          var pendingTurnTimer = null;
          var pendingCenterTimer = null;
          target.addEventListener('click', function(e){
            if (touchMoved) return;
            var linkEl = (e.target && e.target.closest) ? e.target.closest('a') : null;
            if (linkEl) {
              // 挿絵だけを包むリンクは、画面の大部分を占める挿絵ページで
              // タップのたびに外部ブラウザやリンク先へ飛んでしまい、
              // ページめくり・中央タップ（スライダー）と競合する。
              // 縦書き中はリンク遷移を止め、本のページとしてのタップ
              // （めくり／スライダー）として扱う。文字のあるリンクは従来通り。
              var illustOnly = !(linkEl.textContent || '').trim() &&
                linkEl.querySelector && linkEl.querySelector('img.tateyomi-illustration');
              if (!illustOnly) return;
              e.preventDefault();
            }
            // テキスト選択中／選択直後のタップではスライダーを出し入れしない。
            var selNow = window.getSelection();
            if (selNow && selNow.toString()) return;
            var now = Date.now();
            // ページめくりの待ち時間（300ms）より長くすると、めくれた後の
            // ページでダブルタップ判定になってしまうため、同じ300msにする。
            var isDouble = (now - lastTapTime < 300) &&
              Math.abs(e.clientX - lastTapX) < 60 &&
              Math.abs(e.clientY - lastTapY) < 60;
            if (isDouble) {
              lastTapTime = 0;
              if (pendingTurnTimer) { clearTimeout(pendingTurnTimer); pendingTurnTimer = null; }
              if (pendingCenterTimer) { clearTimeout(pendingCenterTimer); pendingCenterTimer = null; }
              var off = speechOffsetAtPoint(e.clientX, e.clientY);
              if (off >= 0 && window.TateYomiBridge && TateYomiBridge.onTapSpeech) {
                TateYomiBridge.onTapSpeech(off);
              }
              // ダブルタップで中途半端に付くテキスト選択は消す
              // （読み上げ位置はハイライトが1文を指す）。
              setTimeout(function(){
                var sel = window.getSelection();
                if (sel) sel.removeAllRanges();
              }, 60);
              return;
            }
            lastTapTime = now; lastTapX = e.clientX; lastTapY = e.clientY;
            var r = target.getBoundingClientRect();
            var x = e.clientX - r.left;
            // 中央タップは読書位置スライダーの表示・非表示。ダブルタップ
            // （読み上げ）と区別するため、ページめくりと同じ300ms待つ。
            if (x >= r.width * 0.33 && x <= r.width * 0.67) {
              if (pendingCenterTimer) clearTimeout(pendingCenterTimer);
              pendingCenterTimer = setTimeout(function(){
                pendingCenterTimer = null;
                if (window.TateYomiBridge && TateYomiBridge.onCenterTap) {
                  TateYomiBridge.onCenterTap();
                }
              }, 300);
              return;
            }
            if (!window.__tateyomiPageMode) return;
            var dir = 0;
            if (x < r.width * 0.33) dir = 1;
            else if (x > r.width * 0.67) dir = -1;
            if (dir !== 0) {
              if (pendingTurnTimer) clearTimeout(pendingTurnTimer);
              pendingTurnTimer = setTimeout(function(){
                pendingTurnTimer = null;
                requestTurn(dir, clampPos(-target.scrollLeft));
              }, 300);
            }
          });
          // ダブルタップした位置の文字数オフセット（本文先頭から。
          // 読書位置や読み上げチャンクと同じ座標）を求める。
          function speechOffsetAtPoint(clientX, clientY){
            if (!document.caretRangeFromPoint) return -1;
            var range = document.caretRangeFromPoint(clientX, clientY);
            if (!range || !range.startContainer || range.startContainer.nodeType !== 3) return -1;
            var caretNode = range.startContainer;
            var root = paginated ? pages[pageIndex] : target;
            if (!root || !root.contains(caretNode)) return -1;
            var base = 0;
            if (paginated) {
              for (var i = 0; i < pageIndex && i < pages.length; i++) {
                base += (pages[i].textContent || '').length;
              }
            }
            var walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, null, false);
            var pos = 0;
            var node;
            while ((node = walker.nextNode())) {
              if (node === caretNode) return base + pos + range.startOffset;
              pos += node.nodeValue.length;
            }
            return -1;
          }
          // ---- ページ分割方式（ページめくりモードの本体） ----
          // ---- True pagination (page-turn mode) ----
          // Page mode no longer scrolls one long strip (where a column
          // ends up cut at the edge whenever the offset drifts a few
          // pixels). Instead the content is split into discrete pages
          // that each fit the box exactly, and turning a page just swaps
          // which page is visible, so no column can ever be cut.
          // 元の文章には手を入れない: ページには複製だけを入れ、
          // 分割前の子ノード一覧（savedChildren）をそのまま覚えておく。
          // depaginate() は複製を全部捨てて一覧を並べ直すだけなので、
          // 複製と元の対応付けが不要で、復元時の重複・欠落が起きない。
          var paginated = false;
          var pages = [];
          var pageQueue = [];
          var savedChildren = [];
          var pageIndex = 0;
          var bgTimer = null;
          // 遅延読み込みで後から挿絵と分かった画像のURL。再分割時に
          // 元の画像がまだ読み込まれておらず寸法0でも印を付け直せるよう
          // 覚えておく（付け直せないと再分割が繰り返されてしまう）。
          var lateIllustrationSrcs = {};
          function pageOverflows(pg){ return pg.scrollWidth > pg.clientWidth + 1; }
          function makePageEl(){
            var pg = document.createElement('div');
            pg.className = 'tateyomi-page';
            target.appendChild(pg);
            return pg;
          }
          // Fill pg with as much of `block` as fits. Returns null when
          // the whole block fit, the block itself when nothing fit, or
          // a remainder clone holding the rest.
          function fillFrom(block, pg){
            var full = block.cloneNode(true);
            pg.appendChild(full);
            if (!pageOverflows(pg)) return null;
            pg.removeChild(full);
            var front = block.cloneNode(false);
            pg.appendChild(front);
            var rest = null;
            var kids = Array.prototype.slice.call(block.childNodes);
            for (var i = 0; i < kids.length; i++) {
              var u = kids[i];
              if (u.nodeType === 3) {
                var s = u.nodeValue || '';
                var t = document.createTextNode(s);
                front.appendChild(t);
                if (!pageOverflows(pg)) continue;
                var lo = 0, hi = s.length;
                while (hi - lo > 1) {
                  var mid = (lo + hi) >> 1;
                  t.nodeValue = s.slice(0, mid);
                  if (pageOverflows(pg)) hi = mid; else lo = mid;
                }
                t.nodeValue = s.slice(0, lo);
                if (lo < s.length) {
                  rest = block.cloneNode(false);
                  rest.appendChild(document.createTextNode(s.slice(lo)));
                  for (var j = i + 1; j < kids.length; j++) rest.appendChild(kids[j].cloneNode(true));
                }
                break;
              } else {
                var uc = u.cloneNode(true);
                front.appendChild(uc);
                if (!pageOverflows(pg)) continue;
                front.removeChild(uc);
                rest = block.cloneNode(false);
                rest.appendChild(u.cloneNode(true));
                for (var j2 = i + 1; j2 < kids.length; j2++) rest.appendChild(kids[j2].cloneNode(true));
                break;
              }
            }
            if (rest) {
              var frontEmpty = front.textContent.length === 0 && !front.querySelector('img,br,hr,iframe');
              if (frontEmpty) { pg.removeChild(front); return block; }
              return rest;
            }
            return null;
          }
          // 挿絵として扱う画像に印を付ける。小さいアイコン類や広告・
          // ナビ内の画像は対象外。分割前の表示サイズで判定するので、
          // paginate() で子ノードを外す前に呼ぶ。
          function markIllustrations(){
            var imgs = target.querySelectorAll('img');
            for (var i = 0; i < imgs.length; i++) {
              var img = imgs[i];
              if (img.closest && img.closest('.tateyomi-ad, .tateyomi-nav')) continue;
              var r = img.getBoundingClientRect();
              var w = Math.max(r.width, img.naturalWidth || 0, parseInt(img.getAttribute('width'), 10) || 0);
              var h = Math.max(r.height, img.naturalHeight || 0, parseInt(img.getAttribute('height'), 10) || 0);
              if (w >= 80 || h >= 80 || lateIllustrationSrcs[img.currentSrc || img.src]) {
                img.classList.add('tateyomi-illustration');
              }
            }
          }
          function isIllustrationUnit(node){
            if (!node || node.nodeType !== 1) return false;
            if (node.classList && node.classList.contains('tateyomi-illustration')) return true;
            return !!(node.querySelector && node.querySelector('img.tateyomi-illustration'));
          }
          // 挿絵を含むブロックは、挿絵だけを独立ページにできるよう
          // 子ノードの複製に展開する。元のノードには触らない
          // （復元は savedChildren の並べ直しだけで済む）。
          // figure と、挿絵だけを包むリンクはまとまりのまま扱う。
          function expandForIllustration(node){
            if (!node || node.nodeType !== 1) return [node];
            if (node.classList && (node.classList.contains('tateyomi-nav')
                || node.classList.contains('tateyomi-ad')
                || node.classList.contains('tateyomi-end-spacer'))) return [node];
            if (!isIllustrationUnit(node)) return [node];
            if (node.tagName === 'IMG' || node.tagName === 'FIGURE') return [node];
            if (node.tagName === 'A' && node.children.length === 1
                && node.children[0].tagName === 'IMG'
                && !(node.textContent || '').trim()) return [node];
            if (!node.childNodes.length) return [node];
            var out = [];
            for (var i = 0; i < node.childNodes.length; i++) {
              var parts = expandForIllustration(node.childNodes[i].cloneNode(true));
              for (var j = 0; j < parts.length; j++) out.push(parts[j]);
            }
            // 前書き／あとがきの境界線は要素自体に付いているため、展開で
            // 包みを外すと線が消えてしまう。境界側の端の断片へ引き継ぐ
            // （文字だけの断片は span で包む。元の文章は変えない）。
            function carryBoundary(cls, atEnd){
              if (!node.classList.contains(cls) || !out.length) return;
              var idx = atEnd ? out.length - 1 : 0;
              var part = out[idx];
              if (part.nodeType === 1) { part.classList.add(cls); return; }
              var wrap = document.createElement('span');
              wrap.className = cls;
              wrap.appendChild(part);
              out[idx] = wrap;
            }
            carryBoundary('tateyomi-boundary-end', true);
            carryBoundary('tateyomi-boundary-start', false);
            return out;
          }
          function buildOnePage(){
            var pg = makePageEl();
            var placed = false;
            var guard = 0;
            while (pageQueue.length && guard++ < 10000) {
              var node = pageQueue[0];
              // 挿絵は独立した1ページにする。前の本文が載っている
              // ページには入れず、挿絵だけのページを作って終わる。
              if (isIllustrationUnit(node)) {
                if (placed) break;
                pg.appendChild(node.cloneNode(true));
                pageQueue.shift();
                placed = true;
                break;
              }
              if (node.nodeType === 3) {
                var s0 = node.nodeValue || '';
                if (!s0) { pageQueue.shift(); continue; }
                var t0 = document.createTextNode(s0);
                pg.appendChild(t0);
                if (!pageOverflows(pg)) { pageQueue.shift(); placed = true; continue; }
                var lo0 = 0, hi0 = s0.length;
                while (hi0 - lo0 > 1) {
                  var mid0 = (lo0 + hi0) >> 1;
                  t0.nodeValue = s0.slice(0, mid0);
                  if (pageOverflows(pg)) hi0 = mid0; else lo0 = mid0;
                }
                // 空ページでも1文字も入らない（極端に狭い等）と、空ページを
                // 無限に作ってしまう。最低1文字は載せて必ず前進させる。
                if (lo0 === 0 && !placed) lo0 = 1;
                t0.nodeValue = s0.slice(0, lo0);
                if (lo0 > 0) placed = true;
                if (lo0 < s0.length) {
                  pageQueue[0] = document.createTextNode(s0.slice(lo0));
                } else {
                  pageQueue.shift();
                }
                break;
              }
              if (node.nodeType === 1 && node.childNodes.length > 0) {
                var restB = fillFrom(node, pg);
                if (restB === null) { pageQueue.shift(); placed = true; continue; }
                if (restB === node) {
                  if (!placed) {
                    // 空ページでも先頭の子要素が入らない入れ子ブロック
                    // （例: 前書き／あとがきの div の中の長い p）。
                    // ブロック丸ごと載せると溢れた分が切り捨てられて
                    // 二度と表示されないので、子ノードの複製に展開して
                    // 詰め直す。元のノードには触らない（復元は
                    // savedChildren の並べ直しだけで済む）。
                    var clones = [];
                    for (var ci = 0; ci < node.childNodes.length; ci++) {
                      clones.push(node.childNodes[ci].cloneNode(true));
                    }
                    pageQueue.splice.apply(pageQueue, [0, 1].concat(clones));
                    continue;
                  }
                  break;
                }
                pageQueue[0] = restB;
                placed = true;
                break;
              }
              // Atomic node (empty element, comment, ...).
              pg.appendChild(node);
              if (pageOverflows(pg)) {
                pg.removeChild(node);
                if (!placed) { pg.appendChild(node); pageQueue.shift(); }
                break;
              }
              pageQueue.shift();
              placed = true;
            }
            return pg;
          }
          function ensurePage(i){
            var guard = 0;
            while (pages.length <= i && pageQueue.length && guard++ < 500) {
              pages.push(buildOnePage());
            }
          }
          function showPage(i){
            if (i < 0) i = 0;
            ensurePage(i);
            if (i >= pages.length) i = pages.length - 1;
            if (i < 0 || !pages.length) return;
            pageIndex = i;
            for (var k = 0; k < pages.length; k++) {
              pages[k].style.display = (k === i) ? 'block' : 'none';
            }
            window.__tateyomiPageIndex = i;
            kickBg();
            reportPos();
          }
          function navPage(dir){
            var dest = pageIndex + dir;
            if (dest < 0) return;
            ensurePage(dest);
            if (dest >= pages.length) {
              if (pageQueue.length) return;
              dest = pages.length - 1;
            }
            if (dest !== pageIndex && dest >= 0) showPage(dest);
          }
          function kickBg(){
            if (bgTimer || !paginated) return;
            bgTimer = setTimeout(function(){
              bgTimer = null;
              if (!paginated || !pageQueue.length) return;
              var want = pages.length + 4;
              var g = 0;
              while (pages.length < want && pageQueue.length && g++ < 50) {
                pages.push(buildOnePage());
              }
              if (pageQueue.length) kickBg();
            }, 40);
          }
          function paginate(){
            // 読み上げハイライトは元のノードに残さない（複製へ持ち込まない）。
            clearSpeechHighlight();
            // 再分割（リサイズ・全画面切替・文字サイズ変更・再適用）では
            // 読んでいたページを引き継ぐ。無条件に先頭へ戻すと、表示が
            // 振り出しに戻るうえ保存済み位置まで先頭で上書きされる。
            var keepPos = currentPos();
            if (!keepPos || keepPos === 'C0') keepPos = window.__tateyomiLastPos || keepPos;
            // サイズが取れない瞬間（全画面切替や広告の遅延表示で
            // レイアウトが揺れている間）に分割を解いてしまうと、
            // その後ページ方式に戻れず先頭表示のままになる。
            // 解く前に確かめ、取れなければ今のページをそのまま残す。
            if (!target.clientWidth || !target.clientHeight) return;
            // 挿絵の高さ上限を今のボックス実高さに合わせる（本文だけ
            // モードでは余白はボックスの外側、通常モードでは内側の余白）。
            var mgn = window.__tateyomiMargins || { t: 16, b: 16 };
            var padTB = target.classList.contains('tateyomi-reader') ? 0 : (mgn.t + mgn.b);
            target.style.setProperty('--tateyomi-illust-max-h',
              Math.max(target.clientHeight - padTB, 120) + 'px');
            if (paginated) depaginate();
            // 分割前の子ノード一覧をそのまま覚えておく（復元はこれを並べ直すだけ）。
            savedChildren = Array.prototype.slice.call(target.childNodes);
            markIllustrations();
            pageQueue = [];
            for (var qi = 0; qi < savedChildren.length; qi++) {
              var parts = expandForIllustration(savedChildren[qi]);
              for (var qj = 0; qj < parts.length; qj++) pageQueue.push(parts[qj]);
            }
            for (var i = 0; i < savedChildren.length; i++) target.removeChild(savedChildren[i]);
            pages = [];
            pageIndex = 0;
            target.style.setProperty('overflow', 'hidden', 'important');
            paginated = true;
            window.__tateyomiPages = {};
            ensurePage(2);
            suppressPosReport = true;
            showPage(0);
            suppressPosReport = false;
            if (keepPos && keepPos !== 'P0' && keepPos !== 'C0' && window.__tateyomiSetPos) {
              window.__tateyomiSetPos(keepPos);
            }
            kickBg();
          }
          function depaginate(){
            if (!paginated) return;
            if (bgTimer) { clearTimeout(bgTimer); bgTimer = null; }
            paginated = false;
            // 分割中にサイト側が本文へ直接追加したノード（遅延広告など）は
            // 消さずに残す。それ以外（ページ要素と複製）は全部捨てる。
            var extras = [];
            for (var i = 0; i < target.childNodes.length; i++) {
              var ch = target.childNodes[i];
              if (ch.className !== 'tateyomi-page' && savedChildren.indexOf(ch) < 0) extras.push(ch);
            }
            while (target.firstChild) target.removeChild(target.firstChild);
            // 分割前の子ノードをそのまま並べ直す。これが復元の全て。
            for (var j = 0; j < savedChildren.length; j++) target.appendChild(savedChildren[j]);
            for (var k = 0; k < extras.length; k++) target.appendChild(extras[k]);
            savedChildren = [];
            target.style.removeProperty('overflow');
            pages = [];
            pageQueue = [];
            window.__tateyomiPages = null;
          }
          function repaginate(){
            // 何らかの理由で分割が解けたままになっていても、ページ方式
            // ならここで分割し直して位置を戻す。
            if (paginated || window.__tateyomiPageMode) paginate();
          }
          // 遅延読み込みの画像は、分割時点では寸法0で挿絵判定を
          // すり抜け、後から大きくなって本文ページの中で見切れる。
          // 読み込み完了で初めて挿絵と分かったら、スクロール方式では
          // その場で印を付け、ページ方式では位置を保ったまま再分割して
          // 独立ページにする。再分割は paginate() が現在位置を引き継ぐ
          // ので先頭には飛ばない。連続する読み込みはまとめて1回にする。
          var illustLoadTimer = null;
          target.addEventListener('load', function(e){
            var img = e.target;
            if (!img || img.tagName !== 'IMG') return;
            if (img.classList.contains('tateyomi-illustration')) return;
            if (img.closest && img.closest('.tateyomi-ad, .tateyomi-nav')) return;
            var r = img.getBoundingClientRect();
            var w = Math.max(r.width, img.naturalWidth || 0,
              parseInt(img.getAttribute('width'), 10) || 0);
            var h = Math.max(r.height, img.naturalHeight || 0,
              parseInt(img.getAttribute('height'), 10) || 0);
            if (w < 80 && h < 80) return;
            lateIllustrationSrcs[img.currentSrc || img.src] = true;
            if (!paginated) { img.classList.add('tateyomi-illustration'); return; }
            if (illustLoadTimer) clearTimeout(illustLoadTimer);
            var fireRepaginate = function(){
              illustLoadTimer = null;
              // ドラッグめくりの最中に分割し直さない。
              if (dragFlip) {
                illustLoadTimer = setTimeout(fireRepaginate, 500);
                return;
              }
              if (paginated) repaginate();
            };
            illustLoadTimer = setTimeout(fireRepaginate, 300);
          }, true);
          // ---- ハーメルンの脚注（《ref》タグ） ----
          // 本文中の「*1」等のマーカー（a.footnote_link、href="#fn_…"）を
          // タップ／長押しすると、サイト側は脚注文のポップアップを出す。
          // しかしその配置は横書き前提で、縦書きの本文内では1列のまま
          // 画面の外へ伸びて見切れてしまう（田中報告、2026-12-21）。
          // そこで縦書き中はマーカーの操作をアプリ側で受け止め、脚注一覧
          // 側（.footnote_line の中の id="fn_…" の戻りリンクの親）の文を
          // 複製して、画面下部の横書きシートで表示する。元の文章や
          // 脚注一覧自体には手を入れない。脚注文が見つからない場合は
          // 何もせずサイト側の従来動作に任せる。
          // ページ分割中は元の子ノードが DOM から外れて savedChildren に
          // あり、脚注一覧の複製もまだ組み立てられていないページにある
          // ことがあるため、文書内と savedChildren の両方を探す。
          var footnotePop = null;
          function closeFootnote(){
            if (footnotePop) footnotePop.classList.remove('tateyomi-footnote-open');
            // サイト側ポップアップを隠す印はシート表示中だけに限る。
            // 残すと、後で文の取れない脚注までサイト側表示ごと
            // 消えてしまう（fail open の原則）。
            document.documentElement.classList.remove('tateyomi-footnote-on');
          }
          function footnoteLine(id){
            // 候補は全部集めて、最も文の長いものを採る。ページ分割の
            // 複製では脚注行がページ境界で割れて「*1：」だけの断片に
            // なることがあり（実機報告 2026-12-21）、文書内の断片を
            // 先に掴むと脚注文が欠けてしまう。元の行（savedChildren
            // 側）が残っていればそちらが長くなる。
            var best = null, bestLen = -1;
            function consider(el){
              if (!el || el.id !== id) return;
              var p = (el.closest ? el.closest('.footnote_line') : null)
                || el.parentElement || el;
              // 表形式の脚注一覧では .footnote_line が「*1：」だけの
              // セルで、脚注文は隣のセルにある。その場合は行全体の
              // 長さで比べ、隣セルも含めて拾えるようにする。
              var len = (p.textContent || '').length;
              if ((p.tagName === 'TD' || p.tagName === 'TH') && p.parentElement) {
                len = Math.max(len, (p.parentElement.textContent || '').length);
              }
              if (len > bestLen) { best = p; bestLen = len; }
            }
            for (var i = 0; i < savedChildren.length; i++) {
              var root = savedChildren[i];
              if (!root || root.nodeType !== 1) continue;
              consider(root);
              if (root.querySelectorAll) {
                root.querySelectorAll('a[id]').forEach(consider);
              }
            }
            document.querySelectorAll('a[id]').forEach(consider);
            return best;
          }
          // 脚注文を組み立てて返す。文が取れなければ null。
          // 表示だけでなく、サイト側ポップアップを止めてよいかの
          // 判定（hover／タッチ開始）にも使う。取れない脚注では
          // サイト側表示を止めない（fail open）。
          function buildFootnoteBody(marker){
            var href = marker.getAttribute('href') || '';
            if (href.charAt(0) !== '#') return null;
            var node = footnoteLine(href.substring(1));
            if (!node) return null;
            // 先に脚注文を組み立て、文が取れたときだけシートを出す。
            // 取れなかった場合はサイト側の従来表示に任せ、空のシートで
            // 脚注そのものを潰さない（実機報告 2026-12-21）。
            var body = document.createElement('div');
            body.className = 'tateyomi-footnote-body';
            // 脚注一覧の行を複製し、戻りリンク（*1：）だけ除いて移す。
            // ルビやリンク等の装飾はそのまま残る。
            var clone = node.cloneNode(true);
            clone.querySelectorAll('a.footnote_link, a[href^="#f_"]').forEach(function(a){ a.remove(); });
            while (clone.firstChild) body.appendChild(clone.firstChild);
            // 表形式では脚注文が隣のセルに、段落形式でも次の要素に
            // 分かれていることがある。行自体に文が無い（「：」だけ等）
            // ときは、次の脚注行が来るまで後続の要素も複製して足す。
            var ownText = (body.textContent || '').replace(/[\s：:]/g, '');
            if (!ownText || node.tagName === 'TD' || node.tagName === 'TH') {
              var sib = node.nextElementSibling;
              var guard = 0;
              while (sib && guard++ < 4) {
                if (sib.classList && sib.classList.contains('footnote_line')) break;
                if (sib.tagName === 'HR') break;
                if (sib.querySelector &&
                    sib.querySelector('a.footnote_link[id^="fn_"]')) break;
                body.appendChild(sib.cloneNode(true));
                sib = sib.nextElementSibling;
              }
            }
            // 先頭に残る区切りの「：」は落とす（ラベル側に *1 が出る）。
            if (body.firstChild && body.firstChild.nodeType === 3) {
              body.firstChild.nodeValue =
                (body.firstChild.nodeValue || '').replace(/^\s*[：:]\s*/, '');
            }
            if (!/[^\s：:]/.test(body.textContent || '')) return null;
            return body;
          }
          function showFootnote(marker){
            var body = buildFootnoteBody(marker);
            if (!body) return false;
            if (!footnotePop || !document.body.contains(footnotePop)) {
              footnotePop = document.createElement('div');
              footnotePop.className = 'tateyomi-footnote-pop';
              document.body.appendChild(footnotePop);
            }
            footnotePop.innerHTML = '';
            var closeBtn = document.createElement('button');
            closeBtn.type = 'button';
            closeBtn.className = 'tateyomi-footnote-close';
            closeBtn.textContent = '✕';
            closeBtn.setAttribute('aria-label', '脚注を閉じる');
            closeBtn.addEventListener('click', function(e){
              e.preventDefault(); e.stopPropagation(); closeFootnote();
            });
            var label = document.createElement('div');
            label.className = 'tateyomi-footnote-label';
            label.textContent = (marker.textContent || '').trim();
            footnotePop.appendChild(closeBtn);
            if (label.textContent) footnotePop.appendChild(label);
            footnotePop.appendChild(body);
            footnotePop.scrollTop = 0;
            footnotePop.classList.add('tateyomi-footnote-open');
            // サイト側ポップアップが遅れて出ても重ならないよう印を付ける。
            document.documentElement.classList.add('tateyomi-footnote-on');
            return true;
          }
          // イベント対象が本文中の脚注マーカーなら、そのリンクを返す。
          // 脚注一覧側の戻りリンク（href="#f_…"）はマーカーではない。
          function footnoteMarker(e){
            if (!target.classList.contains('tateyomi-main')) return null;
            var t = e.target;
            if (!t || !t.closest) return null;
            var a = t.closest('a.footnote_link, a[href^="#fn_"], a[href^="#f_"]');
            if (!a || !target.contains(a)) return null;
            if ((a.getAttribute('href') || '').indexOf('#fn_') !== 0) return null;
            if (a.closest('.footnote_line')) return null;
            return a;
          }
          // 脚注一覧側の戻りリンク（*1：、href="#f_…"）は、ページ分割中は
          // ブラウザのフラグメント移動では隠れたページへ飛べないため、
          // マーカーのあるページを表示して戻る。スクロール方式では
          // 従来の移動が効くので手を入れない。
          function footnoteBacklink(e){
            if (!paginated || !target.classList.contains('tateyomi-main')) return null;
            var t = e.target;
            if (!t || !t.closest) return null;
            var a = t.closest('a.footnote_link, a[href^="#fn_"], a[href^="#f_"]');
            if (!a || !target.contains(a)) return null;
            if ((a.getAttribute('href') || '').indexOf('#f_') !== 0) return null;
            return a;
          }
          function goToFootnoteMarker(id){
            for (var idx = 0; idx < 10000; idx++) {
              ensurePage(idx);
              if (idx >= pages.length) return false;
              var links = pages[idx].querySelectorAll('a.footnote_link');
              for (var i = 0; i < links.length; i++) {
                if (links[i].id === id) { showPage(idx); return true; }
              }
              if (!pageQueue.length && idx >= pages.length - 1) return false;
            }
            return false;
          }
          document.addEventListener('click', function(e){
            var marker = footnoteMarker(e);
            if (marker) {
              if (showFootnote(marker)) { e.preventDefault(); e.stopPropagation(); }
              return;
            }
            var back = footnoteBacklink(e);
            if (back) {
              var id = (back.getAttribute('href') || '').substring(1);
              if (goToFootnoteMarker(id)) { e.preventDefault(); e.stopPropagation(); }
              return;
            }
            // シートの外をタップしたら閉じる。そのタップでページが
            // めくれてしまわないよう、閉じる操作として受け止める。
            if (footnotePop && footnotePop.classList.contains('tateyomi-footnote-open')) {
              if (e.target && footnotePop.contains(e.target)) return;
              closeFootnote();
              e.preventDefault(); e.stopPropagation();
            }
          }, true);
          // 長押しでも脚注を出せるようにする（長押しのリンクプレビューや
          // テキスト選択がマーカー上で始まるのも防ぐ）。
          document.addEventListener('contextmenu', function(e){
            var marker = footnoteMarker(e);
            if (marker && showFootnote(marker)) {
              e.preventDefault(); e.stopPropagation();
            }
          }, true);
          // サイト側ポップアップは hover でも出るため、マーカー上の
          // hover／タッチ開始はサイト側へ渡さない。タップ自体は上の
          // click で受けてシートを出す。preventDefault はしないので
          // スクロール開始やクリック生成は妨げない。
          ['mouseover', 'mouseenter', 'touchstart'].forEach(function(type){
            document.addEventListener(type, function(e){
              var m = footnoteMarker(e);
              // 文が取れる脚注だけサイト側へ渡さない。取れない場合は
              // hover でもサイト本来の表示に任せる（fail open）。
              if (m && buildFootnoteBody(m)) e.stopPropagation();
            }, true);
          });
          window.__tateyomiCloseFootnote = closeFootnote;
          // ---- 読み上げ用の本文抽出 ----
          // 元のノード（分割中は savedChildren、そうでなければ本文の子ノード）を
          // たどって段落テキストを集める。段落テキストは元の文字と1対1に保つ
          // （空白を詰めたりしない）ことで、段落内の位置がそのまま本文全体の
          // 文字数オフセットに換算できる。ルビの読み（rt/rp）は同じ文字数の
          // 空白に置き換えて座標をずらさない。広告・前へ/次へボタン等は
          // 段落の区切りにして読み飛ばす（次の段落の開始オフセットで吸収）。
          // 戻り値は JSON 文字列: {next: 次の話URL, paras: [{t: 段落, o: 開始オフセット}]}
          function extractSpeech(){
            var roots = paginated ? savedChildren
              : Array.prototype.slice.call(target.childNodes);
            var paras = [];
            var offset = 0;
            var buf = '';
            var bufStart = -1; // buf 先頭文字の本文全体でのオフセット
            function flush(){
              var idx = buf.search(/\S/);
              if (idx >= 0) paras.push({ t: buf.slice(idx), o: bufStart + idx });
              buf = ''; bufStart = -1;
            }
            function walk(node){
              if (node.nodeType === 3) {
                var s = node.nodeValue || '';
                if (!buf) bufStart = offset;
                buf += s;
                offset += s.length;
                return;
              }
              if (node.nodeType !== 1) return; // コメント等は textContent に含まれない
              var tag = node.tagName;
              var cls = (typeof node.className === 'string') ? node.className : '';
              if (tag === 'RT' || tag === 'RP') {
                var rtLen = (node.textContent || '').length;
                if (!buf) bufStart = offset;
                buf += Array(rtLen + 1).join(' ');
                offset += rtLen;
                return;
              }
              if (tag === 'SCRIPT' || tag === 'STYLE' || tag === 'IFRAME' || tag === 'INS' ||
                  cls.indexOf('tateyomi-nav') >= 0 || cls.indexOf('tateyomi-ad') >= 0 ||
                  cls.indexOf('tateyomi-end-spacer') >= 0) {
                flush();
                offset += (node.textContent || '').length;
                return;
              }
              if (tag === 'BR') { flush(); return; }
              var isBlock = /^(P|DIV|H1|H2|H3|H4|H5|H6|LI|BLOCKQUOTE|SECTION|ARTICLE|TABLE|TR|HR)$/.test(tag);
              if (isBlock) flush();
              for (var i = 0; i < node.childNodes.length; i++) walk(node.childNodes[i]);
              if (isBlock) flush();
            }
            for (var i = 0; i < roots.length; i++) walk(roots[i]);
            flush();
            // 次の話へのリンク（本文の外にあるサイト側のもの。本文だけ
            // モードで隠れていても DOM には残っている）。
            var nextHref = '';
            document.querySelectorAll('a').forEach(function(a){
              if (nextHref || target.contains(a)) return;
              var t = a.textContent || '';
              if ((t.indexOf('次へ') >= 0 || t.indexOf('次の話') >= 0) && a.href) nextHref = a.href;
            });
            if (!nextHref) {
              var nb = target.querySelectorAll('.tateyomi-nav-btn');
              for (var j = 0; j < nb.length; j++) {
                if (nb[j].textContent === '次へ') nextHref = nb[j].href;
              }
            }
            return JSON.stringify({ next: nextHref, paras: paras });
          }
          window.__tateyomiExtractSpeech = extractSpeech;
          // ---- 読み上げ中のハイライト ----
          // offset/length は extractSpeech と同じ座標（本文先頭からの文字数）。
          // 表示中のページ（分割時）か本文全体（スクロール時）の中で、範囲と
          // 重なるテキストを span.tateyomi-speech-hl で包む。元の文章の内容は
          // 変えず、表示だけを変える。消すときは包みを解いて元に戻す。
          function clearSpeechHighlight(){
            var marks = target.querySelectorAll('.tateyomi-speech-hl');
            for (var i = 0; i < marks.length; i++) {
              var m = marks[i];
              var parent = m.parentNode;
              if (!parent) continue;
              while (m.firstChild) parent.insertBefore(m.firstChild, m);
              parent.removeChild(m);
              parent.normalize();
            }
          }
          function highlightSpeech(offset, length){
            clearSpeechHighlight();
            if (!length || length <= 0) return;
            var root = target;
            var base = 0;
            if (paginated) {
              // 読んでいる部分が必ず画面に入るよう、チャンクを含む
              // ページが表示されていなければそのページへ移動する。
              var acc = 0;
              for (var i = 0; i < pageIndex && i < pages.length; i++) {
                acc += (pages[i].textContent || '').length;
              }
              var curLen = pages[pageIndex] ? (pages[pageIndex].textContent || '').length : 0;
              if (offset < acc || offset >= acc + curLen) {
                window.__tateyomiSetPos('C' + offset);
                acc = 0;
                for (var i2 = 0; i2 < pageIndex && i2 < pages.length; i2++) {
                  acc += (pages[i2].textContent || '').length;
                }
              }
              root = pages[pageIndex];
              if (!root) return;
              base = acc;
            }
            var start = offset - base;
            var end = start + length;
            if (end <= 0) return;
            if (start < 0) start = 0;
            var walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, null, false);
            var nodes = [];
            var pos = 0;
            var node;
            while ((node = walker.nextNode())) {
              var len = node.nodeValue.length;
              if (pos + len > start && pos < end) nodes.push({ node: node, from: pos, len: len });
              pos += len;
              if (pos >= end) break;
            }
            var firstSpan = null;
            for (var j = 0; j < nodes.length; j++) {
              var item = nodes[j];
              var s = Math.max(0, start - item.from);
              var e = Math.min(item.len, end - item.from);
              if (e <= s) continue;
              var textNode = item.node;
              if (e < textNode.nodeValue.length) textNode.splitText(e);
              var mid = (s > 0) ? textNode.splitText(s) : textNode;
              var span = document.createElement('span');
              span.className = 'tateyomi-speech-hl';
              mid.parentNode.insertBefore(span, mid);
              span.appendChild(mid);
              if (!firstSpan) firstSpan = span;
            }
            // スクロール方式では、ハイライトが画面内に入るよう位置を合わせる
            // （文字数割合でのジャンプだけではずれることがあるため）。
            if (!paginated && firstSpan) {
              var tr = target.getBoundingClientRect();
              var sr = firstSpan.getBoundingClientRect();
              if (sr.left < tr.left) {
                target.scrollLeft += (sr.left - tr.left - 8);
              } else if (sr.right > tr.right) {
                target.scrollLeft += (sr.right - tr.right + 8);
              }
            }
          }
          window.__tateyomiHighlightSpeech = highlightSpeech;
          window.__tateyomiClearSpeechHighlight = clearSpeechHighlight;
          target.__tateyomiFns = {
            turn: window.__tateyomiTurn,
            info: window.__tateyomiPageTurnInfo,
            jump: window.__tateyomiJumpTo,
            reportPos: window.__tateyomiReportPos,
            getPos: window.__tateyomiGetPos,
            progress: window.__tateyomiProgress,
            setPos: window.__tateyomiSetPos,
            fitPaging: fitPaging,
            paginate: paginate,
            depaginate: depaginate,
            repaginate: repaginate,
            extractSpeech: extractSpeech,
            highlightSpeech: highlightSpeech,
            clearSpeechHighlight: clearSpeechHighlight,
            closeFootnote: closeFootnote
          };
          fitPaging();
        }
        // Re-expose the pager functions on every apply: DISABLE nulls
        // them, and the binding block above runs only once per element,
        // so without this an OFF -> ON cycle on the same page would
        // leave volume keys and the flip animation dead until a reload.
        if (target.__tateyomiFns) {
          var tyF = target.__tateyomiFns;
          window.__tateyomiTurn = tyF.turn;
          window.__tateyomiPageTurnInfo = tyF.info;
          window.__tateyomiJumpTo = tyF.jump;
          window.__tateyomiReportPos = tyF.reportPos;
          window.__tateyomiGetPos = tyF.getPos;
          window.__tateyomiProgress = tyF.progress;
          window.__tateyomiSetPos = tyF.setPos;
          window.__tateyomiFitPaging = tyF.fitPaging;
          window.__tateyomiPaginate = tyF.paginate;
          window.__tateyomiDepaginate = tyF.depaginate;
          window.__tateyomiRepaginate = tyF.repaginate;
          window.__tateyomiExtractSpeech = tyF.extractSpeech;
          window.__tateyomiHighlightSpeech = tyF.highlightSpeech;
          window.__tateyomiClearSpeechHighlight = tyF.clearSpeechHighlight;
          window.__tateyomiCloseFootnote = tyF.closeFootnote;
        }
        if (window.__tateyomiFitPaging) window.__tateyomiFitPaging();
        if (window.__tateyomiPageMode) {
          if (window.__tateyomiPaginate) window.__tateyomiPaginate();
        } else if (window.__tateyomiDepaginate) {
          window.__tateyomiDepaginate();
        }
        // Do NOT scrollIntoView here: with vertical-rl it jumps to the
        // END of the text (leftmost columns). Start at the first column.
        target.scrollLeft = 0;
        // 再適用だった場合は、適用前の読書位置へ戻す（初回適用では
        // keepPosOnApply は空で、Kotlin 側の保存位置復元に任せる）。
        if (keepPosOnApply && keepPosOnApply !== 'P0' && keepPosOnApply !== 'C0' && window.__tateyomiSetPos) {
          window.__tateyomiSetPos(keepPosOnApply);
        }
        window.__tateyomiTarget = target;
        // 戻り値は診断用の文字列（どの要素を掴んだか）。Kotlin側は現在参照していない。
        return 'applied:' + (target.id || target.className)
          + '|t:' + (titleEl ? 1 : 0) + '|m:' + (maeEl ? 1 : 0) + '|a:' + (atoEl ? 1 : 0)
          + '|tsel:' + describe(titleEl) + '|msel:' + describe(maeEl) + '|asel:' + describe(atoEl)
          + '|ttxt:' + snippet(titleEl) + '|mtxt:' + snippet(maeEl) + '|atxt:' + snippet(atoEl)
          + '|site:' + (isHameln ? 'hameln' : 'other');
      }
      // No novel body on this page (home / ranking / list page, ...):
      // apply nothing and drop the injected style again.
      var st = document.getElementById('tateyomi-style'); if (st) st.remove();
      return 'no-body';
    })();
    """.trimIndent()

    /**
     * Reader mode ("本文だけ"): move the body element directly under <body>,
     * hide everything else, and make the body element a fixed full-viewport
     * horizontal scroller starting at the first column.
     * This is a separate, user-requested mode; normal mode never hides ads.
     * In reader mode, ad iframes/ins inside the body are hidden too, so only text remains.
     * Vertical styling (style id 'tateyomi-style') is untouched, so exiting reader
     * mode only removes 'tateyomi-reader-style' and the hidden/ancestor classes.
     */
    const val ENTER_READER: String = """
    (function(){
      var target = window.__tateyomiTarget || document.querySelector('.tateyomi-main');
      if (!target) return 'no-target';
      if (window.__tateyomiReaderSaved) return 'already';
      // 読んでいた位置を覚えておき、入場後の再分割・再配置のあとで戻す
      // （モードを切り替えても読み位置が先頭に戻らないように）。
      var keepPos = window.__tateyomiGetPos ? window.__tateyomiGetPos() : '';
      // Pagination rearranges the body's children; restore them first
      // and re-paginate at the end with the reader geometry.
      if (window.__tateyomiDepaginate) window.__tateyomiDepaginate();
      // The reader box is sized by its own class (full viewport); drop the
      // inline height stamped by normal mode's fitHeight.
      target.style.removeProperty('top');
      target.style.removeProperty('height');
      target.style.removeProperty('max-height');
      target.classList.add('tateyomi-reader');
      // Find the page's own prev/next episode links (outside the body) before
      // anything is moved or hidden, to reuse their URLs in reader mode.
      var prevHref = null, nextHref = null;
      document.querySelectorAll('a').forEach(function(a){
        if (target.contains(a)) return;
        var t = a.textContent || '';
        // Narou: 次へ / 前へ. Hameln: 次の話 / 前の話.
        if (!nextHref && (t.indexOf('次へ') >= 0 || t.indexOf('次の話') >= 0) && a.href) nextHref = a.href;
        if (!prevHref && (t.indexOf('前へ') >= 0 || t.indexOf('前の話') >= 0) && a.href) prevHref = a.href;
      });
      // Remember the exact original position so EXIT can restore the node.
      var ph = document.createComment('tateyomi-reader-placeholder');
      target.parentNode.insertBefore(ph, target);
      window.__tateyomiReaderSaved = { target: target, placeholder: ph };
      // In reader mode, ads inside the body are hidden too (text only).
      // Existing ones get the class (their wrapper goes too); ones added
      // after entry are covered by the stylesheet rule below, which also
      // reaches pagination clones. Our own elements never use iframe/ins,
      // and illustrations (img) are not matched.
      target.querySelectorAll('iframe, ins').forEach(function(ad){
        ad.classList.add('tateyomi-hidden');
        if (ad.parentElement) ad.parentElement.classList.add('tateyomi-hidden');
      });
      // Move the body element to be a direct child of <body>, then hide all
      // other top-level elements. The body element itself becomes a fixed,
      // full-viewport horizontal scroller, so ancestor layouts cannot clip it
      // (v0.3 hid siblings in place and the text overflow was clipped).
      document.body.appendChild(target);
      // Add prev/next buttons at the very beginning (right side in vertical
      // writing) and at the very end (left side) of the body text.
      // サイト側のしおり／ブックマーク追加要素を探しておく。本文だけ
      // モードではサイト側UIが隠れるので、前へ／次への間に置いた
      // ボタンからその要素を押して、サイトの機能でしおりを挟む。
      // スマホ表示ではアイコンだけ（文字なし）のことがあるので、
      // 文字・title・aria-label・alt・class・id・href まで見る。
      function findBookmarkEl(){
        // ハーメルンのしおりは href="javascript:siori_form.submit()" の
        // フォーム送信リンク（実サイト確認 2026-12-28）。まずこれを探す。
        var direct = document.querySelector('a[href="javascript:siori_form.submit()"]');
        if (direct && !target.contains(direct)) return direct;
        var best = null, bestScore = 0;
        document.querySelectorAll('a, button, input, div, span, li, [role="button"], [onclick]').forEach(function(el){
          if (target.contains(el)) return;
          if (el.closest && el.closest('.tateyomi-nav')) return;
          var text = ((el.textContent || '') + ' ' + (el.value || '')).trim();
          var attrs = [el.title || '', el.getAttribute('aria-label') || '',
                       el.getAttribute('alt') || '', el.className || '', el.id || '',
                       el.href || el.getAttribute('href') || ''].join(' ');
          var imgAlt = '';
          var img = el.querySelector ? el.querySelector('img') : null;
          if (img) imgAlt = (img.alt || '') + ' ' + (img.title || '');
          var score = 0;
          if (/しおりを挟む|しおりを挿む|しおりを追加|ブックマークに追加/.test(text)) score = 100;
          else if (/しおり|ブックマーク/.test(text) && text.length <= 20) score = 80;
          else if (/しおり|ブックマーク/.test(attrs + ' ' + imgAlt)) score = 60;
          else if (/siori|shiori|bookmark/i.test(attrs)) score = 40;
          // div/span のラベル自体が一致した場合は、押せる親要素を優先する
          if (score > 0 && el.closest) {
            var clickable = el.closest('a, button, [role="button"], [onclick]');
            if (clickable && !target.contains(clickable)) el = clickable;
          }
          if (score > bestScore) { bestScore = score; best = el; }
        });
        return best;
      }
      // サイト側しおり要素の表示テキストをそのまま使う。
      // 文言をこちらで持つと、サイト側の変更に追従できないため。
      function siteBookmarkLabel(doc){
        doc = doc || document;
        var link = doc.querySelector('a[href="javascript:siori_form.submit()"]');
        if (!link) return '';
        var text = (link.textContent || '').trim();
        if (text) return text;
        // アイコン表示ではラベルがリンクの外（親や兄弟）にある
        var scope = link.parentElement;
        for (var depth = 0; scope && depth < 3; depth++) {
          var t = (scope.textContent || '').trim();
          if (t && t.length <= 20) return t;
          scope = scope.parentElement;
        }
        return '';
      }
      function makeNav(){
        if (!prevHref && !nextHref) return null;
        var nav = document.createElement('div');
        nav.className = 'tateyomi-nav';
        if (prevHref) { var p = document.createElement('a'); p.href = prevHref; p.textContent = '前へ'; p.className = 'tateyomi-nav-btn'; nav.appendChild(p); }
        // なろうは自動栞なので、しおりボタンはハーメルンだけに出す
        if (location.hostname.indexOf('syosetu.org') < 0) {
          if (nextHref) { var n2 = document.createElement('a'); n2.href = nextHref; n2.textContent = '次へ'; n2.className = 'tateyomi-nav-btn'; nav.appendChild(n2); }
          ['touchstart', 'touchmove', 'touchend'].forEach(function(type){
            nav.addEventListener(type, function(ev){ ev.stopPropagation(); }, { passive: true });
          });
          return nav;
        }
        var b = document.createElement('a');
        b.href = '#';
        b.textContent = siteBookmarkLabel() || 'しおり';
        b.className = 'tateyomi-nav-btn tateyomi-bookmark-btn';
        // 実際の送信は下の委譲ハンドラで行う。ページ分割方式では
        // ナビが複製されてページに入るため、要素に直接付けた
        // リスナーは複製先では効かない。
        nav.appendChild(b);
        if (nextHref) { var n = document.createElement('a'); n.href = nextHref; n.textContent = '次へ'; n.className = 'tateyomi-nav-btn'; nav.appendChild(n); }
        // ナビ上のタップでページめくりが誤発動しないよう伝播を止める
        ['touchstart', 'touchmove', 'touchend'].forEach(function(type){
          nav.addEventListener(type, function(ev){ ev.stopPropagation(); }, { passive: true });
        });
        return nav;
      }
      // しおりボタンの送信（委譲）。ページ分割で複製されたナビでも効く。
      // フォーム送信だとページ全体が再読み込みされるので、fetch で
      // 同じ内容を送り、ボタンの表示だけ切り替える。もう一度押すと
      // サイト側と同じく解除になる想定。
      if (!window.__tateyomiBookmarkBound) {
        window.__tateyomiBookmarkBound = true;
        document.addEventListener('click', function(ev){
          var btn = ev.target && ev.target.closest ?
            ev.target.closest('.tateyomi-bookmark-btn') : null;
          if (!btn) return;
          ev.preventDefault();
          ev.stopPropagation();
          if (btn.dataset.busy) return;
          var form = (document.forms && document.forms['siori_form']) ||
            document.querySelector('form[name="siori_form"]');
          if (!form) {
            btn.textContent = 'サイトのしおりが見つかりません';
            return;
          }
          function setBookmarkLabel(text){
            if (!text) return;
            document.querySelectorAll('.tateyomi-bookmark-btn').forEach(function(el){
              el.textContent = text;
            });
          }
          btn.dataset.busy = '1';
          btn.style.opacity = '0.5';
          var action = form.getAttribute('action') || location.href;
          var method = (form.getAttribute('method') || 'GET').toUpperCase();
          var options = { method: method, credentials: 'same-origin' };
          if (method === 'GET') {
            // GET フォームは fetch に body を付けられないので
            // クエリ文字列にして送る（フォーム送信と同じ形）
            var params = new URLSearchParams(new FormData(form)).toString();
            if (params) action += (action.indexOf('?') >= 0 ? '&' : '?') + params;
          } else {
            options.body = new FormData(form);
          }
          fetch(action, options).then(function(res){
            return res.text();
          }).then(function(html){
            // 応答HTMLに新しいフォームがあれば差し替える
            // （トークン等が更新される場合に備える）
            try {
              var doc = new DOMParser().parseFromString(html, 'text/html');
              var newForm = doc.querySelector('form[name="siori_form"]');
              if (newForm) form.innerHTML = newForm.innerHTML;
              setBookmarkLabel(siteBookmarkLabel(doc));
            } catch (e) {}
          }).catch(function(){
          }).then(function(){
            delete btn.dataset.busy;
            btn.style.opacity = '';
          });
        }, true);
      }
      var navStart = makeNav(); if (navStart) target.insertBefore(navStart, target.firstChild);
      var navEnd = makeNav(); if (navEnd) target.appendChild(navEnd);
      // Keep the end spacer as the very last element, after the nav.
      // In reader mode the end margin comes from the box inset instead,
      // so the spacer is hidden while reader mode is on.
      var sp = target.querySelector('.tateyomi-end-spacer');
      if (sp) { target.appendChild(sp); sp.style.display = 'none'; }
      Array.prototype.forEach.call(document.body.children, function(el){
        if (el !== target && el.tagName !== 'SCRIPT' && el.tagName !== 'STYLE') el.classList.add('tateyomi-hidden');
      });
      // 突入後にサイトのJSが追加する固定配置要素（左右端の丸い
      // フローティングボタンや広告など）は上の個別付与では隠れない。
      // html/bodyに目印クラスを付け、スタイルシートのルールで本文以外を
      // 一律に表示しないようにする（後から追加された要素にも効く）。
      document.documentElement.classList.add('tateyomi-reader-on');
      document.body.classList.add('tateyomi-reader-on');
      var OLD = document.getElementById('tateyomi-reader-style'); if (OLD) OLD.remove();
      var style = document.createElement('style');
      style.id = 'tateyomi-reader-style';
      // In reader mode the margin settings inset the whole reading box
      // from the screen edges (like the margins of a printed page), so
      // text never touches the physical edge of the display. Inside the
      // box there is no extra padding; the insets do all the work.
      var M = window.__tateyomiMargins || { t: 16, r: 12, b: 16, l: 12 };
      // 挿絵の高さ上限を本文だけモードのボックス実高さに合わせる
      // （スクロール方式では paginate が走らないためここでも設定する）。
      target.style.setProperty('--tateyomi-illust-max-h',
        Math.max(window.innerHeight - M.t - M.b, 120) + 'px');
      style.textContent = '.tateyomi-hidden{display:none !important}'
        + '.tateyomi-reader-fixed-hidden{display:none !important}'
        + '.tateyomi-main iframe,.tateyomi-main ins{display:none !important}'
        // 脚注シート（.tateyomi-footnote-pop）は本文だけモードでも出す。
        + 'body.tateyomi-reader-on>*:not(.tateyomi-main):not(.tateyomi-footnote-pop):not(script):not(style){display:none !important}'
        + 'html.tateyomi-reader-on>*:not(head):not(body){display:none !important}'
        + 'html,body{overflow:hidden !important;height:100% !important;margin:0 !important;padding:0 !important;background:var(--tateyomi-bg,#fff) !important}'
        + '.tateyomi-main{position:fixed !important;'
        + 'top:' + M.t + 'px !important;right:' + M.r + 'px !important;bottom:' + M.b + 'px !important;left:' + M.l + 'px !important;'
        + 'width:auto !important;height:auto !important;max-height:none !important;padding:0 !important;'
        + 'overflow-x:auto !important;overflow-y:hidden !important;background:var(--tateyomi-bg,#fff) !important;color:var(--tateyomi-text,#1c1b1f) !important;z-index:2147483647 !important}'
        // 前へ／次へは横に2列並べず、1列の中で上下に分ける
        // （縦書きでは flex-direction:row の主軸が上下方向になる）。
        + '.tateyomi-nav{display:flex !important;flex-direction:row !important;height:100% !important}'
        + '.tateyomi-nav-btn{flex:1 1 0 !important;display:flex !important;align-items:center !important;justify-content:center !important;padding:12px !important;margin:6px !important;'
        + 'background:#e8def8 !important;border:1px solid #c4b5e3 !important;border-radius:16px !important;'
        + 'color:#21005d !important;text-decoration:none !important;font-size:19px !important;text-align:center !important}';
      document.head.appendChild(style);
      // 本文要素の「内側」にサイトが置いた position:fixed の要素（左右端の
      // フローティングボタン等）は、body直下を隠す上のルールでは消えない。
      // 本文の子孫から fixed のものだけを探して表示自体を消す。sticky は
      // 本文内の見出し等の可能性があるため対象にしない。
      // 走査済み要素は WeakMap に子要素数と一緒に覚えておく。ページ分割の
      // 解除（depaginate）が本文の段落を大量に再追加しても、子要素数が
      // 変わっていない段落は再走査しない（毎回の全走査を避ける）。
      // ただし class/style の変更で後から fixed 化した要素は子要素数が
      // 変わらないため、属性変更のときだけ force でその部分木を再走査する。
      var fixedSeen = new WeakMap();
      function isOwnEl(el){
        // 自前要素（nav・page・end-spacer・ハイライト等）は対象外で、
        // 配下も走査しない。ただし tateyomi-ad / tateyomi-moved は
        // サイト側の要素に付けた目印なので対象に含める。
        var cs = el.classList;
        for (var i = 0; i < cs.length; i++) {
          var c = cs[i];
          if (c.indexOf('tateyomi-') === 0 && c !== 'tateyomi-ad' && c !== 'tateyomi-moved') return true;
        }
        return false;
      }
      function scanFixed(el, force){
        if (!el || el.nodeType !== 1) return;
        if (el.classList.contains('tateyomi-reader-fixed-hidden')) return;
        var prevKids = fixedSeen.get(el);
        if (!force && prevKids !== undefined && prevKids === el.children.length) return;
        fixedSeen.set(el, el.children.length);
        if (isOwnEl(el)) return;
        var tag = el.tagName;
        if (tag === 'SCRIPT' || tag === 'STYLE' || tag === 'LINK' || tag === 'META' || tag === 'TITLE') return;
        // タイトル等、本文へ組み込んだ要素（tateyomi-moved）自体は隠さず、
        // その配下にある fixed だけを隠す。再走査時も位置を判定し直す
        // （子要素数の変化と同時に fixed 化した場合も拾うため）。
        if (!el.classList.contains('tateyomi-moved')) {
          var pos = '';
          try { pos = window.getComputedStyle(el).position; } catch (e) { pos = ''; }
          if (pos === 'fixed') { el.classList.add('tateyomi-reader-fixed-hidden'); return; }
        }
        var kids = el.children;
        for (var i = 0; i < kids.length; i++) scanFixed(kids[i], force);
      }
      var targetKids = target.children;
      for (var ti = 0; ti < targetKids.length; ti++) scanFixed(targetKids[ti]);
      // 突入後に本文内へ追加される fixed 要素にも効かせる。追加ノード
      // 自身とその子孫だけを走査し、ページ分割の複製（.tateyomi-page
      // 配下への追加）や自前要素・非表示要素の配下は打ち切る。
      // あわせて class/style の変更も監視し、突入時点で static/absolute
      // だった要素が後から fixed 化した場合（祖先の class 変更で子孫が
      // fixed 化する場合を含む）も隠す。自前要素（ページ表示切替の
      // style 変更、読み上げハイライト、自分の非表示クラス付与による
      // 自己トリガーを含む）と非表示要素の配下は対象外にし、変更された
      // 要素の部分木だけを再走査する（本文全体の走査にはならない）。
      var fixedObserver = new MutationObserver(function(records){
        var attrTargets = [];
        for (var r = 0; r < records.length; r++) {
          var rec = records[r];
          var t = rec.target;
          if (rec.type === 'attributes') {
            if (!t || t.nodeType !== 1 || t === target || isOwnEl(t)) continue;
            if (t.closest &&
                t.closest('.tateyomi-page,.tateyomi-nav,.tateyomi-end-spacer,.tateyomi-speech-hl,.tateyomi-reader-fixed-hidden,.tateyomi-hidden')) continue;
            if (attrTargets.indexOf(t) < 0) attrTargets.push(t);
            continue;
          }
          if (t && t.nodeType === 1 && t.closest &&
              t.closest('.tateyomi-page,.tateyomi-nav,.tateyomi-end-spacer,.tateyomi-speech-hl,.tateyomi-reader-fixed-hidden,.tateyomi-hidden')) continue;
          var added = rec.addedNodes;
          for (var i = 0; i < added.length; i++) scanFixed(added[i]);
        }
        // 祖先と子孫の両方が変わっていたら、祖先の部分木走査で足りる。
        for (var a = 0; a < attrTargets.length; a++) {
          var covered = false;
          for (var b = 0; b < attrTargets.length; b++) {
            if (a !== b && attrTargets[b].contains(attrTargets[a])) { covered = true; break; }
          }
          if (!covered) scanFixed(attrTargets[a], true);
        }
      });
      // Round the nav columns' width up to a whole number of text
      // columns. Otherwise the nav column (inserted before the text)
      // shifts the column grid and page boundaries land mid-column in
      // page-turn mode.
      var pitch = window.__tateyomiColPitch || 0;
      if (pitch > 0) {
        target.querySelectorAll('.tateyomi-nav').forEach(function(nav){
          var w = nav.getBoundingClientRect().width;
          if (w > 0) nav.style.width = (Math.ceil(w / pitch) * pitch) + 'px';
        });
      }
      // Start at the beginning of the text (first column, right edge).
      target.scrollLeft = 0;
      window.scrollTo(0, 0);
      // Reader mode has no start-side padding (insets replace it).
      window.__tateyomiBasePadR = 0;
      if (window.__tateyomiFitPaging) window.__tateyomiFitPaging();
      if (window.__tateyomiPageMode && window.__tateyomiPaginate) window.__tateyomiPaginate();
      if (keepPos && window.__tateyomiSetPos) window.__tateyomiSetPos(keepPos);
      // 監視は入場処理（ページ分割含む）が終わってから始める。分割時の
      // 複製追加を大量に記録させないためで、入場処理の実行中にサイトの
      // タイマーが割り込むことはない。既存の監視があれば止めてから
      // 張り替え、二重登録・リークを防ぐ（'already' の早期リターン時は
      // 既存の監視がそのまま生きている）。
      if (window.__tateyomiReaderFixedObserver) window.__tateyomiReaderFixedObserver.disconnect();
      window.__tateyomiReaderFixedObserver = fixedObserver;
      fixedObserver.observe(target, { childList: true, subtree: true, attributes: true, attributeFilter: ['class', 'style'] });
      return 'reader:on';
    })();
    """

    /**
     * 本文だけモードの退場。隠した要素を戻し、本文要素をプレースホルダの
     * 位置（元の場所）へ戻す。ページ分割中だった場合は通常モードの
     * ジオメトリで再分割する。
     */
    const val EXIT_READER: String = """
    (function(){
      // 本文内 fixed 要素の監視を先に止める（復元時の再追加で再び
      // 隠したり、記録が大量に溜まったりしないように）。
      if (window.__tateyomiReaderFixedObserver) { window.__tateyomiReaderFixedObserver.disconnect(); window.__tateyomiReaderFixedObserver = null; }
      // 読んでいた位置を覚えておき、退場後の再分割・再配置のあとで戻す。
      var keepPos = window.__tateyomiGetPos ? window.__tateyomiGetPos() : '';
      if (window.__tateyomiDepaginate) window.__tateyomiDepaginate();
      // 隠した本文内 fixed 要素をすべて戻す（分割の複製は depaginate で
      // 捨て済みなので、ここで残るのは元の要素だけ）。
      document.querySelectorAll('.tateyomi-reader-fixed-hidden').forEach(function(el){ el.classList.remove('tateyomi-reader-fixed-hidden'); });
      var s = document.getElementById('tateyomi-reader-style'); if (s) s.remove();
      document.documentElement.classList.remove('tateyomi-reader-on');
      if (document.body) document.body.classList.remove('tateyomi-reader-on');
      document.querySelectorAll('.tateyomi-hidden').forEach(function(el){ el.classList.remove('tateyomi-hidden'); });
      document.querySelectorAll('.tateyomi-nav').forEach(function(el){ el.remove(); });
      document.querySelectorAll('.tateyomi-reader').forEach(function(el){ el.classList.remove('tateyomi-reader'); });
      var saved = window.__tateyomiReaderSaved;
      if (saved && saved.placeholder && saved.placeholder.parentNode) {
        saved.placeholder.parentNode.insertBefore(saved.target, saved.placeholder);
        saved.placeholder.remove();
      }
      window.__tateyomiReaderSaved = null;
      document.querySelectorAll('.tateyomi-end-spacer').forEach(function(el){ el.style.removeProperty('display'); });
      var M2 = window.__tateyomiMargins;
      window.__tateyomiBasePadR = M2 ? M2.r : 12;
      // 通常モードのボックス高さ・挿絵上限へ戻す。
      if (window.__tateyomiFit) window.__tateyomiFit();
      if (window.__tateyomiFitPaging) window.__tateyomiFitPaging();
      if (window.__tateyomiPageMode && window.__tateyomiPaginate) window.__tateyomiPaginate();
      if (keepPos && window.__tateyomiSetPos) window.__tateyomiSetPos(keepPos);
      return 'reader:off';
    })();
    """

    /**
     * 縦書きの無効化。ページ分割を解き、本文へ移動した追加要素を元の位置へ
     * 戻し、注入したスタイルとクラスをすべて取り除いてページを原状復帰する。
     */
    const val DISABLE: String = """
    (function(){
      // 通常は EXIT_READER の後で呼ばれるが、念のため本文内 fixed 要素の
      // 監視と非表示クラスがここでも残らないようにする。
      if (window.__tateyomiReaderFixedObserver) { window.__tateyomiReaderFixedObserver.disconnect(); window.__tateyomiReaderFixedObserver = null; }
      if (window.__tateyomiDepaginate) window.__tateyomiDepaginate();
      document.querySelectorAll('.tateyomi-reader-fixed-hidden').forEach(function(el){ el.classList.remove('tateyomi-reader-fixed-hidden'); });
      window.__tateyomiPageMode = false;
      window.__tateyomiTurn = null;
      window.__tateyomiPageTurnInfo = null;
      window.__tateyomiJumpTo = null;
      window.__tateyomiReportPos = null;
      window.__tateyomiGetPos = null;
      window.__tateyomiProgress = null;
      window.__tateyomiSetPos = null;
      window.__tateyomiFitPaging = null;
      window.__tateyomiExtractSpeech = null;
      if (window.__tateyomiClearSpeechHighlight) window.__tateyomiClearSpeechHighlight();
      window.__tateyomiHighlightSpeech = null;
      window.__tateyomiClearSpeechHighlight = null;
      // 脚注シートと、サイト側ポップアップを隠す印も残さない
      // （縦書きOFFではサイト本来の脚注表示に戻る）。
      if (window.__tateyomiCloseFootnote) window.__tateyomiCloseFootnote();
      window.__tateyomiCloseFootnote = null;
      document.querySelectorAll('.tateyomi-footnote-pop').forEach(function(el){ el.remove(); });
      document.documentElement.classList.remove('tateyomi-footnote-on');
      // Restore any blocks that were moved into the body (title etc.).
      var moved = window.__tateyomiMoved || [];
      for (var i = moved.length - 1; i >= 0; i--) {
        var r = moved[i];
        if (r.ph && r.ph.parentNode) { r.ph.parentNode.insertBefore(r.el, r.ph); r.ph.remove(); }
        if (r.el && r.el.classList) r.el.classList.remove('tateyomi-moved', 'tateyomi-boundary-end', 'tateyomi-boundary-start');
      }
      window.__tateyomiMoved = null;
      var s = document.getElementById('tateyomi-style'); if (s) s.remove();
      document.querySelectorAll('.tateyomi-main').forEach(function(el){ el.classList.remove('tateyomi-main'); el.style.removeProperty('height'); el.style.removeProperty('max-height'); el.style.removeProperty('padding-right'); el.style.removeProperty('--tateyomi-illust-max-h'); });
      document.querySelectorAll('.tateyomi-end-spacer').forEach(function(el){ el.remove(); });
      document.querySelectorAll('.tateyomi-ad').forEach(function(el){ el.classList.remove('tateyomi-ad'); });
      document.querySelectorAll('.tateyomi-illustration').forEach(function(el){ el.classList.remove('tateyomi-illustration'); });
      if (document.body) document.body.classList.remove('tateyomi-main');
      return 'disabled';
    })();
    """

    /**
     * 閲覧履歴用の情報取得。本文が検出できる話ページでのみ
     * JSON 文字列 {work: 作品タイトル, episode: 話タイトル, href: URL}
     * を返し、それ以外（ホーム・ランキング・お気に入り等の非話ページ）
     * は空文字列を返す。ページには一切手を入れない読み取り専用。
     * href は Kotlin 側が「評価中に別ページへ遷移していないか」を
     * 確かめるためのもの（遷移先のタイトルを遷移元の URL で記録
     * しない）。
     *
     * 本文の有無は、縦書き適用済みならその印（__tateyomiTarget /
     * .tateyomi-main）で、未適用（縦書きOFF）ならサイト固有の本文
     * セレクタ（enable の Tier 1 と同じ強いもの）の存在で判定する。
     * ただし、なろう系で話番号の無い /n<コード>/ は目次ページでも
     * あらすじが汎用判定で本文扱いされうるため、強いセレクタの
     * 本文があるとき（短編）だけ記録する。なろう系のそれ以外の
     * パス（読もう・マイページ等）と、イラストサイトのみてみんは
     * 小説の話ページではないので記録しない。
     * タイトルがセレクタで取れない場合は document.title を整形して
     * 作品タイトルに使う。話タイトルが空のときは Kotlin 側が URL の
     * 話番号で補う。
     */
    const val HISTORY_INFO: String = """
    (function(){
      try {
        var host = location.hostname;
        var isHameln = host.indexOf('syosetu.org') >= 0;
        var isNarou = /(^|\.)syosetu\.com$/.test(host);
        // ハーメルンは話ページのURL形式でなければ記録しない
        // （?mode= の一覧・管理ページを確実に除く）。
        if (isHameln && !/\/novel\/\d+\/\d+(\.html)?\/?$/.test(location.pathname)) return '';
        // なろう系は /n<コード>(/<話番号>) の形だけが小説ページ。
        // 読もう・マイページ等の他パスは記録しない。みてみんは
        // イラストページなので小説履歴には入れない。
        var narouM = isNarou ? /^\/n[a-z0-9]+(?:\/(\d+))?\/?$/.exec(location.pathname) : null;
        if (isNarou && !narouM) return '';
        if (/(^|\.)mitemin\.net$/.test(host)) return '';
        var strongBody = null;
        var strong = ['#honbun', '#novel_honbun', '#novel_contents .novel_view',
                      '.p-novel__body', '.p-novel__text'];
        for (var i = 0; i < strong.length; i++) {
          var el = document.querySelector(strong[i]);
          if (el && (el.textContent || '').trim().length >= 1) { strongBody = el; break; }
        }
        var body = window.__tateyomiTarget || document.querySelector('.tateyomi-main') || strongBody;
        if (!body) return '';
        // なろう系で話番号が無いページは、目次（あらすじが汎用判定で
        // 本文扱いされうる）と短編の両方がありうる。強いセレクタの
        // 本文がある短編だけ記録し、目次で読了話を上書きしない。
        if (isNarou && !narouM[1] && !strongBody) return '';
        function textOf(sel){
          var el = document.querySelector(sel);
          if (!el) return '';
          return (el.textContent || '').replace(/\s+/g, ' ').trim().substring(0, 200);
        }
        var work = '', episode = '';
        if (isHameln) {
          work = textOf('#maind span[itemprop="name"]')
            || textOf('span[itemprop="name"]')
            || textOf('#maind.ss > p > span > a');
          episode = textOf('#maind .ss > span[style="font-size:120%"]')
            || textOf('span[style*="120%"]')
            || textOf('#maind h2');
        } else {
          work = textOf('.p-novel__title') || textOf('#novel_title') || textOf('.novel_title');
          episode = textOf('.p-novel__subtitle');
        }
        if (!work) {
          // フォールバック: document.title からサイト名らしき末尾を落とす。
          var t = (document.title || '').replace(/\s+/g, ' ').trim();
          t = t.replace(/\s*[-|]\s*(小説家になろう|ハーメルン|syosetu\.(com|org)).*$/i, '').trim();
          work = t.substring(0, 200);
        }
        if (episode && episode === work) episode = '';
        return JSON.stringify({ work: work, episode: episode, href: location.href });
      } catch (e) {
        return '';
      }
    })();
    """
}
