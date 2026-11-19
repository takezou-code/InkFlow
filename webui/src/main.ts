import 'katex/dist/katex.min.css';
import './styles.css';

import { renderFlowDoc } from './flow/renderFlowDoc';
import { LocalStorageBridge, getLastDocId, downloadDoc } from './bridge/localStorageBridge';
import type { FlowDoc } from './bridge/bridge';
import { createEditorPane } from './ui/editorPane';
import { createPreviewPane } from './ui/previewPane';
import { createStatusBar } from './ui/statusBar';
import { setupSyncScroll } from './ui/syncScroll';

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
  const editorContainer = document.getElementById('editor-pane');
  const previewContainer = document.getElementById('preview-pane');
  const statusContainer = document.getElementById('status-bar');
  if (!editorContainer || !previewContainer || !statusContainer) {
    throw new Error('index.html 缺少必要的掛載點（#editor-pane / #preview-pane / #status-bar）');
  }

  const bridge = new LocalStorageBridge();
  const statusBar = createStatusBar(statusContainer);
  const editor = createEditorPane(editorContainer);
  const preview = createPreviewPane(previewContainer);
  setupSyncScroll(editor.view, preview);

  // M1 驗收用：下載 .md（模擬文件匯出；正式匯出 M3 才做）
  const downloadBtn = document.createElement('button');
  downloadBtn.className = 'download-btn';
  downloadBtn.textContent = '下載 .md';
  statusContainer.querySelector('.status-bar')?.appendChild(downloadBtn);

  // 啟動即 load：有 lastId 就開最近一份，否則新建「未命名」
  let currentDoc: FlowDoc;
  const lastId = getLastDocId();
  const docs = await bridge.list();
  const lastDoc = lastId ? docs.find((d) => d.id === lastId) : undefined;
  if (lastDoc) {
    currentDoc = await bridge.load(lastDoc.id);
  } else {
    currentDoc = await bridge.create('未命名');
  }

  const reRender = () => {
    const doc = editor.getDoc();
    const result = renderFlowDoc(doc);
    preview.render(result);
    statusBar.setStats(estimateCharCount(doc), result.mathWarnings);
  };

  const saveNow = async (markdown: string) => {
    try {
      currentDoc = await bridge.save(currentDoc.id, markdown);
      statusBar.clearError();
      statusBar.setSaveState('saved');
    } catch (err) {
      // 超過 8MB 上限或寫入失敗：提示，不靜默吞掉
      statusBar.showError(err instanceof Error ? err.message : String(err));
    }
  };

  let renderTimer = 0;
  let saveTimer = 0;
  let dirty = false;

  const scheduleRender = () => {
    window.clearTimeout(renderTimer);
    renderTimer = window.setTimeout(reRender, RENDER_DEBOUNCE_MS);
  };
  const scheduleSave = (doc: string) => {
    dirty = true;
    statusBar.setSaveState('saving');
    window.clearTimeout(saveTimer);
    saveTimer = window.setTimeout(() => {
      dirty = false;
      void saveNow(doc);
    }, SAVE_DEBOUNCE_MS);
  };

  editor.onDocChange((doc) => {
    scheduleRender();
    scheduleSave(doc);
  });

  downloadBtn.addEventListener('click', () => {
    downloadDoc({ ...currentDoc, markdown: editor.getDoc() });
  });

  // 關閉/重整前若有未存變更 → 立即同步寫入（localStorage 是同步 API）
  window.addEventListener('beforeunload', () => {
    if (dirty) {
      window.clearTimeout(saveTimer);
      void saveNow(editor.getDoc());
    }
  });

  editor.setDoc(currentDoc.markdown);
  reRender();
  statusBar.setSaveState('saved');
  editor.focus();
}

void main().catch((err) => {
  console.error('[main] 啟動失敗:', err);
  const statusContainer = document.getElementById('status-bar');
  if (statusContainer) {
    statusContainer.textContent = `啟動失敗：${err instanceof Error ? err.message : String(err)}`;
  }
});
