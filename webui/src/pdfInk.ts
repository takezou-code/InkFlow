import { capFrameDelta, PointerArbiter } from './pdf/touchContractPdf';
import { widthFor, sensitivityFromVelocityWidth } from './ink/inkWidth';

/**
 * M4b 原型：PDF 頁面的手寫覆蓋層。
 * 每頁一塊透明 canvas，指針事件全在 JS（D8 hot path 不過橋）。
 * 點位用「相對頁面的歸一化座標」存，縮放／重渲染都不跑位。
 */

// 殼層設定（Android GlobalSettingsScreen 對等）。
const INK_CFG = new URLSearchParams(location.search);
const FAST_ERASER = INK_CFG.get('fastEraser') === 'true';
const PRESSURE_TAPER = Math.max(0, Math.min(100, Number(INK_CFG.get('pressureTaper')) || 0)) / 100;
const FINGER_DX = Number(INK_CFG.get('fingerOffsetX')) || 0;
const FINGER_DY = Number(INK_CFG.get('fingerOffsetY')) || 0;
const AUTO_SWITCH_BACK = INK_CFG.get('autoSwitchBack') === 'true';
/** 殼層「粗細跟手速度」0..100；曲線本體在 inkWidth.ts（鏡射平板 InkWidthModel）。 */
const VELOCITY_WIDTH_PERCENT = Number(INK_CFG.get('velocityWidth')) || 0;
const WIDTH_SENSITIVITY = sensitivityFromVelocityWidth(VELOCITY_WIDTH_PERCENT);

export interface PdfInkPoint {
  x: number; // 0..1，相對頁寬
  y: number; // 0..1，相對頁高
  w: number;
}

export interface PdfInkStroke {
  id: string;
  page: number; // 1-based
  color: string;
  width: number;
  points: PdfInkPoint[];
}

type Op = { kind: 'add' | 'remove'; stroke: PdfInkStroke };

