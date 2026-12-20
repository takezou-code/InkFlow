/**
 * PDF 註解層（Android 對等）：文字 / 螢光筆 / 形狀 / 印章 / 圖片 / 書籤 / 套索。
 * 與手寫分開存（pdf_annotations 表），座標全部歸一化 0..1，縮放/重渲染不跑位。
 */
import { cefCall } from './pdfRpc';
import { icon } from './ui/icons';

type Kind = 'text' | 'stamp' | 'shape' | 'highlight' | 'image' | 'bookmark' | 'lasso' | 'background';
type Shape = 'rect' | 'ellipse' | 'line' | 'arrow';

interface AnnData {
  x: number;
  y: number;
  x2?: number;
  y2?: number;
  text?: string;
  color?: string;
  fontSize?: number;
  width?: number;
  shape?: Shape;
  src?: string;
  label?: string;
  style?: string;
  points?: Array<[number, number]>;
}

interface Ann {
  id: string;
  page: number;
  kind: Kind;
  data: AnnData;
}

export interface PdfAnnotations {
  reload(): Promise<void>;
}

const STAMPS = ['重要', '已讀', '待確認', '✓', '?', '★'];
const CONFIG = new URLSearchParams(location.search);
const HL_COLOR = CONFIG.get('hlColor') || '#ffd33d';
const HL_WIDTH = Math.max(4, Math.min(48, Number(CONFIG.get('hlWidth')) || 12));
const ACCENT = CONFIG.get('accent') || '#58a6ff';
const COLORS = [HL_COLOR, '#ff7b72', '#79c0ff', '#7ee787', '#f0f6fc'];

function uid(): string {
  return `${Date.now()}-${Math.random().toString(36).slice(2, 8)}`;
}

function pct(v: number): string {
  return `${(v * 100).toFixed(3)}%`;
}

