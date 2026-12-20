import {
  absolutePoints,
  hitTestStroke,
  pickBlock,
  resolveBox,
  resolveMatch,
  type BlockBox,
  type InkAnchor,
  type InkStroke,
} from './inkMath';
import type { StrokeStore } from './strokeStore';
import { createSaveQueue } from './saveQueue';
import { applyDeltaToBaseline, diffStrokes, snapshotStrokes } from './strokeDelta';
import { capFrameDelta, isForeignPointerMove, PointerArbiter } from '../touch/touchContract';
import { widthFor, sensitivityFromVelocityWidth } from './inkWidth';
import { TwoFingerPan } from '../touch/twoFingerPan';
import {
  FlingVelocity,
  clampFlingVelocity,
  flingStep,
} from '../touch/scrollFling';
import { forcedTheme } from '../ui/themeOverride';
import { icon } from '../ui/icons';
import { notifyNative } from '../bridge/nativeBridge';

/** 原生頂欄（Android）接管工具列；Windows（JCEF）不帶這個參數，維持浮動工具列。 */
const NATIVE_CHROME = new URLSearchParams(location.search).get('chrome') === 'native';

export interface InkLayer {
  /** 原生橋是非同步；caller 應 await 後才讓使用者畫。 */
  readonly ready: Promise<void>;
  setMode(write: boolean): void;
  isWriteMode(): boolean;
  /** 文件切換時重載該份文件的筆跡。 */
  setDocId(docId: string): void;
  /** Markdown 重渲染後重算尺寸並重新解析錨點。 */
  relayout(): void;
  undo(): void;
  redo(): void;
  clear(): void;
  setTool(tool: 'pen' | 'eraser'): void;
  setHand(hand: boolean): void;
  isHand(): boolean;
  setColor(color: string): void;
  /** 原生筆寬滑桿：1–8 CSS px，下一筆開始生效。 */
  setWidth(width: number): void;
  getWidth(): number;
  destroy(): void;
}

type InkOp = { kind: 'add'; stroke: InkStroke } | { kind: 'remove'; stroke: InkStroke };
type Tool = 'pen' | 'eraser';

const PALETTE_DARK = ['#f0f6fc', '#ff7b72', '#79c0ff', '#e3b341'];
const PALETTE_LIGHT = ['#1f2328', '#cf222e', '#0969da', '#9a6700'];

