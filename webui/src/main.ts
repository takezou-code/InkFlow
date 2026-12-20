import 'katex/dist/katex.min.css';
import './styles.css';

import { renderFlowDoc } from './flow/renderFlowDoc';
import { LocalStorageBridge, getLastDocId, downloadDoc } from './bridge/localStorageBridge';
import { NativeBridge, isNativeBridgeAvailable, notifyNative } from './bridge/nativeBridge';
import { SessionController } from './core/session';
import { createEditorPane } from './ui/editorPane';
import { createPreviewPane } from './ui/previewPane';
import { createStatusBar } from './ui/statusBar';
import { icon } from './ui/icons';
import { setupSyncScroll } from './ui/syncScroll';
import { applyForcedTheme } from './ui/themeOverride';
import { createInkLayer } from './ink/inkLayer';
import { AiApplyGuard } from './ai/aiApplyGuard';
import { createInlineDiff } from './ai/inlineDiff';
import { LocalStrokeStore } from './ink/strokeStore';
import { NativeStrokeStore } from './ink/nativeStrokeStore';

/** 桌面殼：把 JS 例外寫到 ~/.inkflow/webui-debug.log（瀏覽器 dev 沒有 cefQuery，安全忽略）。 */
function debugLog(msg: string): void {
  try {
    // Android：flowBridge.log → logcat（`adb logcat -s FlowJS`）。平板出事時這是唯一的被動證據。
    if (typeof window.flowBridge?.call === 'function') {
      window.flowBridge.call(JSON.stringify({ method: 'log', args: [`[main.ts] ${msg}`] }));
      return;
    }
    const cef = (window as unknown as {
      cefQuery?: (o: { request: string; onSuccess: () => void; onFailure: () => void }) => void;
    }).cefQuery;
    if (cef) {
      cef({
        request: JSON.stringify({ method: 'recordDebug', args: [`[main.ts] ${msg}`] }),
        onSuccess() {},
        onFailure() {},
      });
    }
  } catch {
    // ignore
  }
}

window.addEventListener('error', (e) => debugLog(`window.error: ${e.message}`));
window.addEventListener('unhandledrejection', (e) => debugLog(`unhandledrejection: ${String(e.reason)}`));

const SAVE_DEBOUNCE_MS = 800;
const RENDER_DEBOUNCE_MS = 150;

/** CJK 字元逐一計數 + 非 CJK 以非空白詞元估算 */
const CJK_RE = /[぀-ヿ㐀-䶿一-鿿豈-﫿＀-￯]/g; // CJK 標點/片假名/統一漢字/兼容/全形，逐一計數；其餘以非空白詞元估算

function estimateCharCount(s: string): number {
  const cjkMatches = s.match(CJK_RE);
  const cjk = cjkMatches ? cjkMatches.length : 0;
  const rest = s.replace(CJK_RE, ' ');
  const words = rest.match(/\S+/g);
  return cjk + (words ? words.length : 0);
}

