import type { InkStroke } from './inkMath';

/**
 * 筆跡儲存邊界。原型用 localStorage；正式版走 native bridge（Android / JCEF）。
 * 兩條通道共用同一份 InkStroke JSON，Kotlin 端轉成 flow_strokes 表的 BLOB。
 */
export interface StrokeStore {
  load(docId: string): Promise<InkStroke[]>;
  save(docId: string, strokes: InkStroke[]): Promise<void>;
  /** 增量落庫（可選）：不支援的實作（localStorage 原型）退回 save 全量。 */
  applyDelta?(docId: string, upserts: InkStroke[], deletes: string[]): Promise<void>;
}

/** 驗證原生橋回傳的資料，壞一筆不讓整份文件死掉。 */
export function isStroke(x: unknown): x is InkStroke {
  if (typeof x !== 'object' || x === null) return false;
  const s = x as Partial<InkStroke>;
  const a = s.anchor as { key?: unknown; hint?: unknown; left?: unknown; top?: unknown } | undefined;
  return (
    typeof s.id === 'string' &&
    !!a &&
    typeof a.key === 'string' &&
    typeof a.hint === 'string' &&
    typeof a.left === 'number' &&
    typeof a.top === 'number' &&
    typeof s.color === 'string' &&
    typeof s.width === 'number' &&
    Array.isArray(s.points) &&
    s.points.every(
      (p) =>
        typeof p === 'object' &&
        p !== null &&
        typeof (p as { dx?: unknown }).dx === 'number' &&
        typeof (p as { dy?: unknown }).dy === 'number' &&
        typeof (p as { w?: unknown }).w === 'number'
    )
  );
}

export class LocalStrokeStore implements StrokeStore {
  private key(docId: string): string {
    return `inkflow.flowink.${docId}`;
  }

  async load(docId: string): Promise<InkStroke[]> {
    try {
      const raw = localStorage.getItem(this.key(docId));
      if (!raw) return [];
      const parsed: unknown = JSON.parse(raw);
      return Array.isArray(parsed) ? parsed.filter(isStroke) : [];
    } catch {
      return [];
    }
  }

  async save(docId: string, strokes: InkStroke[]): Promise<void> {
    try {
      localStorage.setItem(this.key(docId), JSON.stringify(strokes));
    } catch {
      // quota 超標：原型靜默略過；正式版改走 native bridge 與 BLOB 表。
    }
  }
}
