/// <reference types="vite/client" />
import * as pdfjsLib from 'pdfjs-dist/legacy/build/pdf.mjs';
import workerRaw from 'pdfjs-dist/legacy/build/pdf.worker.min.mjs?raw';
import type { PDFDocumentProxy } from 'pdfjs-dist';
import { applyForcedTheme } from './pdf/themeOverridePdf';
import { createPdfInk, LocalPdfInkStore, type PdfInkStore } from './pdfInk';
import { NativePdfInkStore } from './ink/nativePdfInkStore';
import { cefCall } from './pdfRpc';
import { createPdfAnnotations } from './pdfAnnotations';
import { createPageGrid } from './pdfPageGrid';
import { hydrateIcons } from './ui/icons';
import './pdfStyles.css';

/**
 * M4a 原型：PDF.js 在桌面包（pdf.html）裡離線渲染。
 * Android 仍只打包 index.html，不吃 pdfjs。worker 用 ?raw 轉 blob URL 讓 singlefile inline。
 */
// JCEF windowed 不會跟 prefers-color-scheme（themeOverride.ts 有註記），
// 殼層帶 ?theme= 進來時必須強制套用，不然就是白底白字。
applyForcedTheme();

// 工具列外殼的靜態圖示（縮放）由 ui/icons 填。
hydrateIcons();

const workerUrl = URL.createObjectURL(new Blob([workerRaw], { type: 'text/javascript' }));
pdfjsLib.GlobalWorkerOptions.workerSrc = workerUrl;

// 黃色除錯條：讓包裝版自己講出它現在的狀態，不用再猜。
const debugEl = document.createElement('div');
debugEl.id = 'pdf-debug';
// 正式版不顯示除錯條；只有 ?debug=1 或 dev server（無 cefQuery）才掛上。
if (new URLSearchParams(window.location.search).has('debug') || !window.cefQuery) {
  document.body.appendChild(debugEl);
}

const statusEl = document.getElementById('pdf-status') as HTMLElement;
const pagesEl = document.getElementById('pdf-pages') as HTMLElement;
const fileEl = document.getElementById('pdf-file') as HTMLInputElement;
const zoomLabel = document.getElementById('pdf-zoom-label') as HTMLElement;

let doc: PDFDocumentProxy | null = null;
let zoom = 1;

const inkEl = document.getElementById('pdf-ink-tools') as HTMLElement;
const docUriParam = new URLSearchParams(window.location.search).get('docUri');
const pdfStore: PdfInkStore =
  window.cefQuery && docUriParam ? new NativePdfInkStore(docUriParam) : new LocalPdfInkStore();
const ink = createPdfInk(docUriParam ?? 'local', inkEl, pdfStore);
// 文字/形狀/印章/書籤/頁面操作（Android 對等；只在原生殼有 docUri 時啟用）。
if (docUriParam) {
  createPdfAnnotations(docUriParam, pagesEl, inkEl);
  createPageGrid(docUriParam, inkEl);
}
// JCEF 的 Ctrl+Z/Y 會被 Compose 先攔下；殼層用 executeJavaScript 呼叫這兩個全域函式。
(window as unknown as { inkUndo?: () => void; inkRedo?: () => void }).inkUndo = () => ink.undo();
(window as unknown as { inkUndo?: () => void; inkRedo?: () => void }).inkRedo = () => ink.redo();

function setStatus(text: string): void {
  statusEl.textContent = text;
  statusEl.classList.toggle('error', text.includes('失敗'));
  if (debugEl) {
    debugEl.textContent =
      `theme=${document.documentElement.dataset.theme ?? 'none'} | ` +
      `cefQuery=${typeof window.cefQuery === 'function' ? 'yes' : 'no'} | ` +
      `docUri=${new URLSearchParams(window.location.search).get('docUri') ?? 'none'} | ` +
      `status=${text}`;
  }
  void cefCall('recordDebug', [`[pdf.html] ${text}`]).catch(() => {
    // 瀏覽器開發版沒有 cefQuery，正常。
  });
}
setStatus('待機：等待檔案或 docUri');