// PDF 頁面本身是白紙，无论是在深色殼還是淺色殼，筆色都需要看得見。
// 黑/紅/藍/金在白紙上都清楚，維持固定即可（PDF 不同於 Flow 的深色底稿）。
const CUSTOM_PALETTE = (INK_CFG.get('palette') || '')
  .split(',').map((s) => s.trim()).filter((s) => /^#[0-9a-fA-F]{6}$/.test(s));
const COLORS = CUSTOM_PALETTE.length ? CUSTOM_PALETTE : ['#cf222e', '#0969da', '#1f2328', '#9a6700'];

/** 與 Flow 手寫同一設計：原型用 localStorage，桌面殼走 native bridge。 */
export interface PdfInkStore {
  load(key: string): Promise<PdfInkStroke[]>;
  save(key: string, strokes: PdfInkStroke[]): Promise<void>;
}

function isStroke(x: unknown): x is PdfInkStroke {
  if (typeof x !== 'object' || x === null) return false;
  const s = x as Partial<PdfInkStroke>;
  return (
    typeof s.id === 'string' &&
    typeof s.page === 'number' &&
    typeof s.color === 'string' &&
    typeof s.width === 'number' &&
    Array.isArray(s.points) &&
    s.points.every(
      (p) =>
        typeof p === 'object' &&
        p !== null &&
        typeof (p as PdfInkPoint).x === 'number' &&
        typeof (p as PdfInkPoint).y === 'number' &&
        typeof (p as PdfInkPoint).w === 'number'
    )
  );
}

export class LocalPdfInkStore implements PdfInkStore {
  async load(key: string): Promise<PdfInkStroke[]> {
    try {
      const raw = localStorage.getItem(`inkflow.pdfink.${key}`);
      if (!raw) return [];
      const parsed: unknown = JSON.parse(raw);
      return Array.isArray(parsed) ? parsed.filter(isStroke) : [];
    } catch {
      return [];
    }
  }
  async save(key: string, strokes: PdfInkStroke[]): Promise<void> {
    try {
      localStorage.setItem(`inkflow.pdfink.${key}`, JSON.stringify(strokes));
    } catch {
      // 原型 quota 超標略過。
    }
  }
}

export interface PdfInk {
  /** 非同步讀完後才讓使用者畫。 */
  readonly ready: Promise<void>;
  setTool(tool: 'pen' | 'eraser'): void;
  setColor(color: string): void;
  undo(): void;
  redo(): void;
  clear(): void;
  drawPage(page: number, canvas: HTMLCanvasElement): void;
  destroy(): void;
}

/** 設定頁的筆寬由殼層用 ?penWidth= 帶進來。 */
const PEN_WIDTH: number = (() => {
  const v = Number(new URLSearchParams(location.search).get('penWidth'));
  return Number.isFinite(v) && v >= 1 && v <= 8 ? v : 2.5;
})();

export function createPdfInk(
  key: string,
  toolbar: HTMLElement,
  store: PdfInkStore,
  onDirty: () => void = () => {}
): PdfInk {
  let strokes: PdfInkStroke[] = [];
  let undoStack: Op[] = [];
  let redoStack: Op[] = [];
  let tool: 'pen' | 'eraser' = 'pen';
  let lastMoveAt = performance.now();
  let color = COLORS[0];
  let active: PdfInkStroke | null = null;
  const arbiter = new PointerArbiter();

  // 桌面橋接是非同步；先空陣列，ready 完成後再畫。
  const ready = store.load(key).then((loaded) => {
    strokes = loaded;
    for (const page of new Set(strokes.map((s) => s.page))) redrawPage(page);
  });

  function persist(): void {
    onDirty();
    void store.save(key, strokes).catch((err: unknown) => {
      console.error('[pdfInk] save failed', err);
    });
  }

  function mk(label: string, cls: string, onClick: () => void, title?: string): HTMLButtonElement {
    const b = document.createElement('button');
    b.type = 'button';
    b.className = `pdf-ink-btn ${cls}`;
    b.textContent = label;
    if (title) b.title = title;
    b.addEventListener('click', onClick);
    return b;
  }

  const penBtn = mk('筆', 'tool', () => setTool('pen'));
  const eraserBtn = mk('橡皮', 'tool', () => setTool('eraser'));
  const colorBtns = COLORS.map((c) => {
    const b = mk('', 'color', () => setColor(c), c);
    b.style.backgroundColor = c;
    return b;
  });
  const undoBtn = mk('復原', 'action', () => undo());
  const redoBtn = mk('重做', 'action', () => redo());
  const clearBtn = mk('清除', 'action', () => clear());
  toolbar.append(penBtn, eraserBtn, ...colorBtns, undoBtn, redoBtn, clearBtn);

  function refresh(): void {
    penBtn.classList.toggle('active', tool === 'pen');
    eraserBtn.classList.toggle('active', tool === 'eraser');
    for (const b of colorBtns) b.classList.toggle('active', b.title === color);
  }
  refresh();

  function redrawPage(page: number): void {
    const canvas = document.querySelector<HTMLCanvasElement>(`.pdf-ink[data-page="${page}"]`);
    if (!canvas) return;
    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    const w = canvas.clientWidth;
    const h = canvas.clientHeight;
    if (w === 0 || h === 0) return;
    if (canvas.width !== Math.round(w * dpr) || canvas.height !== Math.round(h * dpr)) {
      canvas.width = Math.round(w * dpr);
      canvas.height = Math.round(h * dpr);
    }
    const ctx = canvas.getContext('2d');
    if (!ctx) return;
    ctx.setTransform(1, 0, 0, 1, 0, 0);
    ctx.clearRect(0, 0, canvas.width, canvas.height);
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.lineCap = 'round';
    ctx.lineJoin = 'round';
    for (const s of strokes) {
      if (s.page !== page || s.points.length === 0) continue;
      ctx.strokeStyle = s.color;
      ctx.lineWidth = s.width;
      ctx.beginPath();
      ctx.moveTo(s.points[0].x * w, s.points[0].y * h);
      for (let i = 1; i < s.points.length; i++) ctx.lineTo(s.points[i].x * w, s.points[i].y * h);
      ctx.stroke();
    }
  }

  function drawPage(page: number, canvas: HTMLCanvasElement): void {
    if (canvas.dataset.bound === '1') {
      redrawPage(page);
      return;
    }
    canvas.dataset.bound = '1';
    const pointOf = (e: PointerEvent) => {
      const r = canvas.getBoundingClientRect();
      const touch = e.pointerType === 'touch';
      const taper = PRESSURE_TAPER > 0 && e.pointerType === 'pen'
        ? 1 - PRESSURE_TAPER * (1 - (e.pressure > 0 ? Math.max(0.15, Math.min(1, e.pressure)) : 1))
        : 1;
      return {
        x: Math.max(0, Math.min(1, (e.clientX - r.left - (touch ? FINGER_DX : 0)) / r.width)),
        y: Math.max(0, Math.min(1, (e.clientY - r.top - (touch ? FINGER_DY : 0)) / r.height)),
        w: taper,
      };
    };
    const eraseAt = (x: number, y: number) => {
      const r = (FAST_ERASER ? 28 : 14) / Math.max(canvas.clientWidth, 1);
      for (let i = strokes.length - 1; i >= 0; i--) {
        const s = strokes[i];
        if (s.page !== page) continue;
        const hit = s.points.some((p) => Math.hypot(p.x - x, p.y - y) <= r);
        if (hit) {
          const [removed] = strokes.splice(i, 1);
          undoStack.push({ kind: 'remove', stroke: removed });
          redoStack = [];
          persist();
          redrawPage(page);
          return;
        }
      }
    };

    canvas.addEventListener('pointerdown', (e: PointerEvent) => {
      if (!arbiter.tryAcquire(e.pointerId)) return; // 贏家全拿：第二根手指只旁觀
      e.preventDefault();
      try { canvas.setPointerCapture(e.pointerId); } catch { /* 合成事件忽略 */ }
      const p = pointOf(e);
      if (tool === 'eraser') {
        eraseAt(p.x, p.y);
        return;
      }
      active = {
        id: `${Date.now()}-${Math.random().toString(36).slice(2, 8)}`,
        page,
        color,
        width: PEN_WIDTH,
        points: [p],
      };
    });
    canvas.addEventListener('pointermove', (e: PointerEvent) => {
      if (!active || active.page !== page || !arbiter.isWinner(e.pointerId)) return;
      e.preventDefault();
      const last = active.points[active.points.length - 1];
      const p = pointOf(e);
      const w = Math.max(canvas.clientWidth, 1);
      const h = Math.max(canvas.clientHeight, 1);
      const capped = capFrameDelta((p.x - last.x) * w, (p.y - last.y) * h);
      if (capped.dx === 0 && capped.dy === 0) return;
      const now = performance.now();
      const dt = Math.max(1, now - lastMoveAt);
      lastMoveAt = now;
      // 與平板同一條寬度曲線（inkWidth.ts = InkWidthModel 的鏡射）：
      // 上一個樣本的實際寬度做平滑，速度越快越細。
      const dist = Math.hypot(capped.dx, capped.dy);
      const nextW = widthFor(dist, dt, last.w, p.w, false, WIDTH_SENSITIVITY);
      active.points.push({
        x: last.x + capped.dx / w, y: last.y + capped.dy / h,
        w: nextW,
      });
      redrawPage(page);
    });
    const finish = (e?: PointerEvent) => {
      if (e && !arbiter.isWinner(e.pointerId)) return;
      if (e) arbiter.release(e.pointerId);
      if (!active) return;
      strokes.push(active);
      undoStack.push({ kind: 'add', stroke: active });
      redoStack = [];
      active = null;
      persist();
      redrawPage(page);
    };
    canvas.addEventListener('pointerup', (e) => {
      finish(e);
      if (tool === 'eraser' && AUTO_SWITCH_BACK) setTool('pen');
    });
    canvas.addEventListener('pointercancel', finish);
    redrawPage(page);
  }

  function setTool(next: 'pen' | 'eraser'): void { tool = next; refresh(); }
  function setColor(next: string): void { color = next; refresh(); }

  function undo(): void {
    const op = undoStack.pop();
    if (!op) return;
    if (op.kind === 'add') strokes = strokes.filter((s) => s.id !== op.stroke.id);
    else strokes.push(op.stroke);
    redoStack.push(op);
    persist();
    for (const p of new Set(strokes.map((s) => s.page))) redrawPage(p);
  }

  function redo(): void {
    const op = redoStack.pop();
    if (!op) return;
    if (op.kind === 'add') strokes.push(op.stroke);
    else strokes = strokes.filter((s) => s.id !== op.stroke.id);
    undoStack.push(op);
    persist();
    redrawPage(op.stroke.page);
  }

  function clear(): void {
    if (strokes.length === 0) return;
    const pages = new Set(strokes.map((s) => s.page));
    for (const s of strokes) undoStack.push({ kind: 'remove', stroke: s });
    strokes = [];
    redoStack = [];
    persist();
    for (const p of pages) redrawPage(p);
  }

  return { ready, setTool, setColor, undo, redo, clear, drawPage, destroy() { toolbar.replaceChildren(); } };
}
