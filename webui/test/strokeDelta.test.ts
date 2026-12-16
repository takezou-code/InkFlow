import { describe, expect, it } from 'vitest';
import { applyDeltaToBaseline, diffStrokes, snapshotStrokes } from '../src/ink/strokeDelta';
import type { InkStroke } from '../src/ink/inkMath';

function stroke(id: string, dy = 0): InkStroke {
  return {
    id,
    anchor: { key: 'tA', hint: '段落', left: 0, top: 0 },
    color: '#000',
    width: 2.5,
    points: [{ dx: 0, dy, w: 1 }],
  };
}

describe('strokeDelta', () => {
  it('沒有變化 → 空增量（不落庫）', () => {
    const strokes = [stroke('a'), stroke('b')];
    const delta = diffStrokes(snapshotStrokes(strokes), strokes);
    expect(delta).toEqual({ upserts: [], deletes: [] });
  });

  it('新增筆 → upsert', () => {
    const baseline = snapshotStrokes([stroke('a')]);
    const delta = diffStrokes(baseline, [stroke('a'), stroke('b')]);
    expect(delta.upserts.map((s) => s.id)).toEqual(['b']);
    expect(delta.deletes).toEqual([]);
  });

  it('同一 id 內容改變（anchor 自愈／點位變）→ upsert', () => {
    const baseline = snapshotStrokes([stroke('a', 0)]);
    const delta = diffStrokes(baseline, [stroke('a', 9)]);
    expect(delta.upserts.map((s) => s.id)).toEqual(['a']);
  });

  it('筆被刪 → delete', () => {
    const baseline = snapshotStrokes([stroke('a'), stroke('b')]);
    const delta = diffStrokes(baseline, [stroke('a')]);
    expect(delta.upserts).toEqual([]);
    expect(delta.deletes).toEqual(['b']);
  });

  it('undo 還原成完全相同的內容 → 空增量（DB 本來就有）', () => {
    const original = [stroke('a'), stroke('b')];
    const baseline = snapshotStrokes(original);
    const delta = diffStrokes(baseline, original);
    expect(delta).toEqual({ upserts: [], deletes: [] });
  });

  it('applyDeltaToBaseline：成功後基準才前進，失敗路徑不會呼叫', () => {
    const baseline = snapshotStrokes([stroke('a')]);
    const next = [stroke('a', 5), stroke('b')];
    const delta = diffStrokes(baseline, next);
    applyDeltaToBaseline(baseline, delta);
    expect(diffStrokes(baseline, next)).toEqual({ upserts: [], deletes: [] });
  });
});