async function main() {
  debugLog('main start');
  const editorContainer = document.getElementById('editor-pane');
  const previewContainer = document.getElementById('preview-pane');
  const statusContainer = document.getElementById('status-bar');
  if (!editorContainer || !previewContainer || !statusContainer) {
    throw new Error('index.html 缺少必要的掛載點（#editor-pane / #preview-pane / #status-bar）');
  }

  // 原生壳強制主題（?theme=dark|light）：Android WebView 不保證跟隨系統深色
  applyForcedTheme();

  // Android 頂欄由 Compose 畫；webui 只畫內容。Windows（JCEF）不帶 ?chrome=native。
  const nativeChrome = new URLSearchParams(window.location.search).get('chrome') === 'native';
  if (nativeChrome) document.body.dataset.chrome = 'native';

  // 原生殼可帶 ?accent=#RRGGBB（Android 設定頁 theme_accent / Windows 殼共用）。
  // Flow 編輯器本身沒有螢光筆工具，但按鈕 active 態與游標讀 --accent；
  // 不接這個參數的話，Android 改了主色，Flow 裡卻還是預設藍。
  const accentParam = new URLSearchParams(window.location.search).get('accent');
  if (accentParam && /^#[0-9a-fA-F]{6}$/.test(accentParam)) {
    document.documentElement.style.setProperty('--accent', accentParam);
  }

  // 原生殼（Android WebView / JCEF）存在時走 native bridge，否則退回 localStorage
  const nativeMode = isNativeBridgeAvailable();
  const bridge = nativeMode ? new NativeBridge() : new LocalStorageBridge();
  debugLog(`bridge mode=${nativeMode ? 'native' : 'local'}`);
  const statusBar = createStatusBar(statusContainer);
  // 桌面分頁的「未存檔」圓點：以 docId 回報，殼層只標記對應分頁。
  const docIdParam = new URLSearchParams(window.location.search).get('docId') ?? '';
  let lastDirty: boolean | null = null;
  const pushDocState = (dirty: boolean): void => {
    if (dirty === lastDirty) return;
    lastDirty = dirty;
    notifyNative('docState', [docIdParam, dirty, Date.now()]);
  };
  // 原生頂欄要顯示字數／存檔狀態：webui 是唯一知道的人，這裡同步通知殼層。
  let lastChars = 0;
  let lastWarnings = 0;
  let lastSaveState: 'saved' | 'saving' | 'error' = 'saved';
  let lastError: string | null = null;
  const pushFlowStats = (): void => {
    if (!nativeChrome) return;
    notifyNative('flowStats', [lastChars, lastWarnings, lastSaveState, lastError]);
  };
  // 存檔／狀態機核心：main 只負責 DOM 與編輯器，存檔語意集中在 SessionController。
  const session = new SessionController({
    host: bridge,
    debounceMs: SAVE_DEBOUNCE_MS,
    onState: (state) => {
      if (state.error) statusBar.showError(state.error);
      else statusBar.clearError();
      const busy =
        state.phase === 'loading' ||
        state.phase === 'dirty' ||
        state.phase === 'saving' ||
        state.phase === 'error';
      lastSaveState = state.error ? 'error' : busy ? 'saving' : 'saved';
      lastError = state.error ?? null;
      statusBar.setSaveState(busy ? 'saving' : 'saved');
      pushFlowStats();
      pushDocState(busy);
    },
  });
  const editor = createEditorPane(editorContainer);
  const preview = createPreviewPane(previewContainer);
  setupSyncScroll(editor.view, preview);

  // ---- 殼層呼叫的全域函式：必須在 await 之前就掛好 ----------------------------
  // Android 可能在 WebView 還在 load/await bridge 時按「匯出」或返回；
  // 先前掛在 await 之後會 silent no-op（evaluateJavascript 拿不到函式）。
  let renderTimer = 0;

  const scheduleRender = () => {
    window.clearTimeout(renderTimer);
    renderTimer = window.setTimeout(reRender, RENDER_DEBOUNCE_MS);
  };

  /**
   * 殼層（Android 返回／進背景）離開前呼叫：取消 debounce、立即落庫。
   * 真正的成功／失敗由 SessionController 判定（狀態列會顯示錯誤）；
   * 回傳值只表示「有沒有東西要送」，不再假裝是存檔結果。
   */
  (window as unknown as { inkFlushSave?: () => string }).inkFlushSave = () => {
    if (!session.isDirty()) return 'clean';
    void session.flush().catch(() => {});
    return 'flushed';
  };

  const exportMarkdownNow = () => {
    const current = session.getDoc();
    if (!current) return;
    // 匯出用編輯器當下內容，不是最後一次落庫的版本。
    const doc = { ...current, markdown: editor.getDoc() };
    // 有原生橋就交給殼層存檔（Android 分享面板、Windows 另存對話框）；
    // 只有純瀏覽器才退回 blob 下載。
    if (isNativeBridgeAvailable()) {
      notifyNative('exportMarkdown', [doc.title, doc.markdown]);
      return;
    }
    downloadDoc(doc);
  };
  (window as unknown as { inkExportMarkdown?: () => void }).inkExportMarkdown = exportMarkdownNow;
  // 原生 ⋮ 重新命名後同步標題，否則匯出會沿用舊檔名。
  (window as unknown as { inkSetTitle?: (title: string) => void }).inkSetTitle = (title: string) => {
    session.setTitle(title);
  };

  // AI 面板「寫入 Flow 文件」：把抓到的回覆接在目前內容後面（空行分隔）。
  // 文件尚未載入時 applyAppend 回 null（拒絕寫入，避免把整份文件覆寫成只剩 AI 文字）。
  // 回傳追加後的字數只代表「已排入存檔」；真正的結果由 flush 完成後以
  // `appendResult` 通知殼層（requestId 讓殼層對得起來），不再讓 Toast 先說成功。
  (window as unknown as {
    inkAppendMarkdown?: (text: string, requestId?: string) => number;
  }).inkAppendMarkdown = (text: string, requestId?: string) => {
    const next = session.applyAppend(String(text ?? ''));
    if (next == null) return 0;
    editor.setDoc(next);
    const id = requestId ?? '';
    void session
      .flush()
      .then((doc) => notifyNative('appendResult', [id, true, doc.markdown.length]))
      .catch((err) =>
        notifyNative('appendResult', [id, false, err instanceof Error ? err.message : String(err)])
      );
    return next.length;
  };

  // 可見的「復原」入口：AI 寫入用 setDoc 進 CodeMirror 歷史，這裡讓殼層能退回。
  (window as unknown as { inkDocUndo?: () => boolean }).inkDocUndo = () => editor.undo();

  /**
   * 「撤回這次 AI 套用」的守衛：只有 AI 套用仍是最後一次文件變更才允許 undo，
   * 否則會把使用者後來打的字一起吃回去。狀態本身在 [AiApplyGuard]，單測覆蓋。
   */
  const aiApplyGuard = new AiApplyGuard();
  const winAi = window as unknown as {
    inkCanUndoAiEdit?: () => boolean;
    inkUndoAiEdit?: () => boolean;
  };
  winAi.inkCanUndoAiEdit = () => aiApplyGuard.canUndo();
  winAi.inkUndoAiEdit = () => {
    if (!aiApplyGuard.canUndo()) return false;
    const ok = editor.undo();
    aiApplyGuard.clearApplied();
    return ok;
  };

  // M1 驗收用：下載 .md（模擬文件匯出；正式匯出 M3 才做）
  // 原生頂欄已放「匯出」與「＋留白」，webui 不再建第二组按鈕。
  const downloadBtn = nativeChrome ? null : document.createElement('button');
  if (downloadBtn) {
    downloadBtn.className = 'download-btn';
    // Android WebView 不會處理 blob 下載；有原生橋時改走 flowBridge.exportMarkdown（分享面板）。
    downloadBtn.textContent = typeof window.flowBridge?.call === 'function' ? '匯出 .md' : '下載 .md';
    statusContainer.querySelector('.status-bar')?.appendChild(downloadBtn);
  }

  // D10：在游標處插入一塊留白，切到手寫模式就能在上面寫。
  const blankBtn = nativeChrome ? null : document.createElement('button');
  if (blankBtn) {
    blankBtn.className = 'download-btn';
    blankBtn.innerHTML = `${icon('plus')} 留白`;
    blankBtn.title = '插入 160px 手寫留白（::blank(160)）';
    blankBtn.addEventListener('click', () => editor.insertBlank(160));
    statusContainer.querySelector('.status-bar')?.appendChild(blankBtn);
  }

  // 啟動即 load：
  //   1. URL `?docId=`（原生殼由壳層帶入要開的文件）
  //   2. 原生模式 → 最近一份（DAO updated_at DESC），否則新建「未命名」
  //   3. localStorage 模式 → 有 lastId 就開最近一份，否則新建「未命名」
  const requestedId = new URLSearchParams(window.location.search).get('docId');
  const openedDoc = await session.open(async () => {
    if (requestedId) {
      // 殼層帶入的 docId 可能已被墓碑化（軟刪除）→ load 會丟「找不到文件」。
      // 與其整頁白掉，退回正常流程（最近一份，或新建）。
      try {
        return await bridge.load(requestedId);
      } catch (err) {
        debugLog(`load ${requestedId} failed: ${err instanceof Error ? err.message : String(err)}; fallback`);
        const docs = await bridge.list();
        return docs.length > 0 ? await bridge.load(docs[0].id) : await bridge.create('未命名');
      }
    }
    if (nativeMode) {
      const docs = await bridge.list();
      return docs.length > 0 ? await bridge.load(docs[0].id) : await bridge.create('未命名');
    }
    const lastId = getLastDocId();
    const docs = await bridge.list();
    const lastDoc = lastId ? docs.find((d) => d.id === lastId) : undefined;
    if (lastDoc) return await bridge.load(lastDoc.id);
    return await bridge.create('未命名');
  });

  // D10 原型：手寫覆蓋層（相同的 Web UI，Android/JCEF 之後也用這一份）。
  // 原型先用 localStorage 存筆跡；下一輪才換成 native bridge + flow_strokes 表。
  // 有 native 橋就把筆跡寫進平台 DB（Android Room / 桌面 JDBC）；dev 模式才用 localStorage。
  const strokeStore = nativeMode ? new NativeStrokeStore(bridge as NativeBridge) : new LocalStrokeStore();
  debugLog(`loaded doc=${openedDoc.id} markdownLen=${openedDoc.markdown.length}`);
  const ink = createInkLayer(previewContainer, strokeStore, openedDoc.id);
  // JCEF 下 Ctrl+Z/Y 會被 Compose 先吃到；殼層用 executeJavaScript 呼叫這兩個全域函式。
  (window as unknown as { inkUndo?: () => void; inkRedo?: () => void }).inkUndo = () => ink.undo();
  (window as unknown as { inkUndo?: () => void; inkRedo?: () => void }).inkRedo = () => ink.redo();
  // Flow 文件預設就是「開啟即畫畫」：殼層帶 ?mode=write 時直接進手寫畫面。
  // 必須在 await ink.ready 之前：先載入筆跡才切模式，會讓原生工具列先收到
  // 一次「編輯」狀態再跳回「手寫」，看起來就是工具列閃一下。
  if (new URLSearchParams(window.location.search).get('mode') === 'write') {
    ink.setMode(true);
  }
  await ink.ready;

  // ── 原生頂欄（Android）呼叫的工具 API ──────────────────────────────────────
  const win = window as unknown as Record<string, unknown>;
  win.inkSetMode = (write: boolean) => ink.setMode(!!write);
  win.inkSetTool = (tool: string) => ink.setTool(tool === 'eraser' ? 'eraser' : 'pen');
  win.inkSetHand = (hand: boolean) => ink.setHand(!!hand);
  win.inkSetColor = (color: string) => {
    if (/^#[0-9a-fA-F]{6}$/.test(color)) ink.setColor(color);
  };
  win.inkSetWidth = (px: number) => ink.setWidth(Number(px));
  win.inkClearInk = () => ink.clear();
  win.inkInsertBlank = (height: number, atEnd: boolean) => {
    if (atEnd) editor.insertBlankAtEnd(Number(height) || 160);
    else editor.insertBlank(Number(height) || 160);
  };
  win.inkDocRedo = () => editor.redo();
  win.inkGetMarkdown = () => editor.getDoc();
  win.inkSelectedText = () => editor.getSelectionText();
  win.inkApplyEdits = (editsJson: string, requestId?: string) => {
    let blocks: Array<{ search: string; replace: string }> = [];
    try {
      const parsed = JSON.parse(String(editsJson ?? '[]'));
      if (Array.isArray(parsed)) {
        blocks = parsed.map((b) => ({
          search: String(b?.search ?? ''),
          replace: String(b?.replace ?? ''),
        }));
      }
    } catch {
      // 格式錯誤當作 0 段，回報給殼層；不拋例外中斷 WebView。
    }
    const result = editor.applyEdits(blocks);
    const id = requestId ?? '';
    if (result.applied > 0) {
      // applyEdits 已透過 onDocChange 推進序號；這裡標記「這次 AI 套用到此為止」。
      aiApplyGuard.markApplied();
      session.edit(editor.getDoc());
      void session
        .flush()
        .then((doc) =>
          notifyNative('applyResult', [
            id,
            result.applied,
            JSON.stringify(result.failed),
            doc.markdown.length,
          ])
        )
        .catch((err) =>
          notifyNative('applyResult', [
            id,
            result.applied,
            JSON.stringify(result.failed),
            -1,
            err instanceof Error ? err.message : String(err),
          ])
        );
    } else {
      notifyNative('applyResult', [
        id,
        0,
        JSON.stringify(result.failed),
        editor.getDoc().length,
      ]);
    }
    return result.applied;
  };

  // ── AI 編輯提案的「文件內 inline diff」預覽 ─────────────────────────────
  // 殼層呼叫 inkPreviewEdits 掛上紅刪綠增＋逐段採用/捨棄；審閱列（全部套用/放棄）
  // 由原生畫，走 inkPreviewAcceptAll / inkPreviewDiscard。逐段決策到零（或一次全收/
  // 放棄）時回報 aiPreviewDone，殼層才收審閱列並把提案訊息標成已套用。
  const inlineDiff = createInlineDiff(editor.view, (applied, _total, previewFailedJson) => {
    if (applied > 0) {
      aiApplyGuard.markApplied();
      session.edit(editor.getDoc());
      void session
        .flush()
        .then((doc) =>
          notifyNative('aiPreviewDone', [applied, previewFailedJson, doc.markdown.length])
        )
        .catch((err) =>
          notifyNative('aiPreviewDone', [
            applied,
            previewFailedJson,
            -1,
            err instanceof Error ? err.message : String(err),
          ])
        );
    } else {
      notifyNative('aiPreviewDone', [0, previewFailedJson, editor.getDoc().length]);
    }
  });
  win.inkPreviewEdits = (editsJson: string) => {
    let blocks: Array<{ search: string; replace: string }> = [];
    try {
      const parsed = JSON.parse(String(editsJson ?? '[]'));
      if (Array.isArray(parsed)) {
        blocks = parsed.map((b) => ({
          search: String(b?.search ?? ''),
          replace: String(b?.replace ?? ''),
        }));
      }
    } catch {
      // 格式錯誤當作 0 段；殼層收到 planned=0 會就地說明。
    }
    const result = inlineDiff.show(blocks);
    return JSON.stringify({ planned: result.planned, failed: result.failed });
  };
  win.inkPreviewAcceptAll = () => inlineDiff.acceptAll();
  win.inkPreviewDiscard = () => inlineDiff.discard();
  // 審閱列的「下一處」：不自動跳轉，由使用者自己決定什麼時候看下一段。
  win.inkPreviewNext = () => inlineDiff.next();

  downloadBtn?.addEventListener('click', () => exportMarkdownNow());

  const reRender = () => {
    // 這次重畫吃掉排隊中的 debounce：開文件時 setDoc 先排了一次、緊接著又立即重畫，
    // 不取消就會在 150ms 後再重建一次預覽 DOM（文字／數學／工具列狀態閃一下）。
    window.clearTimeout(renderTimer);
    const doc = editor.getDoc();
    const result = renderFlowDoc(doc);
    preview.render(result);
    // 空白文件（剛建立）給一個明確提示，否則看起來像壞掉的空白畫面。
    previewContainer.querySelector('.empty-hint')?.remove();
    if (!doc.trim()) {
      const hint = document.createElement('div');
      hint.className = 'empty-hint';
      hint.textContent = '這份文件還是空的 — 按右上角「編輯」輸入文字，或直接用手寫在上面寫。';
      previewContainer.appendChild(hint);
    }
    ink.relayout();
    lastChars = estimateCharCount(doc);
    lastWarnings = result.mathWarnings;
    statusBar.setStats(lastChars, lastWarnings);
    pushFlowStats();
  };

  editor.onDocChange((doc) => {
    aiApplyGuard.changed();
    scheduleRender();
    session.edit(doc);
  });

  // 關閉/重整前若有未存變更 → 立即寫入（localStorage 同步 API；Android 原生橋的
  // 底層呼叫也是同步的；JCEF/cefQuery 為非同步，beforeunload 不保證完成——殘留最多一筆 800ms debounce）
  window.addEventListener('beforeunload', () => {
    if (session.isDirty()) void session.flush().catch(() => {});
  });

  editor.setDoc(openedDoc.markdown);
  // 載入新文件時舊的 inline diff 預覽一律作廢（座標是舊文件的，留著只會畫錯位置）。
  inlineDiff.discard();
  reRender();
  statusBar.setSaveState('saved');
  editor.focus();
  if (nativeChrome) notifyNative('flowReady', []);
}

void main()
  .catch((err) => {
    debugLog(`main FAIL: ${err instanceof Error ? err.stack ?? err.message : String(err)}`);
    console.error('[main] 啟動失敗:', err);
    const statusContainer = document.getElementById('status-bar');
    if (statusContainer) {
      statusContainer.textContent = `啟動失敗：${err instanceof Error ? err.message : String(err)}`;
    }
  })
  .finally(() => {
    // 全部渲染完才淡入（見 styles.css 的 body opacity）；失敗也顯示，不能永遠空白。
    document.body.dataset.loaded = 'ready';
  });