function refreshZoomLabel(): void {
  zoomLabel.textContent = `${Math.round(zoom * 100)}%`;
}

function rerenderAll(): void {
  for (const wrap of Array.from(pagesEl.querySelectorAll<HTMLElement>('.pdf-page'))) {
    wrap.dataset.rendered = '';
    const overlay = wrap.querySelector<HTMLCanvasElement>('canvas.pdf-ink');
    if (overlay) ink.drawPage(Number(wrap.dataset.page), overlay);
    observer.unobserve(wrap);
    observer.observe(wrap);
  }
}

const observer = new IntersectionObserver(
  (entries) => {
    for (const entry of entries) {
      if (!entry.isIntersecting) continue;
      const wrap = entry.target as HTMLElement;
      const pageNumber = Number(wrap.dataset.page);
      if (Number.isFinite(pageNumber) && wrap.dataset.rendered !== '1') {
        void renderPage(pageNumber, wrap);
      }
      observer.unobserve(wrap);
    }
  },
  { root: pagesEl, rootMargin: '300px' }
);

async function renderPage(pageNumber: number, wrap: HTMLElement): Promise<void> {
  if (!doc || wrap.dataset.rendering === '1') return;
  wrap.dataset.rendering = '1';
  try {
    const page = await doc.getPage(pageNumber);
    const cssViewport = page.getViewport({ scale: zoom });
    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    const hiViewport = page.getViewport({ scale: zoom * dpr });
    const canvas = wrap.querySelector('canvas') as HTMLCanvasElement;
    canvas.style.width = `${cssViewport.width}px`;
    canvas.style.height = `${cssViewport.height}px`;
    canvas.width = Math.round(hiViewport.width);
    canvas.height = Math.round(hiViewport.height);
    const ctx = canvas.getContext('2d');
    if (!ctx) throw new Error('canvas 2d context 不可用');
    await page.render({ canvas, canvasContext: ctx, viewport: hiViewport }).promise;
    let overlay = wrap.querySelector<HTMLCanvasElement>('canvas.pdf-ink');
    if (!overlay) {
      overlay = document.createElement('canvas');
      overlay.className = 'pdf-ink';
      overlay.dataset.page = String(pageNumber);
      wrap.appendChild(overlay);
    }
    ink.drawPage(pageNumber, overlay);
    wrap.dataset.rendered = '1';
  } catch (err) {
    wrap.classList.add('pdf-error');
    wrap.textContent = `第 ${pageNumber} 頁渲染失敗：${err instanceof Error ? err.message : String(err)}`;
  } finally {
    wrap.dataset.rendering = '';
  }
}

async function openPdf(data: Uint8Array, label: string): Promise<void> {
  setStatus(`載入中：${label}`);
  pagesEl.replaceChildren();
  try {
    const task = pdfjsLib.getDocument({
      data,
      useSystemFonts: true,
      // CJK 文字層靠這兩包；自託管在 webui/dist，file:// 離線可用。
      cMapUrl: './cmaps/',
      cMapPacked: true,
      standardFontDataUrl: './standard_fonts/',
      // JPEG2000/JBIG2 掃描影像需要 wasm；沒有它會刷 JpxError 且圖片空白。
      // 檔案由 public/wasm/ 打包進 webcache（與 cmaps/standard_fonts 同樣相對路徑）。
      wasmUrl: './wasm/',
    });
    doc = await task.promise;
    setStatus(`${label} · ${doc.numPages} 頁`);
    for (let n = 1; n <= doc.numPages; n++) {
      const wrap = document.createElement('div');
      wrap.className = 'pdf-page';
      wrap.dataset.page = String(n);
      wrap.dataset.label = `第 ${n} 頁`;
      const canvas = document.createElement('canvas');
      wrap.appendChild(canvas);
      pagesEl.appendChild(wrap);
      observer.observe(wrap);
    }
  } catch (err) {
    setStatus(`開啟失敗：${err instanceof Error ? err.message : String(err)}`);
  }
}

