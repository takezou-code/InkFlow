import { describe, expect, it } from 'vitest';
import {
  absolutePoints,
  hitTestStroke,
  pickBlock,
  resolveMatch,
  type BlockBox,
  type InkStroke,
} from '../src/ink/inkMath';

function box(key: string, hint: string, top: number, left = 0, height = 40): BlockBox {
  return { key, hint, left, top, right: left + 200, bottom: top + height };
}

function stroke(overrides: Partial<InkStroke> = {}): InkStroke {
  return {
    id: 's1',
    anchor: { key: 'tA', hint: '牛頓法的迭代式', left: 10, top: 100 },
    color: '#000',
    width: 2.5,
    points: [
      { dx: 5, dy: 8, w: 1 },
      { dx: 20, dy: 18, w: 1 },
    ],
    ...overrides,
  };
}

describe('hitTestStroke', () => {
  it('單點：半徑內命中、外不命中', () => {
    const pts = [{ x: 10, y: 10, w: 1 }];
    expect(hitTestStroke(pts, 12, 12, 5)).toBe(true);
    expect(hitTestStroke(pts, 30, 30, 5)).toBe(false);
  });

  it('線段：靠近中段命中，遠離不命中', () => {
    const pts = [
      { x: 0, y: 0, w: 1 },
      { x: 100, y: 0, w: 1 },
    ];
    expect(hitTestStroke(pts, 50, 6, 10)).toBe(true);
    expect(hitTestStroke(pts, 50, 40, 10)).toBe(false);
  });

  it('端點外的延伸不算命中', () => {
    const pts = [
      { x: 0, y: 0, w: 1 },
      { x: 10, y: 0, w: 1 },
    ];
    expect(hitTestStroke(pts, -8, 0, 5)).toBe(false);
    expect(hitTestStroke(pts, 18, 0, 5)).toBe(false);
  });
});

describe('absolutePoints（內容偏移 → 絕對座標）', () => {
  it('用目前 block 的左上角還原，而非舊的絕對座標', () => {
    const s = stroke();
    // block 从 top=100 移到 top=250（例如前面插入了两行）
    const pts = absolutePoints(s, box('tA', '牛頓法的迭代式', 250, 10));
    expect(pts.map((p) => [p.x, p.y])).toEqual([
      [15, 258],
      [30, 268],
    ]);
  });

  it('block 不見時退回原本記錄的位置，不留孤兒', () => {
    const pts = absolutePoints(stroke(), null);
    expect(pts.map((p) => [p.x, p.y])).toEqual([
      [5, 108],
      [20, 118],
    ]);
  });
});

describe('resolveMatch（三層錨定）', () => {
  it('key 完全相同 → exact', () => {
    const blocks = [box('tX', '別的段落', 0), box('tA', '牛頓法的迭代式', 200)];
    const m = resolveMatch(stroke(), blocks);
    expect(m?.tier).toBe('exact');
    expect(m?.box.top).toBe(200);
  });

  it('key 被改（內容微調）但文字前綴還在 → hint', () => {
    // 同一段被改了字 → fingerprint 變了，但前 20 字有一樣的前綴
    const blocks = [box('tB', '牛頓法的迭代式現在改成這樣', 300)];
    const m = resolveMatch(stroke(), blocks);
    expect(m?.tier).toBe('hint');
    expect(m?.box.top).toBe(300);
  });

  it('改字把前綴 breaking 了，但內容仍高度相似 → hint', () => {
    const s = stroke({ anchor: { key: 'tOLD', hint: '這是一段要寫字的地方。', left: 10, top: 100 } });
    const blocks = [box('tNEW', '這是一段要寫字的地方啊，改了幾個字。', 300)];
    const m = resolveMatch(s, blocks);
    expect(m?.tier).toBe('hint');
    expect(m?.box.key).toBe('tNEW');
  });

  it('key 和前綴都不見 → nearest（只借位置，不改 key）', () => {
    const blocks = [box('tZ', '完全不相關', 90), box('tY', '其他', 400)];
    const m = resolveMatch(stroke(), blocks);
    expect(m?.tier).toBe('nearest');
    expect(m?.box.top).toBe(90);
  });
});

describe('resolveMatch 重複指紋（同 key／同 hint 多段）', () => {
  it('同 key 兩段 → 取 top 最近的那一段，不是永遠第一個', () => {
    const blocks = [box('tDup', '重複段落', 100), box('tDup', '重複段落', 400)];
    const s = stroke({ anchor: { key: 'tDup', hint: '重複段落', left: 0, top: 380 } });
    const m = resolveMatch(s, blocks);
    expect(m?.tier).toBe('exact');
    expect(m?.box.top).toBe(400);
  });

  it('同 key 三段 → 仍取最近', () => {
    const blocks = [
      box('tDup', '重複段落', 100),
      box('tDup', '重複段落', 400),
      box('tDup', '重複段落', 800),
    ];
    const s = stroke({ anchor: { key: 'tDup', hint: '重複段落', left: 0, top: 430 } });
    expect(resolveMatch(s, blocks)?.box.top).toBe(400);
  });

  it('hint 同分 → 取 top 最近', () => {
    const blocks = [box('t1', '牛頓法的迭代式', 100), box('t2', '牛頓法的迭代式', 500)];
    const s = stroke({ anchor: { key: 'tGone', hint: '牛頓法的迭代式', left: 0, top: 520 } });
    const m = resolveMatch(s, blocks);
    expect(m?.tier).toBe('hint');
    expect(m?.box.top).toBe(500);
  });
});

describe('pickBlock', () => {
  const blocks = [box('a', '', 0, 0, 30), box('b', '', 40, 0, 100), box('c', '', 160, 0, 30)];

  it('游標在 block 內 → 選它', () => {
    expect(pickBlock(blocks, 50, 60)?.key).toBe('b');
  });

  it('游標在留白下方但還沒到下個 block → 選最後一個上緣在上的', () => {
    expect(pickBlock(blocks, 50, 150)?.key).toBe('b');
  });

  it('巢狀：後面的內層 block 優先', () => {
    const nested = [box('p', '', 0, 0, 100), box('inline', '', 10, 20, 20)];
    expect(pickBlock(nested, 30, 15)?.key).toBe('inline');
  });
});
