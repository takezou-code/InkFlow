import type { InkStroke } from './inkMath';

/**
 * 筆跡增量比對（純邏輯，無 DOM）。
 *
 * 為什麼要有它：整份文件每次抬筆都重寫，成本是 O(全部點數)，而且每次都在 Kotlin
 * 端把每個點重新打包成 BLOB。這裡只算出「真的變了的那幾筆」與「被刪掉的那幾筆」，
 * 殼端就能只更新這些列。
 *
 * 基準用 id → JSON 快照：InkStroke 在 relayout 時會換成新物件（anchor 自愈），
 * 參照比較抓不到，字串快照可以。
 */

export interface StrokeDelta {
  upserts: InkStroke[];
  deletes: string[];
}

export function snapshotStrokes(strokes: InkStroke[]): Map<string, string> {
  return new Map(strokes.map((s) => [s.id, JSON.stringify(s)]));
}

export function diffStrokes(baseline: Map<string, string>, strokes: InkStroke[]): StrokeDelta {
  const upserts: InkStroke[] = [];
  const deletes: string[] = [];
  const seen = new Set<string>();
  for (const s of strokes) {
    seen.add(s.id);
    if (baseline.get(s.id) !== JSON.stringify(s)) upserts.push(s);
  }
  for (const id of baseline.keys()) {
    if (!seen.has(id)) deletes.push(id);
  }
  return { upserts, deletes };
}

/** 成功落庫後才更新基準；失敗時保留舊基準，下一輪自然重送。 */
export function applyDeltaToBaseline(baseline: Map<string, string>, delta: StrokeDelta): void {
  for (const s of delta.upserts) baseline.set(s.id, JSON.stringify(s));
  for (const id of delta.deletes) baseline.delete(id);
}