fileEl.addEventListener('change', () => {
  const file = fileEl.files?.[0];
  if (!file) return;
  void file.arrayBuffer().then((buf) => openPdf(new Uint8Array(buf), file.name));
});

document.getElementById('pdf-zoom-out')?.addEventListener('click', () => {
  zoom = Math.max(0.4, zoom / 1.2);
  refreshZoomLabel();
  rerenderAll();
});
document.getElementById('pdf-zoom-in')?.addEventListener('click', () => {
  zoom = Math.min(3, zoom * 1.2);
  refreshZoomLabel();
  rerenderAll();
});
document.getElementById('pdf-fit')?.addEventListener('click', async () => {
  if (!doc) return;
  const page = await doc.getPage(1);
  const width = page.getViewport({ scale: 1 }).width;
  zoom = Math.max(0.4, Math.min(3, (pagesEl.clientWidth - 64) / width));
  refreshZoomLabel();
  rerenderAll();
});
document.getElementById('pdf-print')?.addEventListener('click', () => window.print());

// 桌面殼：?docUri=<documents.uri> → 走 cefQuery 跟 Kotlin 拿 PDF 位元組（base64）。
type CefResult = { uri: string; base64: string };


async function openFromNative(docUri: string): Promise<void> {
  setStatus('從桌面資料庫載入 PDF…');
  try {
    const raw = (await cefCall('loadPdf', [docUri])) as CefResult;
    if (typeof raw.base64 !== 'string') throw new Error('loadPdf 回傳格式錯誤');
    const binary = atob(raw.base64);
    const bytes = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
    await openPdf(bytes, docUri.split('/').pop() || 'PDF');
  } catch (err) {
    setStatus(`載入失敗：${err instanceof Error ? err.message : String(err)}`);
  }
}

if (docUriParam) void openFromNative(docUriParam);

// 給桌面橋接／原型測試用：直接餵位元組，不走檔案輸入。
export function openPdfBytes(data: Uint8Array, label = 'PDF'): Promise<void> {
  return openPdf(data, label);
}

declare global {
  interface Window {
    openPdfBytes?: (data: Uint8Array, label?: string) => Promise<void>;
    sendPageToAi?: () => Promise<void>;
    pdfRenderThumb?: (page: number, canvas: HTMLCanvasElement) => Promise<void>;
  }
}
window.openPdfBytes = openPdfBytes;
window.pdfRenderThumb = async (page: number, canvas: HTMLCanvasElement) => {
  if (!doc) return;
  const p = await doc.getPage(page);
  const vp = p.getViewport({ scale: 0.18 });
  canvas.width = Math.round(vp.width);
  canvas.height = Math.round(vp.height);
  const ctx = canvas.getContext('2d');
  if (!ctx) return;
  await p.render({ canvas, canvasContext: ctx, viewport: vp }).promise;
};

/** 「整頁送 AI」：抽出目前可見頁的文字，透過橋帶進 AI 面板（Android 整頁送 AI 對等）。 */
window.sendPageToAi = async () => {
  if (!doc) return;
  const wraps = Array.from(pagesEl.querySelectorAll<HTMLElement>('.pdf-page'));
  let visible = wraps[0];
  let best = Infinity;
  for (const w of wraps) {
    const d = Math.abs(w.getBoundingClientRect().top);
    if (d < best) { best = d; visible = w; }
  }
  const pageNo = Number(visible?.dataset.page || 1);
  try {
    const page = await doc.getPage(pageNo);
    const content = await page.getTextContent();
    const text = (content.items as Array<{ str?: string }>)
      .map((i) => i.str || '').join(' ').replace(/\s+/g, ' ').trim().slice(0, 12000);
    await cefCall('aiReceiveText', [`第 ${pageNo} 頁：\n${text}`]);
    await cefCall('libraryOpenAi');
  } catch (e) {
    void cefCall('recordDebug', [`[pdf] 送 AI 失敗：${String(e)}`]);
  }
};