export function createPdfAnnotations(
  docUri: string,
  pagesEl: HTMLElement,
  inkToolbar: HTMLElement
): PdfAnnotations {
  let anns: Ann[] = [];
  let tool: 'select' | Kind = 'select';
  let shape: Shape = 'rect';
  let stamp = STAMPS[0];
  let color = COLORS[0];
  let pendingImage: string | null = null;
  let saveTimer = 0;
  const layers = new Map<number, HTMLElement>();
  const selected = new Set<string>();

  // ---- 工具列 ------------------------------------------------------------
  const mkBtn = (label: string, title: string, onClick: () => void): HTMLButtonElement => {
    const b = document.createElement('button');
    b.className = 'pdf-ann-btn';
    b.textContent = label;
    b.title = title;
    b.onclick = (e) => { e.stopPropagation(); onClick(); };
    inkToolbar.appendChild(b);
    return b;
  };

  const buttons: Record<string, HTMLButtonElement> = {};
  const setTool = (t: typeof tool) => {
    tool = t;
    document.body.classList.toggle('anno-active', t !== 'select');
    Object.entries(buttons).forEach(([k, b]) => b.classList.toggle('active', k === t));
    shapeBar.style.display = t === 'shape' ? 'inline-flex' : 'none';
    stampBar.style.display = t === 'stamp' ? 'inline-flex' : 'none';
  };

  buttons.select = mkBtn('選取', '選取/移動註解（Delete 刪除）', () => setTool('select'));
  buttons.text = mkBtn('文字', '在頁面放置文字', () => setTool('text'));
  buttons.highlight = mkBtn('螢光筆', '拖曳畫螢光標註', () => setTool('highlight'));
  buttons.shape = mkBtn('形狀', '拖曳畫矩形/圓形/線/箭頭', () => setTool('shape'));
  buttons.stamp = mkBtn('印章', '放置常用印章', () => setTool('stamp'));
  buttons.image = mkBtn('圖片', '選擇圖片後点击頁面放置', () => {
    const input = document.createElement('input');
    input.type = 'file';
    input.accept = 'image/*';
    input.onchange = () => {
      const f = input.files?.[0];
      if (!f) return;
      const reader = new FileReader();
      reader.onload = () => { pendingImage = String(reader.result ?? ''); setTool('image'); };
      reader.readAsDataURL(f);
    };
    input.click();
  });
  buttons.bookmark = mkBtn('書籤', '切換本頁書籤', () => setTool('bookmark'));
  buttons.lasso = mkBtn('套索', '圈選一塊區域（可複製/刪除）', () => setTool('lasso'));

  const shapeBar = document.createElement('span');
  shapeBar.className = 'anno-subbar';
  shapeBar.style.display = 'none';
  (['rect', 'ellipse', 'line', 'arrow'] as Shape[]).forEach((s) => {
    const b = document.createElement('button');
    b.className = 'pdf-ann-btn';
    b.textContent = { rect: '□', ellipse: '○', line: '／', arrow: '→' }[s];
    b.title = s;
    b.onclick = (e) => { e.stopPropagation(); shape = s; setTool('shape'); };
    shapeBar.appendChild(b);
  });
  inkToolbar.appendChild(shapeBar);

  const stampBar = document.createElement('span');
  stampBar.className = 'anno-subbar';
  stampBar.style.display = 'none';
  STAMPS.forEach((s) => {
    const b = document.createElement('button');
    b.className = 'pdf-ann-btn';
    b.textContent = s;
    b.onclick = (e) => { e.stopPropagation(); stamp = s; setTool('stamp'); };
    stampBar.appendChild(b);
  });
  inkToolbar.appendChild(stampBar);

  const colorBar = document.createElement('span');
  colorBar.className = 'anno-subbar';
  COLORS.forEach((c) => {
    const b = document.createElement('button');
    b.className = 'pdf-ann-btn color';
    b.style.background = c;
    b.title = c;
    b.onclick = (e) => { e.stopPropagation(); color = c; };
    colorBar.appendChild(b);
  });
  inkToolbar.appendChild(colorBar);

  const pageBtn = mkBtn('頁面', '頁面操作：新增/刪除/移動/旋轉/匯出', () => togglePagePanel());
  const bookmarkBtn = mkBtn('書籤列表', '顯示已加書籤的頁碼', () => toggleBookmarkList());

  // ---- 頁面操作面板 ------------------------------------------------------
  const pagePanel = document.createElement('div');
  pagePanel.className = 'anno-panel';
  pagePanel.style.display = 'none';
  pagePanel.innerHTML = `
    <div class="anno-panel-title">頁面操作</div>
    <div>目前頁：<b id="anno-current-page">1</b> / <span id="anno-total-page">?</span></div>
    <button data-op="insert">${icon('plus')} 新增空白頁（往後）</button>
    <select id="anno-paper"><option value="A4">A4</option><option value="A5">A5</option><option value="LETTER">Letter</option></select>
    <button data-op="insert-sized">${icon('plus')} 新增指定尺寸頁</button>
    <button data-op="delete">${icon('trash')} 刪除本頁</button>
    <button data-op="left">${icon('rotate-left')} 左轉 90°</button>
    <button data-op="right">${icon('rotate-right')} 右轉 90°</button>
    <button data-op="export">${icon('download')} 匯出本頁 PDF</button>
    <select id="anno-bg"><option value="BLANK">空白</option><option value="LINED">橫線</option><option value="GRID">方格</option><option value="DOT">點格</option></select>
    <button data-op="set-bg">套用頁面底圖</button>
  `;
  document.body.appendChild(pagePanel);

  let currentPage = 1;
  let totalPages = 0;
  const note = (msg: string) => console.log(`[pdf-annotations] ${msg}`);

  const callPages = async (method: string, args: unknown[]): Promise<number | null> => {
    try {
      const r = await cefCall(method, [docUri, ...args]) as Record<string, unknown>;
      if (typeof r?.error === 'string') throw new Error(r.error);
      return typeof r?.count === 'number' ? r.count : null;
    } catch (e) {
      note(`page op failed: ${String(e)}`);
      return null;
    }
  };

  pagePanel.querySelectorAll<HTMLButtonElement>('button[data-op]').forEach((b) => {
    b.onclick = async () => {
      const op = b.dataset.op;
      if (op === 'insert') await callPages('pdfInsertPage', [currentPage]);
      if (op === 'insert-sized') {
        const paper = (document.getElementById('anno-paper') as HTMLSelectElement)?.value || 'A4';
        await callPages('pdfInsertPageSized', [currentPage, paper]);
      }
      if (op === 'delete') await callPages('pdfDeletePages', [[currentPage]]);
      if (op === 'left') await callPages('pdfRotatePage', [currentPage, -90]);
      if (op === 'right') await callPages('pdfRotatePage', [currentPage, 90]);
      if (op === 'export') {
        try {
          const r = await cefCall('pdfExportWithInk', [docUri, [currentPage], `第${currentPage}頁（含註解）.pdf`]) as Record<string, unknown>;
          note(`exported ${String(r?.uri ?? '')}`);
        } catch (e) { note(`export failed ${String(e)}`); }
      }
      if (op === 'set-bg') {
        const style = (document.getElementById('anno-bg') as HTMLSelectElement)?.value || 'BLANK';
        await cefCall('pdfSetPageBackground', [docUri, currentPage, style]);
        applyBackground(currentPage, style);
      }
      // 頁碼可能變了 → 整份重載（webui 會重新向橋要 PDF bytes）。
      location.reload();
    };
  });

  function togglePagePanel(): void {
    pagePanel.style.display = pagePanel.style.display === 'none' ? 'block' : 'none';
    (document.getElementById('anno-current-page') as HTMLElement).textContent = String(currentPage);
    (document.getElementById('anno-total-page') as HTMLElement).textContent = String(totalPages);
  }

  const bookmarkList = document.createElement('div');
  bookmarkList.className = 'anno-panel';
  bookmarkList.style.display = 'none';
  document.body.appendChild(bookmarkList);

  function toggleBookmarkList(): void {
    bookmarkList.style.display = bookmarkList.style.display === 'none' ? 'block' : 'none';
    const pages = anns.filter((a) => a.kind === 'bookmark').map((a) => a.page).sort((a, b) => a - b);
    bookmarkList.innerHTML = `<div class="anno-panel-title">書籤</div>` +
      (pages.length ? pages.map((p) => `<button data-page="${p}">第 ${p} 頁</button>`).join('') : '<div class="oc-muted">尚無書籤</div>');
    bookmarkList.querySelectorAll<HTMLButtonElement>('button[data-page]').forEach((b) => {
      b.onclick = () => {
        const p = Number(b.dataset.page);
        const wrap = pagesEl.querySelector<HTMLElement>(`.pdf-page[data-page="${p}"]`);
        wrap?.scrollIntoView({ block: 'start' });
      };
    });
  }

  // ---- 弹出輸入框（JCEF 不保證支援 window.prompt） -------------------------
  function promptText(initial: string, onOk: (v: string) => void): void {
    const modal = document.createElement('div');
    modal.className = 'anno-modal';
    modal.innerHTML = `<div class="anno-modal-box"><input value="${initial.replace(/"/g, '&quot;')}" placeholder="輸入文字" /><button data-ok>確定</button><button data-cancel>取消</button></div>`;
    document.body.appendChild(modal);
    const input = modal.querySelector('input') as HTMLInputElement;
    input.focus();
    const close = () => modal.remove();
    (modal.querySelector('[data-ok]') as HTMLElement).onclick = () => { onOk(input.value); close(); };
    (modal.querySelector('[data-cancel]') as HTMLElement).onclick = close;
    input.onkeydown = (e) => {
      if (e.key === 'Enter') { onOk(input.value); close(); }
      if (e.key === 'Escape') close();
    };
  }

  // ---- 資料持久化 --------------------------------------------------------
  function scheduleSave(): void {
    window.clearTimeout(saveTimer);
    saveTimer = window.setTimeout(() => {
      note(`saving ${anns.length} annotations`);
      void cefCall('savePdfAnnotations', [docUri, JSON.stringify(anns)])
        .then((r) => note(`save result ${JSON.stringify(r)}`))
        .catch((e) => note(`save failed ${String(e)}`));
    }, 500);
  }

  function add(a: Ann): void {
    anns.push(a);
    note(`added ${a.kind} on page ${a.page}, total ${anns.length}`);
    scheduleSave();
    renderPage(a.page);
    if (a.kind === 'bookmark') bookmarkList.style.display = 'none';
  }

  function removeSelected(): void {
    if (selected.size === 0) return;
    const pages = new Set<number>();
    anns.filter((a) => selected.has(a.id)).forEach((a) => pages.add(a.page));
    anns = anns.filter((a) => !selected.has(a.id));
    selected.clear();
    pages.forEach(renderPage);
    scheduleSave();
  }

  document.addEventListener('keydown', (e) => {
    if ((e.key === 'Delete' || e.key === 'Backspace') && selected.size > 0 &&
        !(document.activeElement instanceof HTMLInputElement)) {
      e.preventDefault();
      removeSelected();
    }
  });

  // ---- 每頁覆蓋層 --------------------------------------------------------
  function norm(e: PointerEvent, wrap: HTMLElement): [number, number] {
    const r = wrap.getBoundingClientRect();
    return [
      Math.max(0, Math.min(1, (e.clientX - r.left) / r.width)),
      Math.max(0, Math.min(1, (e.clientY - r.top) / r.height)),
    ];
  }

  function attach(wrap: HTMLElement): void {
    const page = Number(wrap.dataset.page);
    if (!Number.isFinite(page) || layers.has(page)) return;
    const layer = document.createElement('div');
    layer.className = 'anno-layer';
    wrap.appendChild(layer);
    layers.set(page, layer);

    let start: [number, number] | null = null;
    wrap.addEventListener('pointerdown', (e) => {
      if (e.button !== 0) return;
      currentPage = page;
      const [x, y] = norm(e, wrap);
      if (tool === 'select') return;
      e.preventDefault();
      if (tool === 'text') {
        promptText('', (text) => { if (text.trim()) add({ id: uid(), page, kind: 'text', data: { x, y, text, color, fontSize: 16 } }); });
        return;
      }
      if (tool === 'stamp') {
        add({ id: uid(), page, kind: 'stamp', data: { x, y, text: stamp, color } });
        return;
      }
      if (tool === 'image' && pendingImage) {
        add({ id: uid(), page, kind: 'image', data: { x, y, src: pendingImage } });
        pendingImage = null;
        setTool('select');
        return;
      }
      if (tool === 'bookmark') {
        const existing = anns.find((a) => a.page === page && a.kind === 'bookmark');
        if (existing) {
          anns = anns.filter((a) => a.id !== existing.id);
          scheduleSave();
          renderPage(page);
        } else add({ id: uid(), page, kind: 'bookmark', data: { x, y } });
        return;
      }
      start = [x, y];
      const move = (ev: PointerEvent) => {
        if (!start) return;
        const [x2, y2] = norm(ev, wrap);
        renderDraft(page, start, [x2, y2]);
      };
      const up = (ev: PointerEvent) => {
        window.removeEventListener('pointermove', move);
        window.removeEventListener('pointerup', up);
        if (!start) return;
        const [x2, y2] = norm(ev, wrap);
        const kind: Kind = tool === 'lasso' ? 'lasso' : tool === 'shape' ? 'shape' : 'highlight';
        add({
          id: uid(), page, kind,
          data: { x: start[0], y: start[1], x2, y2, color: kind === 'highlight' ? HL_COLOR : color, width: HL_WIDTH, shape, points: kind === 'lasso' ? [[start[0], start[1]], [x2, y2]] : undefined },
        });
        start = null;
        clearDraft(page);
      };
      window.addEventListener('pointermove', move);
      window.addEventListener('pointerup', up);
    });
    renderPage(page);
  }

  function applyBackground(page: number, style: string): void {
    const wrap = pagesEl.querySelector<HTMLElement>(`.pdf-page[data-page="${page}"]`);
    if (!wrap) return;
    wrap.dataset.bg = style;
    const canvas = wrap.querySelector('canvas');
    if (canvas) {
      (canvas as HTMLElement).style.backgroundImage = style === 'LINED'
        ? 'repeating-linear-gradient(to bottom, transparent 0 31px, #c9d1d9 31px 32px)'
        : style === 'GRID'
          ? 'linear-gradient(#d0d7de 1px, transparent 1px), linear-gradient(90deg, #d0d7de 1px, transparent 1px)'
          : style === 'DOT'
            ? 'radial-gradient(#8b949e 1px, transparent 1px)'
            : '';
      if (style === 'GRID') (canvas as HTMLElement).style.backgroundSize = '24px 24px';
      if (style === 'DOT') (canvas as HTMLElement).style.backgroundSize = '20px 20px';
    }
  }

  function clearDraft(page: number): void {
    const layer = layers.get(page);
    layer?.querySelector('.anno-draft')?.remove();
  }

  function renderDraft(page: number, a: [number, number], b: [number, number]): void {
    const layer = layers.get(page);
    if (!layer) return;
    clearDraft(page);
    const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    svg.setAttribute('class', 'anno-draft anno-svg');
    svg.setAttribute('viewBox', '0 0 100 100');
    svg.setAttribute('preserveAspectRatio', 'none');
    const rect = document.createElementNS('http://www.w3.org/2000/svg', 'rect');
    rect.setAttribute('x', String(a[0] * 100));
    rect.setAttribute('y', String(a[1] * 100));
    rect.setAttribute('width', String(Math.abs(b[0] - a[0]) * 100));
    rect.setAttribute('height', String(Math.abs(b[1] - a[1]) * 100));
    rect.setAttribute('fill', 'none');
    rect.setAttribute('stroke', color);
    rect.setAttribute('stroke-width', '0.4');
    svg.appendChild(rect);
    layer.appendChild(svg);
  }

  function renderPage(page: number): void {
    const layer = layers.get(page);
    if (!layer) return;
    layer.innerHTML = '';
    for (const a of anns.filter((x) => x.page === page)) renderAnn(layer, a);
  }

  function renderAnn(layer: HTMLElement, a: Ann): void {
    const d = a.data;
    if (a.kind === 'text') {
      const el = document.createElement('div');
      el.className = 'anno-item anno-text' + (selected.has(a.id) ? ' selected' : '');
      el.textContent = d.text ?? '';
      el.style.left = pct(d.x);
      el.style.top = pct(d.y);
      el.style.color = d.color ?? '#1f2328';
      el.style.fontSize = `${d.fontSize ?? 16}px`;
      el.onclick = (e) => { e.stopPropagation(); if (tool === 'select') { selected.clear(); selected.add(a.id); renderPage(a.page); } };
      layer.appendChild(el);
      return;
    }
    if (a.kind === 'stamp') {
      const el = document.createElement('div');
      el.className = 'anno-item anno-stamp' + (selected.has(a.id) ? ' selected' : '');
      el.textContent = d.text ?? '';
      el.style.left = pct(d.x);
      el.style.top = pct(d.y);
      el.style.color = d.color ?? '#cf222e';
      el.onclick = (e) => { e.stopPropagation(); if (tool === 'select') { selected.clear(); selected.add(a.id); renderPage(a.page); } };
      layer.appendChild(el);
      return;
    }
    if (a.kind === 'image') {
      const img = document.createElement('img');
      img.className = 'anno-item anno-image';
      img.src = d.src ?? '';
      img.style.left = pct(d.x);
      img.style.top = pct(d.y);
      layer.appendChild(img);
      return;
    }
    if (a.kind === 'bookmark') {
      const el = document.createElement('div');
      el.className = 'anno-item anno-bookmark';
      el.innerHTML = icon('bookmark');
      el.style.left = '96%';
      el.style.top = '1%';
      layer.appendChild(el);
      return;
    }
    // shape / highlight / lasso → SVG（viewBox 0..100，preserveAspectRatio none 讓比例隨頁面）
    const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    svg.setAttribute('class', 'anno-svg');
    svg.setAttribute('viewBox', '0 0 100 100');
    svg.setAttribute('preserveAspectRatio', 'none');
    const x = d.x * 100, y = d.y * 100;
    const x2 = (d.x2 ?? d.x) * 100, y2 = (d.y2 ?? d.y) * 100;
    const set = (el: SVGElement) => {
      el.setAttribute('fill', a.kind === 'highlight' ? (d.color ?? '#ffd33d') : 'none');
      el.setAttribute('fill-opacity', a.kind === 'highlight' ? '0.3' : '0');
      el.setAttribute('stroke', d.color ?? '#cf222e');
      el.setAttribute('stroke-width', a.kind === 'highlight' ? '0.1' : '0.4');
      if (selected.has(a.id)) el.setAttribute('stroke-dasharray', '1 0.6');
      return el;
    };
    if (a.kind === 'highlight' || a.kind === 'shape' && d.shape === 'rect') {
      const r = set(document.createElementNS('http://www.w3.org/2000/svg', 'rect'));
      r.setAttribute('x', String(Math.min(x, x2)));
      const pad = a.kind === 'highlight' ? (d.width ?? HL_WIDTH) / 200 : 0;
      r.setAttribute('y', String(Math.min(y, y2) - pad));
      r.setAttribute('width', String(Math.abs(x2 - x)));
      r.setAttribute('height', String(Math.abs(y2 - y) + pad * 2));
      svg.appendChild(r);
    } else if (a.kind === 'shape' && d.shape === 'ellipse') {
      const e = set(document.createElementNS('http://www.w3.org/2000/svg', 'ellipse'));
      e.setAttribute('cx', String((x + x2) / 2));
      e.setAttribute('cy', String((y + y2) / 2));
      e.setAttribute('rx', String(Math.abs(x2 - x) / 2));
      e.setAttribute('ry', String(Math.abs(y2 - y) / 2));
      svg.appendChild(e);
    } else if (a.kind === 'lasso') {
      const pts = (d.points ?? [[d.x, d.y], [d.x2 ?? d.x, d.y2 ?? d.y]])
        .map((p) => `${p[0] * 100},${p[1] * 100}`).join(' ');
      const poly = set(document.createElementNS('http://www.w3.org/2000/svg', 'polyline'));
      poly.setAttribute('points', pts);
      svg.appendChild(poly);
      const bubble = document.createElement('div');
      bubble.className = 'anno-bubble';
      bubble.innerHTML = '<button data-copy>複製</button><button data-extract>提取到新頁</button><button data-del>刪除</button>';
      bubble.style.left = pct(Math.min(d.x, d.x2 ?? d.x));
      bubble.style.top = pct(Math.min(d.y, d.y2 ?? d.y));
      (bubble.querySelector('[data-copy]') as HTMLElement).onclick = () => {
        void navigator.clipboard?.writeText(`[圈選] 第 ${a.page} 頁`).catch(() => {});
      };
      (bubble.querySelector('[data-extract]') as HTMLElement).onclick = () => {
        const wrap = pagesEl.querySelector<HTMLElement>(`.pdf-page[data-page="${a.page}"]`);
        const source = wrap?.querySelector('canvas') as HTMLCanvasElement | null;
        if (!source) return;
        const x1 = Math.min(d.x, d.x2 ?? d.x), x2 = Math.max(d.x, d.x2 ?? d.x);
        const y1 = Math.min(d.y, d.y2 ?? d.y), y2 = Math.max(d.y, d.y2 ?? d.y);
        const sx = Math.round(x1 * source.width), sy = Math.round(y1 * source.height);
        const sw = Math.max(1, Math.round((x2 - x1) * source.width));
        const sh = Math.max(1, Math.round((y2 - y1) * source.height));
        const crop = document.createElement('canvas');
        crop.width = sw; crop.height = sh;
        crop.getContext('2d')?.drawImage(source, sx, sy, sw, sh, 0, 0, sw, sh);
        void cefCall('pdfExtractRegion', [docUri, a.page, crop.toDataURL('image/png')])
          .then(() => location.reload())
          .catch((e) => note(`extract failed ${String(e)}`));
      };
      (bubble.querySelector('[data-del]') as HTMLElement).onclick = () => {
        anns = anns.filter((z) => z.id !== a.id);
        scheduleSave();
        renderPage(a.page);
      };
      layer.appendChild(bubble);
    } else {
      const line = set(document.createElementNS('http://www.w3.org/2000/svg', 'line'));
      line.setAttribute('x1', String(x)); line.setAttribute('y1', String(y));
      line.setAttribute('x2', String(x2)); line.setAttribute('y2', String(y2));
      svg.appendChild(line);
    }
    layer.appendChild(svg);
  }

  // ---- 載入／訂閱新頁 ----------------------------------------------------
  const observer = new MutationObserver(() => {
    pagesEl.querySelectorAll<HTMLElement>('.pdf-page').forEach(attach);
    totalPages = pagesEl.querySelectorAll('.pdf-page').length;
  });
  observer.observe(pagesEl, { childList: true, subtree: false });

  const reload = async () => {
    try {
      const raw = await cefCall('listPdfAnnotations', [docUri]) as unknown;
      const arr = Array.isArray(raw) ? raw : [];
      anns = arr.map((x) => {
        const o = x as Record<string, unknown>;
        return {
          id: String(o.id ?? uid()),
          page: Number(o.page ?? 1),
          kind: String(o.kind ?? 'text') as Kind,
          data: (o.data && typeof o.data === 'object' ? o.data : {}) as AnnData,
        };
      });
      anns.forEach((a) => {
        renderPage(a.page);
        if (a.kind === 'background') applyBackground(a.page, String(a.data.style ?? 'BLANK'));
      });
      if (bookmarkList.style.display !== 'none') toggleBookmarkList();
      note(`loaded ${anns.length} annotations`);
    } catch (e) {
      note(`load failed ${String(e)}`);
    }
  };

  document.documentElement.style.setProperty('--accent', ACCENT);
  setTool('select');
  void reload();
  pageBtn.title = `頁面操作（目前第 ${currentPage} 頁）`;
  bookmarkBtn.title = '書籤列表';
  return { reload };
}
