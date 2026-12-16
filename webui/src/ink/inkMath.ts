/**
 * 手寫層的錨定純邏輯（無 DOM，vitest 直接覆蓋）。
 *
 * 核心規則：**筆錨在內容上，不錨在行號上。**
 * - renderFlowDoc 為每個 block 產生 data-ink-anchor（穩定 key）與 data-ink-hint（文字前綴）
 * - 一筆只存「相對於所屬 block 左上角的偏移 (dx, dy)」
 * - 重新渲染時用 key → hint → 垂直最近 三層找到同一個 block，再算回絕對座標
 * 所以插入行、改字、改寬度、切模式都不會讓筆跑掉。
 */

export interface InkOffset {
  /** 相對所屬 block 左緣的偏移（canvas 內容座標）。 */
  dx: number;
  /** 相對所屬 block 上緣的偏移（canvas 內容座標）。 */
  dy: number;
  w: number;
}

export interface InkPoint {
  x: number;
  y: number;
  w: number;
}

export interface InkAnchor {
  /** renderFlowDoc 的 data-ink-anchor；空白文件為 ''。 */
  key: string;
  /** 內容文字前綴，key 失效時模糊比對用。 */
  hint: string;
  /** 繪製當下 block 的左上角（只供最後後備用）。 */
  left: number;
  top: number;
}

export interface InkStroke {
  id: string;
  anchor: InkAnchor;
  color: string;
  width: number;
  points: InkOffset[];
}

export interface BlockBox {
  key: string;
  hint: string;
  left: number;
  top: number;
  right: number;
  bottom: number;
}

function distanceToSegment(px: number, py: number, x1: number, y1: number, x2: number, y2: number): number {
  const dx = x2 - x1;
  const dy = y2 - y1;
  const lenSq = dx * dx + dy * dy;
  if (lenSq === 0) return Math.hypot(px - x1, py - y1);
  let t = ((px - x1) * dx + (py - y1) * dy) / lenSq;
  t = Math.max(0, Math.min(1, t));
  return Math.hypot(px - (x1 + t * dx), py - (y1 + t * dy));
}

/** 橡皮 hit-test：任一線段落在半徑內就整筆命中。 */
export function hitTestStroke(points: InkPoint[], x: number, y: number, radius: number): boolean {
  if (points.length === 0) return false;
  if (points.length === 1) return Math.hypot(points[0].x - x, points[0].y - y) <= radius;
  for (let i = 0; i < points.length - 1; i++) {
    if (distanceToSegment(x, y, points[i].x, points[i].y, points[i + 1].x, points[i + 1].y) <= radius) {
      return true;
    }
  }
  return false;
}

/** 把儲存的偏移映射到目前 block 的位置 → 絕對座標點。 */
export function absolutePoints(stroke: InkStroke, box: BlockBox | null): InkPoint[] {
  const left = box?.left ?? 0;
  const top = box?.top ?? stroke.anchor.top;
  return stroke.points.map((p) => ({ x: left + p.dx, y: top + p.dy, w: p.w }));
}

function bigrams(s: string): Set<string> {
  const t = s.replace(/\s+/g, '').toLowerCase();
  const out = new Set<string>();
  if (t.length === 1) out.add(t);
  for (let i = 0; i < t.length - 1; i++) out.add(t.slice(i, i + 2));
  return out;
}

/** 文字相似度：bigram Jaccard。小幅改字（錯字、加字）仍認得出是同一段。 */
export function textSimilarity(a: string, b: string): number {
  const A = bigrams(a);
  const B = bigrams(b);
  if (A.size === 0 || B.size === 0) return 0;
  let intersection = 0;
  for (const x of A) if (B.has(x)) intersection++;
  return intersection / (A.size + B.size - intersection);
}

export interface AnchorMatch {
  box: BlockBox;
  tier: 'exact' | 'hint' | 'nearest';
}

/**
 * 三層解析：完全相同 key → 文字前綴模糊比對 → 垂直距離最近。
 * 找不到就回 null（呼叫端保留原座標，不消掉使用者的筆）。
 * 只有 exact/hint 才可以改寫錨點 key；nearest 只是暫時借用位置。
 */
export function resolveMatch(stroke: InkStroke, blocks: BlockBox[]): AnchorMatch | null {
  if (stroke.anchor.key) {
    // 同一個 key 可能對應多個內容完全相同的 block（重複段落、重複公式、沒 id 的重複留白）。
    // 指紋分不出它們，用落筆時的 top 挑最近的一個：上方插入內容時候選同步位移，
    // 相對距離不變，仍會挑到同一個。若在兩個重複 block 之間插入內容則可能挑錯（已知限制）。
    let exact: BlockBox | null = null;
    let exactDiff = Number.POSITIVE_INFINITY;
    for (const b of blocks) {
      if (b.key !== stroke.anchor.key) continue;
      const diff = Math.abs(b.top - stroke.anchor.top);
      if (diff < exactDiff) {
        exactDiff = diff;
        exact = b;
      }
    }
    if (exact) return { box: exact, tier: 'exact' };
  }
  const hint = stroke.anchor.hint.trim();
  if (hint) {
    let best: BlockBox | null = null;
    let bestScore = 0;
    let bestDiff = Number.POSITIVE_INFINITY;
    for (const b of blocks) {
      const h = b.hint.trim();
      if (!h) continue;
      const score =
        h.startsWith(hint) || hint.startsWith(h) ? 1 : textSimilarity(hint, h);
      const diff = Math.abs(b.top - stroke.anchor.top);
      // 同分時取 top 最近者：重複內容的 hint 也完全相同，否則永遠選第一個。
      if (score > bestScore || (score === bestScore && score > 0 && diff < bestDiff)) {
        bestScore = score;
        bestDiff = diff;
        best = b;
      }
    }
    if (best && bestScore >= 0.4) return { box: best, tier: 'hint' };
  }
  let best: BlockBox | null = null;
  let bestDiff = Number.POSITIVE_INFINITY;
  for (const b of blocks) {
    const diff = Math.abs(b.top - stroke.anchor.top);
    if (diff < bestDiff) {
      bestDiff = diff;
      best = b;
    }
  }
  return best ? { box: best, tier: 'nearest' } : null;
}

export function resolveBox(stroke: InkStroke, blocks: BlockBox[]): BlockBox | null {
  return resolveMatch(stroke, blocks)?.box ?? null;
}

/** 游標落在哪個 block：優先「包住游標的」，否則最後一個上緣在游標之上的。 */
export function pickBlock(boxes: BlockBox[], x: number, y: number): BlockBox | null {
  // 從後往前：巢狀結構（段落裡的行內公式）優先選最內層，手寫才會黏在公式上。
  for (let i = boxes.length - 1; i >= 0; i--) {
    const b = boxes[i];
    if (y >= b.top && y <= b.bottom && x >= b.left - 8 && x <= b.right + 8) return b;
  }
  let last: BlockBox | null = null;
  for (const b of boxes) {
    if (b.top <= y) last = b;
    else break;
  }
  return last;
}