/** 深色主題下黑筆會消失；依主題給一組看得見的調色盤。 */
function palette(): string[] {
  const custom = (new URLSearchParams(location.search).get('palette') || '')
    .split(',').map((s) => s.trim()).filter((s) => /^#[0-9a-fA-F]{6}$/.test(s));
  if (custom.length) return custom;
  const forced = forcedTheme();
  const dark = forced === 'dark' || (forced === null && window.matchMedia('(prefers-color-scheme: dark)').matches);
  return dark ? PALETTE_DARK : PALETTE_LIGHT;
}
// 殼層設定（Android GlobalSettingsScreen 對等）。
const INK_CFG = new URLSearchParams(location.search);
const FAST_ERASER = INK_CFG.get('fastEraser') === 'true';
const PRESSURE_TAPER = Math.max(0, Math.min(100, Number(INK_CFG.get('pressureTaper')) || 0)) / 100;
/**
 * 觸控校正 offset（?fingerOffsetX/Y，殼層已把 dp 換成 CSS px）。
 *
 * 套用規則與原生 `InkCanvas.calPos` 完全同一套：**只對 touch 指標**、
 * `raw + offset`、落筆與移動都套（兩處不一致就是「每筆開頭多一小段」）。
 * 副廠電容筆走 Touch 通道，一樣吃到校正；pen/mouse 不套。
 */
const FINGER_DX = Number(INK_CFG.get('fingerOffsetX')) || 0;
const FINGER_DY = Number(INK_CFG.get('fingerOffsetY')) || 0;
/**
 * 手掌（palm）判定門檻：PointerEvent 的 width/height（CSS px）。
 * 電容筆筆尖接觸 ≈15-25、手指 ≈45-60、手掌 ≈110+；門檻放 88 才不會誤殺手指。
 * 可用 ?palmThreshold= 覆寫。手掌一律忽略：不畫、不進兩指捲動、不丟掉進行中的筆。
 */
const PALM_MIN = Number(INK_CFG.get('palmThreshold')) || 88;
const AUTO_SWITCH_BACK = INK_CFG.get('autoSwitchBack') === 'true';
/** `?input=stylus`：只認觸控筆；手指用來捲動（手掌不會落墨）。Android「僅觸控筆」設定走這條。 */
const STYLUS_ONLY = INK_CFG.get('input') === 'stylus';
/** 殼層「粗細跟手速度」0..100；曲線本體在 inkWidth.ts（鏡射平板 InkWidthModel）。 */
const VELOCITY_WIDTH_PERCENT = Number(INK_CFG.get('velocityWidth')) || 0;
const WIDTH_SENSITIVITY = sensitivityFromVelocityWidth(VELOCITY_WIDTH_PERCENT);
const ERASER_RADIUS = FAST_ERASER ? 28 : 14;

function emptyBox(): BlockBox {
  return { key: '', hint: '', left: 0, top: 0, right: 0, bottom: 0 };
}

/**
 * 手寫覆蓋層：canvas 蓋在 #preview-pane 上，指針事件全在 JS（hot path 不過橋）。
 * 每筆只存「相對於所屬 block 左上角的偏移」＋該 block 的穩定 key/文字前綴；
 * Markdown 改了就重新解析同一個 block，再算回絕對座標（不會跟著行號跑掉）。
 */
/** 設定頁的筆寬由殼層用 ?penWidth= 帶進來；其他人類/舊連結用預設 2.5。 */
let penWidth: number = (() => {
  const v = Number(new URLSearchParams(location.search).get('penWidth'));
  return Number.isFinite(v) && v >= 1 && v <= 8 ? v : 2.5;
})();

export function createInkLayer(
  host: HTMLElement,
  store: StrokeStore,
  docId: string,
  onDirty: () => void = () => {}
): InkLayer {
  const canvas = document.createElement('canvas');
  canvas.className = 'ink-canvas';
  if (STYLUS_ONLY) canvas.classList.add('ink-stylus');
  host.appendChild(canvas);
  const ctx = canvas.getContext('2d');
  if (!ctx) throw new Error('ink canvas 2d context 不可用');

  const toolbar = document.createElement('div');
  toolbar.className = 'ink-toolbar';
  document.body.appendChild(toolbar);

  let currentDocId = docId;
  // 原生橋（cefQuery）是非同步；先空陣列，ready 完成後再 relayout 把筆畫上來。
  let strokes: InkStroke[] = [];
  // 每份文件一份「已落庫」基準（id → JSON 快照）：增量落庫在 save 執行時才 diff。
  // 分文件保存：切換文件後，舊文件還飛行中的快照仍要對舊基準 diff。
  const baselineByDoc = new Map<string, Map<string, string>>();
  const ready = store.load(currentDocId).then((loaded) => {
    strokes = loaded;
    baselineByDoc.set(currentDocId, snapshotStrokes(loaded));
    relayout();
  });
  let undoStack: InkOp[] = [];
  let redoStack: InkOp[] = [];
  let tool: Tool = 'pen';
  let hand = false;
  let color = palette()[0];
  // 開文件時殼層一定帶 ?mode=write：一開始就進手寫，不要先回報「編輯」再切回來。
  // 否則原生工具列會先畫編輯工具、再整排換回手寫工具，看起來就是開檔時閃一下。
  let writeMode = new URLSearchParams(location.search).get('mode') === 'write';
  document.body.dataset.mode = writeMode ? 'write' : 'edit';
  let active: InkStroke | null = null;
  let lastMoveAt = performance.now();
  let activeBox: BlockBox = emptyBox();
  let activePointerId: number | null = null;
  /**
   * 落筆的輸入裝置類型（pen / touch / mouse）。
   *
   * 只比 pointerId 不夠：Android 每個輸入裝置（筆、觸控板、手指）的 pointerId 都從 0 起算，
   * 寫字時手掌掃到鍵盤保護套的觸控板，就會用同一個 id 送來「滑鼠移動」——
   * 那一筆會被接到游標停留的位置（常見是右下角），看起來就是「只畫一個點卻多一條長線」。
   */
  let activePointerType: string | null = null;
  const arbiter = new PointerArbiter();
  /**
   * 自由輸入模式的兩指捲動。僅觸控筆模式不接管，保留瀏覽器原生 `pan-y`；
   * 兩者同時做會變成雙倍位移。
   */
  const pan = new TwoFingerPan();
  /**
   * 兩指捲動的慣性（動量）。手勢進行時用 flingVelocity 記「scrollTop 累計位移」，
   * 最後一根手指抬起時把當下速度交給 rAF 往前滑並遞減。任何新的觸控／換模式／換文件
   * 都會先 stopFling()，避免慣性和新輸入打架。
   */
  const flingVelocity = new FlingVelocity();
  let flingRaf = 0;
  let flingLast = 0;
  /** 本輪手勢累計的 scrollTop 位移（= -Σdy），餵給 flingVelocity 估速度。 */
  let panCumOffset = 0;
  /**
   * 拖曳中的捲動量先accumulate，一個 rAF 只寫一次 scrollTop。
   * pointermove 在高更新率螢幕上一幀可能來好幾個事件，逐個同步改 scrollTop 會
   * 在同一幀裡多次 layout／捲動，這是「比原生捲動卡」的主因之一；coalesce 到幀率就順。
   */
  let dragPendingDy = 0;
  let dragRaf = 0;

  function scheduleDragScroll(): void {
    if (dragRaf !== 0) return;
    dragRaf = requestAnimationFrame(() => {
      dragRaf = 0;
      if (dragPendingDy === 0) return;
      const dy = dragPendingDy;
      dragPendingDy = 0;
      host.scrollTop -= dy;
    });
  }

  /** 手勢結束時把拖曳最後未提交的一幀捲動量立刻落地，慣性才從正確位置接續。 */
  function flushDragScroll(): void {
    if (dragRaf !== 0) {
      cancelAnimationFrame(dragRaf);
      dragRaf = 0;
    }
    if (dragPendingDy !== 0) {
      host.scrollTop -= dragPendingDy;
      dragPendingDy = 0;
    }
  }

  function stopFling(): void {
    if (flingRaf !== 0) {
      cancelAnimationFrame(flingRaf);
      flingRaf = 0;
    }
    // 拖曳中若還有未提交的捲動量，一併清掉，別讓它在新手勢開始後才跳出來。
    if (dragRaf !== 0) {
      cancelAnimationFrame(dragRaf);
      dragRaf = 0;
    }
    dragPendingDy = 0;
  }

  function startFling(v: number): void {
    stopFling();
    const vy = clampFlingVelocity(v);
    if (vy === 0) return;
    let velocity = vy;
    flingLast = performance.now();
    const tick = (): void => {
      const now = performance.now();
      let dt = now - flingLast;
      flingLast = now;
      if (dt > 64) dt = 64; // 分頁切换／長時間卡顿後別一次跳一大段
      const maxScroll = host.scrollHeight - host.clientHeight;
      const step = flingStep(host.scrollTop, maxScroll, velocity, dt);
      host.scrollTop = step.scrollTop;
      velocity = step.velocity;
      if (step.done) {
        flingRaf = 0;
        return;
      }
      flingRaf = requestAnimationFrame(tick);
    };
    flingRaf = requestAnimationFrame(tick);
  }

  function mkButton(label: string, cls: string, onClick: () => void, title?: string): HTMLButtonElement {
    const b = document.createElement('button');
    b.type = 'button';
    b.className = `ink-btn ${cls}`;
    b.textContent = label;
    if (title) b.title = title;
    b.addEventListener('click', onClick);
    return b;
  }

  const editBtn = mkButton('編輯', 'ink-mode', () => setMode(false), '回源碼編輯');
  const writeBtn = mkButton('手寫', 'ink-mode', () => setMode(true), '在渲染結果上寫字');
  const penBtn = mkButton('筆', 'ink-tool-btn', () => setTool('pen'), '畫筆');
  const eraserBtn = mkButton('橡皮', 'ink-tool-btn', () => setTool('eraser'), '整筆擦除');
  const handBtn = mkButton('', 'ink-tool-btn', () => setHand(!hand), '手指捲動（不畫）');
  handBtn.innerHTML = icon('hand');
  const undoBtn = mkButton('復原', 'ink-tool-btn', () => undo(), 'Ctrl+Z');
  const redoBtn = mkButton('重做', 'ink-tool-btn', () => redo(), 'Ctrl+Y');
  const clearBtn = mkButton('清除', 'ink-tool-btn', () => clear(), '清掉本頁全部筆跡');
  const colors = palette();
  const colorBtns = colors.map((c) => {
    const b = mkButton('', 'ink-color', () => setColor(c), c);
    b.style.backgroundColor = c;
    return b;
  });

  toolbar.append(editBtn, writeBtn, penBtn, eraserBtn, handBtn, ...colorBtns, undoBtn, redoBtn, clearBtn);

  function notifyState(): void {
    if (!NATIVE_CHROME) return;
    notifyNative('inkState', [
      writeMode,
      tool,
      hand,
      color,
      undoStack.length > 0,
      redoStack.length > 0,
      penWidth,
    ]);
  }

  function refreshToolbar(): void {
    editBtn.classList.toggle('active', !writeMode);
    writeBtn.classList.toggle('active', writeMode);
    penBtn.classList.toggle('active', tool === 'pen');
    eraserBtn.classList.toggle('active', tool === 'eraser');
    handBtn.classList.toggle('active', hand);
    for (const b of colorBtns) b.classList.toggle('active', b.title === color);
    toolbar.classList.toggle('is-writing', writeMode);
    notifyState();
  }

  /**
   * 內容座標原點（viewport 座標減掉捲動量）。以 host 為準、不用 canvas rect：
   * canvas 現在只有一個視窗大並隨捲動平移，它的 rect 不再等於內容原點。
   */
  function originLeft(): number {
    return host.getBoundingClientRect().left - host.scrollLeft;
  }

  function originTop(): number {
    return host.getBoundingClientRect().top - host.scrollTop;
  }

  /**
   * blockBoxes 的快取。box 是「內容座標」（origin 已扣掉捲動），捲動不會改變它，
   * 只有 Markdown 重排（relayout）、canvas 換尺寸、換文件才會變。
   * 畫字的 hot path（每個 pointermove）以前每幀都 querySelectorAll＋逐節點
   * getBoundingClientRect——長文件幾百個 block，每幀幾百次 layout 查詢＝手寫變頓。
   */
  let blocksCache: BlockBox[] | null = null;
  function invalidateBlocks(): void {
    blocksCache = null;
  }
  // 圖片／字型非同步載入完會改變排版（relayout 不會被呼叫）：用 capture 的 load
  // 事件把快取作廢。capture 階段連不冒泡的資源事件也收得到。
  const invalidateOnLoad = (): void => invalidateBlocks();
  window.addEventListener('load', invalidateOnLoad, true);

  /** 把有 data-ink-anchor 的元素轉成內容座標的 box。 */
  function blockBoxes(): BlockBox[] {
    if (blocksCache) return blocksCache;
    const ol = originLeft();
    const ot = originTop();
    const nodes = Array.from(
      host.querySelectorAll<HTMLElement>('[data-ink-anchor], [data-source-line]')
    );
    blocksCache = nodes.map((n) => {
      const r = n.getBoundingClientRect();
      return {
        key: n.dataset.inkAnchor ?? '',
        hint: n.dataset.inkHint ?? '',
        left: r.left - ol,
        top: r.top - ot,
        right: r.right - ol,
        bottom: r.bottom - ot,
      };
    });
    return blocksCache;
  }

  // 落庫序列化：一次只寫一筆，同一份文件飛行中的舊快照被新快照取代（見 saveQueue.ts）。
  // 增量在 save 真正執行時才算：排隊合併後永遠拿最新快照 diff，不會漏掉中間的筆。
  const saveQueue = createSaveQueue(
    {
      save: async (docId, snapshot) => {
        if (!store.applyDelta) {
          await store.save(docId, snapshot);
          return;
        }
        let baseline = baselineByDoc.get(docId);
        if (!baseline) {
          baseline = new Map<string, string>();
          baselineByDoc.set(docId, baseline);
        }
        const delta = diffStrokes(baseline, snapshot);
        if (delta.upserts.length === 0 && delta.deletes.length === 0) return;
        await store.applyDelta(docId, delta.upserts, delta.deletes);
        applyDeltaToBaseline(baseline, delta);
      },
    },
    (err) => console.error('[ink] save failed', err)
  );

  function persist(): void {
    onDirty();
    saveQueue.schedule(currentDocId, strokes.slice());
  }

  function drawStroke(s: InkStroke, box: BlockBox | null): void {
    const pts = absolutePoints(s, box);
    if (pts.length === 0) return;
    ctx!.strokeStyle = s.color;
    ctx!.lineWidth = s.width;
    ctx!.lineCap = 'round';
    ctx!.lineJoin = 'round';
    ctx!.beginPath();
    ctx!.moveTo(pts[0].x, pts[0].y);
    if (pts.length === 1) {
      ctx!.lineTo(pts[0].x + 0.01, pts[0].y + 0.01);
    } else {
      for (let i = 1; i < pts.length; i++) ctx!.lineTo(pts[i].x, pts[i].y);
    }
    ctx!.stroke();
  }

  function redraw(): void {
    const scale = canvas.width / Math.max(canvas.clientWidth, 1);
    ctx!.setTransform(1, 0, 0, 1, 0, 0);
    ctx!.clearRect(0, 0, canvas.width, canvas.height);
    // canvas 只有一個視窗大：內容座標扣掉 scrollTop 畫進視窗。
    ctx!.setTransform(scale, 0, 0, scale, 0, -host.scrollTop * scale);
    const blocks = blockBoxes();
    // 只畫可視範圍附近（±400px 缓衝）：長文件幾千筆，整份重畫等於軟體光柵自殘。
    const viewTop = host.scrollTop - 400;
    const viewBottom = host.scrollTop + canvas.clientHeight + 400;
    for (const s of strokes) {
      const box = resolveBox(s, blocks);
      // box 為 null（所屬 block 被刪）照畫：fallback 位置仍要顯示。
      if (box && (box.bottom < viewTop || box.top > viewBottom)) continue;
      drawStroke(s, box);
    }
    if (active) drawStroke(active, activeBox);
    drawnPoints = active ? active.points.length : 0;
  }

  /** 捲動只重畫可視範圍（rAF 合併）；canvas 的 translateY 也在這裡跟著捲動走。 */
  let scrollRedrawQueued = false;
  const onHostScroll = (): void => {
    canvas.style.transform = `translateY(${host.scrollTop}px)`;
    if (scrollRedrawQueued) return;
    scrollRedrawQueued = true;
    window.requestAnimationFrame(() => {
      scrollRedrawQueued = false;
      if (!writeMode) return;
      redraw();
    });
  };
  host.addEventListener('scroll', onHostScroll, { passive: true });

  /**
   * 畫到目前為止，active 這一筆已經上 canvas 的點數（redraw 之後與實際畫面同步）。
   * 畫字的每個 pointermove 只「補畫新增的段」，不再整片 clear＋重畫全部筆跡——
   * 整片重畫的成本隨筆跡數線性成長，寫到後來一頁幾百筆時每幀都全畫＝越寫越頓。
   * 收筆（finishStroke）照舊整片重畫一次，把接縫與每點寬度整理乾淨。
   */
  let drawnPoints = 0;

  function drawActiveTail(): void {
    if (!active) return;
    const pts = active.points;
    if (pts.length <= drawnPoints) return;
    // 補畫段直接套用「視窗 canvas」的變換（內容座標扣 scrollTop）；畫字中途
    // scrollTop 不會變（畫字時不會同時捲動），重設只是自保。
    const scale = canvas.width / Math.max(canvas.clientWidth, 1);
    ctx!.setTransform(scale, 0, 0, scale, 0, -host.scrollTop * scale);
    const from = Math.max(0, drawnPoints - 1);
    ctx!.strokeStyle = active.color;
    ctx!.lineWidth = active.width;
    ctx!.lineCap = 'round';
    ctx!.lineJoin = 'round';
    ctx!.beginPath();
    ctx!.moveTo(activeBox.left + pts[from].dx, activeBox.top + pts[from].dy);
    for (let i = from + 1; i < pts.length; i++) {
      ctx!.lineTo(activeBox.left + pts[i].dx, activeBox.top + pts[i].dy);
    }
    ctx!.stroke();
    drawnPoints = pts.length;
  }

  function resize(): void {
    // 視窗／容器尺寸變了，文字排版可能跟著變：作廢 block 快取，redraw 時重算。
    invalidateBlocks();
    const cssW = Math.max(host.clientWidth, 1);
    // canvas 只做成「一個視窗大」：以前撐到整份文件的高度，長文件的 backing
    // bitmap 上萬 px 高（超過 GPU texture 上限 → 軟體光柵），畫一筆卡一秒、
    // 還把系統記憶體吃爆。捲動由 onHostScroll 平移＋重畫可視範圍。
    const cssH = Math.max(host.clientHeight, 1);
    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    canvas.style.width = `${cssW}px`;
    canvas.style.height = `${cssH}px`;
    const w = Math.round(cssW * dpr);
    const h = Math.round(cssH * dpr);
    if (canvas.width !== w || canvas.height !== h) {
      canvas.width = w;
      canvas.height = h;
    }
    canvas.style.transform = `translateY(${host.scrollTop}px)`;
    redraw();
  }

  function relayout(): void {
    // Markdown 重排後 block 位置全變：作廢快取再重算（畫字 hot path 靠這份快取）。
    invalidateBlocks();
    const blocks = blockBoxes();
    let changed = false;
    strokes = strokes.map((s) => {
      const match = resolveMatch(s, blocks);
      if (!match) return s; // 所屬 block 被刪：保留最後位置，不消掉使用者的筆
      // 只有 exact/hint 才算「找到同一個內容」，nearest 只是暫時借位置，不改 key。
      if (match.tier === 'nearest') return s;
      const rekeyed = match.box.key !== s.anchor.key || match.box.hint !== s.anchor.hint;
      if (rekeyed) changed = true;
      // 位置快照跟著 block 走：重複 block 的 tiebreak、block 被刪時的後備位置都靠它。
      // 只更新記憶體、不因此落庫；落庫仍只在 key/hint 真的變了時發生。
      if (!rekeyed && match.box.left === s.anchor.left && match.box.top === s.anchor.top) return s;
      return {
        ...s,
        anchor: {
          ...s.anchor,
          key: match.box.key,
          hint: match.box.hint,
          left: match.box.left,
          top: match.box.top,
        },
      };
    });
    if (changed) persist();
    resize();
  }

  /**
   * 指標 → 內容座標（與 blockBoxes／strokes 同一個座標系）。
   * canvas 只有一個視窗大且被 translateY 補償，rect 不隨捲動移動：
   * 必須自己加回 scrollLeft/scrollTop，否則捲動後落筆會選錯 block、橡皮也擦不到。
   * touch 套校正（raw + off，與原生 calPos 同一符號）。
   */
  function pointOf(e: PointerEvent): { x: number; y: number } {
    const rect = canvas.getBoundingClientRect();
    const touch = e.pointerType === 'touch';
    return {
      x: e.clientX - rect.left + host.scrollLeft + (touch ? FINGER_DX : 0),
      y: e.clientY - rect.top + host.scrollTop + (touch ? FINGER_DY : 0),
    };
  }

  /** 手掌判定：接觸面任一邊超過門檻（副廠筆尖與手指都遠小於此）。 */
  function isPalm(e: PointerEvent): boolean {
    return Math.max(e.width || 0, e.height || 0) >= PALM_MIN;
  }

  function pressureWeight(e: PointerEvent): number {
    if (PRESSURE_TAPER <= 0 || e.pointerType !== 'pen') return 1;
    const p = e.pressure > 0 ? Math.max(0.15, Math.min(1, e.pressure)) : 1;
    return 1 - PRESSURE_TAPER * (1 - p);
  }

  function eraseAt(x: number, y: number): void {
    const blocks = blockBoxes();
    for (let i = strokes.length - 1; i >= 0; i--) {
      const pts = absolutePoints(strokes[i], resolveBox(strokes[i], blocks));
      if (hitTestStroke(pts, x, y, ERASER_RADIUS)) {
        const [removed] = strokes.splice(i, 1);
        undoStack.push({ kind: 'remove', stroke: removed });
        redoStack = [];
        persist();
        redraw();
        return;
      }
    }
  }

  function finishStroke(): void {
    if (!active) return;
    if (active.points.length > 0) {
      strokes.push(active);
      undoStack.push({ kind: 'add', stroke: active });
      redoStack = [];
      persist();
    }
    active = null;
    activePointerId = null;
    activePointerType = null;
    redraw();
  }

  canvas.addEventListener('pointerdown', (e: PointerEvent) => {
    // 任何新的觸控都先中止上一輪的慣性捲動，避免慣性和新輸入疊加。
    stopFling();
    if (!writeMode || hand) return;
    // 落筆前把 block 快取作廢：排版可能在上次 relayout 後又變了（字型/圖片載入完），
    // 快取過期 = 起筆整筆錯位。每筆起點重查一次（一次 querySelectorAll），畫字途中仍吃快取。
    invalidateBlocks();
    // 筆落下時清掉任何殘留的手指追蹤，避免上一輪漏收 pointerup 的點在筆結束後突然 pan。
    if (e.pointerType === 'pen') pan.clear();
    // 自由輸入模式：第二指落下＝使用者想捲動，不落墨。
    // 僅觸控筆模式（STYLUS_ONLY）不接管，手指交給瀏覽器原生 pan-y。
    if (e.pointerType === 'touch' && !STYLUS_ONLY) {
      if (isPalm(e)) {
        // 手掌：不畫、不進捲動追蹤、不丟掉進行中的筆。
        // 副廠電容筆走 Touch 通道，跟手掌同為 touch——沒有這道閘，
        // 手掌一靠上就被當成第二指 → 觸發捲動 → 筆被丟掉＝「有時畫不出來」。
        e.preventDefault();
        return;
      }
      // 筆正在畫：手掌／手指一律不接，也不讓瀏覽器把畫面捲走。
      if (active !== null && activePointerType === 'pen') {
        e.preventDefault();
        return;
      }
      const wasPanning = pan.active;
      if (pan.down(e.pointerId, e.clientX, e.clientY)) {
        // 手勢剛開始（第二指落下）：重置慣性速度追蹤，別把上一輪的速度帶進來。
        if (!wasPanning) {
          flingVelocity.reset();
          panCumOffset = 0;
        }
        // 第一指可能已經畫了一小段；第二指代表手勢改變，未提交的筆直接丟掉
        // （不進 undo、不寫 DB），避免「想捲動卻留下半條線」。
        const drawingPointerId = activePointerId;
        // 只有真的有一筆在畫（且可能已被 pointermove 畫上.canvas）才需要重繪清掉它。
        // 多數「直接兩指捲動」的場景第一指根本沒落墨，跳過這步＝手勢啟動不卡。
        const hadActive = active !== null;
        active = null;
        activePointerId = null;
        activePointerType = null;
        if (drawingPointerId !== null) arbiter.release(drawingPointerId);
        if (hadActive) redraw();
        e.preventDefault();
        try {
          canvas.setPointerCapture(e.pointerId);
        } catch {
          // 合成事件／某些 WebView 不給 capture；不影響捲動。
        }
        return;
      }
    }
    if (STYLUS_ONLY && e.pointerType !== 'pen') return; // 手指只捲動，不落墨
    // 一筆還沒結束又來一個 down：
    //  - 同一個裝置（上一筆漏收 pointerup）→ 先把上一筆收尾，再開新的一筆；
    //  - 不同裝置（撞號）→ 直接忽略，否則 activeBox 會被換掉、筆跡跳到別的 block。
    if (active) {
      if (e.pointerId !== activePointerId || e.pointerType !== activePointerType) return;
      finishStroke();
    }
    if (!arbiter.tryAcquire(e.pointerId)) return; // 贏家全拿
    e.preventDefault();
    try {
      canvas.setPointerCapture(e.pointerId);
    } catch {
      // 合成事件／某些 WebView 不給 capture；不影響畫筆本身。
    }
    const p = pointOf(e);
    if (tool === 'eraser') {
      eraseAt(p.x, p.y);
      return;
    }
    activeBox = pickBlock(blockBoxes(), p.x, p.y) ?? emptyBox();
    const anchor: InkAnchor = {
      key: activeBox.key,
      hint: activeBox.hint,
      left: activeBox.left,
      top: activeBox.top,
    };
    active = {
      id: `${Date.now()}-${Math.random().toString(36).slice(2, 8)}`,
      anchor,
      color,
      width: penWidth,
      points: [{ dx: p.x - activeBox.left, dy: p.y - activeBox.top, w: pressureWeight(e) }],
    };
    activePointerId = e.pointerId;
    activePointerType = e.pointerType;
  });

  canvas.addEventListener('pointermove', (e: PointerEvent) => {
    if (!writeMode || hand) return;
    // 兩指捲動中：只更新捲動，不讓這一指被當成筆。
    if (e.pointerType === 'touch' && pan.active) {
      const dy = pan.move(e.pointerId, e.clientX, e.clientY);
      // 手指往下滑（dy > 0）＝內容跟著往下，scrollTop 變小。
      if (dy !== 0) {
        // 視覺捲動 coalesce 到下一幀一次寫入；速度追蹤仍逐事件累計，放手才抓得准。
        dragPendingDy += dy;
        panCumOffset -= dy;
        flingVelocity.push(performance.now(), panCumOffset);
        scheduleDragScroll();
      }
      e.preventDefault();
      return;
    }
    if (STYLUS_ONLY && e.pointerType !== 'pen') return;
    // 跨裝置撞號／滑鼠懸浮：不是正在畫的那支筆，一律不接。
    // 留一行 log 當證據（logcat 的 chromium CONSOLE），下次再遇到可以直接確認來源。
    if (isForeignPointerMove(e.pointerType, e.buttons, activePointerType)) {
      console.warn(
        `[ink] drop pointermove type=${e.pointerType}/${activePointerType} ` +
          `id=${e.pointerId}/${activePointerId} buttons=${e.buttons} ` +
          `at=${Math.round(e.clientX)},${Math.round(e.clientY)}`
      );
      return;
    }
    if (tool === 'eraser') {
      if (e.buttons === 0) return;
      e.preventDefault();
      const p = pointOf(e);
      eraseAt(p.x, p.y);
      return;
    }
    if (!active || e.pointerId !== activePointerId || !arbiter.isWinner(e.pointerId)) return;
    e.preventDefault();
    const coalesced = typeof e.getCoalescedEvents === 'function' ? e.getCoalescedEvents() : [];
    const events = coalesced.length > 0 ? coalesced : [e];
    const rect = canvas.getBoundingClientRect();
    // 校正 offset 與落筆（pointOf）同一套：只對 touch、raw + off（見檔頭規則）。
    const fdx = e.pointerType === 'touch' ? FINGER_DX : 0;
    const fdy = e.pointerType === 'touch' ? FINGER_DY : 0;
    for (const ev of events) {
      const last = active.points[active.points.length - 1];
      // rect 不隨捲動移動（canvas 被平移補償）：加回 scroll 才是內容座標，
      // 與 activeBox（內容座標）同一個座標系。
      const rawX = ev.clientX - rect.left + host.scrollLeft + fdx - activeBox.left;
      const rawY = ev.clientY - rect.top + host.scrollTop + fdy - activeBox.top;
      const capped = capFrameDelta(rawX - last.dx, rawY - last.dy);
      const now = performance.now();
      const dt = Math.max(1, now - lastMoveAt);
      lastMoveAt = now;
      // 與平板同一條寬度曲線（inkWidth.ts 鏡射 InkWidthModel）：
      // 上一個樣本的實際寬度做平滑，速度越快越細。
      const dist = Math.hypot(capped.dx, capped.dy);
      const w = widthFor(dist, dt, last.w, pressureWeight(e), false, WIDTH_SENSITIVITY);
      active.points.push({
        dx: last.dx + capped.dx, dy: last.dy + capped.dy,
        w,
      });
    }
    drawActiveTail();
  });

  canvas.addEventListener('pointerup', (e: PointerEvent) => {
    if (e.pointerType === 'touch') {
      const wasPanning = pan.active;
      pan.up(e.pointerId);
      if (wasPanning) {
        e.preventDefault();
        // 最後一根手指抬起（手勢結束）→ 用當下速度噴慣性；還有手指留在畫面上就不噴。
        if (!pan.active) {
          flushDragScroll();
          startFling(flingVelocity.velocity(performance.now()));
        }
        return;
      }
    }
    if (e.pointerId === activePointerId && e.pointerType === activePointerType) {
      arbiter.release(e.pointerId);
      finishStroke();
      if (tool === 'eraser' && AUTO_SWITCH_BACK) setTool('pen');
    }
  });
  canvas.addEventListener('pointercancel', (e: PointerEvent) => {
    if (e.pointerType === 'touch') {
      const wasPanning = pan.active;
      pan.up(e.pointerId);
      if (wasPanning) {
        // 手勢被系統中斷（通知列、手勢搶走）：直接停慣性，不讓它自己飛。
        stopFling();
        return;
      }
    }
    if (e.pointerId === activePointerId && e.pointerType === activePointerType) {
      arbiter.release(e.pointerId);
      finishStroke();
    }
  });

  function setMode(write: boolean): void {
    stopFling();
    writeMode = write;
    document.body.dataset.mode = write ? 'write' : 'edit';
    refreshToolbar();
    if (write) {
      // 切成全寬後 block 排版位置會變 → 重新解析錨點。
      // 順便回到頂端：WebView 會沿用 edit 模式的捲動位置，內容會被推出畫面外。
      host.scrollTop = 0;
      window.requestAnimationFrame(relayout);
    } else {
      active = null;
      activePointerId = null;
      activePointerType = null;
      pan.clear();
      relayout();
    }
  }

  function undo(): void {
    const op = undoStack.pop();
    if (!op) return;
    if (op.kind === 'add') strokes = strokes.filter((s) => s.id !== op.stroke.id);
    else strokes.push(op.stroke);
    redoStack.push(op);
    persist();
    redraw();
    notifyState();
  }

  function redo(): void {
    const op = redoStack.pop();
    if (!op) return;
    if (op.kind === 'add') strokes.push(op.stroke);
    else strokes = strokes.filter((s) => s.id !== op.stroke.id);
    undoStack.push(op);
    persist();
    redraw();
    notifyState();
  }

  function clear(): void {
    if (strokes.length === 0) return;
    const removed = strokes;
    strokes = [];
    for (const s of removed) undoStack.push({ kind: 'remove', stroke: s });
    redoStack = [];
    persist();
    redraw();
    notifyState();
  }

  function setTool(next: Tool): void {
    tool = next;
    // 按筆/橡皮就是「我要畫」，順手關掉手勢捲動。
    setHand(false);
    refreshToolbar();
  }

  function setHand(next: boolean): void {
    stopFling();
    hand = next;
    canvas.classList.toggle('ink-hand', next);
    if (next) {
      active = null;
      activePointerId = null;
      activePointerType = null;
      pan.clear();
    }
    refreshToolbar();
  }

  function setColor(next: string): void {
    color = next;
    refreshToolbar();
  }

  function setWidth(next: number): void {
    if (!Number.isFinite(next)) return;
    penWidth = Math.max(1, Math.min(8, next));
    refreshToolbar();
  }

  function setDocId(next: string): void {
    if (next === currentDocId) return;
    stopFling();
    invalidateBlocks();
    currentDocId = next;
    strokes = [];
    undoStack = [];
    redoStack = [];
    active = null;
    activePointerId = null;
    activePointerType = null;
    pan.clear();
    void store.load(next).then((loaded) => {
      strokes = loaded;
      baselineByDoc.set(next, snapshotStrokes(loaded));
      relayout();
    });
  }

  document.body.dataset.mode = writeMode ? 'write' : 'edit';
  refreshToolbar();
  window.requestAnimationFrame(resize);

  return {
    ready,
    setMode,
    isWriteMode: () => writeMode,
    setDocId,
    relayout,
    undo,
    redo,
    clear,
    setTool,
    setHand,
    isHand: () => hand,
    setColor,
    setWidth,
    getWidth: () => penWidth,
    destroy() {
      stopFling();
      host.removeEventListener('scroll', onHostScroll);
      window.removeEventListener('load', invalidateOnLoad, true);
      void saveQueue.dispose();
      canvas.remove();
      toolbar.remove();
    },
  };
}
