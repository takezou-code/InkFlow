import { describe, it, expect } from 'vitest';
import { splitMathSegments } from '../src/flow/splitMathSegments';

describe('splitMathSegments', () => {
  it('正規化 \\r\\n → \\n', () => {
    const segs = splitMathSegments('a\r\n$x$');
    expect(segs).toEqual([
      { kind: 'text', content: 'a\n' },
      { kind: 'math-inline', content: 'x' },
    ]);
  });

  it('錨點：$$\\n\\begin{cases}x=1\\\\\\n y=2\\end{cases}\\n$$ → 1 個 math-block、0 個其他數學段', () => {
    const src = '$$\n\\begin{cases}x=1\\\\\n y=2\\end{cases}\n$$';
    const segs = splitMathSegments(src);
    const blocks = segs.filter((s) => s.kind === 'math-block');
    expect(blocks).toHaveLength(1);
    expect(blocks[0].content).toContain('\\begin{cases}');
    expect(blocks[0].content).toContain('y=2');
    // 整段就是 $$...$$，除了一個 block 沒有其他數學段
    expect(segs.filter((s) => s.kind !== 'text')).toHaveLength(1);
  });

  it('行內 $x^2$ 與前後文字', () => {
    const segs = splitMathSegments('半徑 $x^2$ 已知');
    expect(segs).toEqual([
      { kind: 'text', content: '半徑 ' },
      { kind: 'math-inline', content: 'x^2' },
      { kind: 'text', content: ' 已知' },
    ]);
  });

  it('圍欄內 $x$ → 0 個數學段，全部 literal', () => {
    const segs = splitMathSegments('```\n$x$\n```');
    expect(segs.filter((s) => s.kind !== 'text')).toHaveLength(0);
    expect(segs).toEqual([{ kind: 'text', content: '```\n$x$\n```' }]);
  });

  it('圍欄內 $$...$$ → 0 個數學段', () => {
    const segs = splitMathSegments('```js\n$$\ny=1\n$$\n```');
    expect(segs.filter((s) => s.kind !== 'text')).toHaveLength(0);
  });

  it('未閉合 $ → 整段當 literal text', () => {
    const segs = splitMathSegments('abc $x+1');
    expect(segs).toEqual([{ kind: 'text', content: 'abc $x+1' }]);
  });

  it('$ 後緊跟空白 → literal', () => {
    const segs = splitMathSegments('價格 $ 5');
    expect(segs.filter((s) => s.kind !== 'text')).toHaveLength(0);
  });

  it('未閉合 $$ 到 EOF → 餘文當 literal text', () => {
    const segs = splitMathSegments('$$x=1\ny=2');
    expect(segs).toEqual([{ kind: 'text', content: '$$x=1\ny=2' }]);
  });

  it('$$...$$ 先配對，其次 $...$', () => {
    const segs = splitMathSegments('$$x$$ $y$');
    expect(segs).toEqual([
      { kind: 'math-block', content: 'x' },
      { kind: 'text', content: ' ' },
      { kind: 'math-inline', content: 'y' },
    ]);
  });

  it('行內數學不跨行', () => {
    const segs = splitMathSegments('$x\ny$');
    expect(segs.filter((s) => s.kind !== 'text')).toHaveLength(0);
  });

  it('$$ 區塊可跨行', () => {
    const segs = splitMathSegments('$$\nx+1\ny+2\n$$');
    const blocks = segs.filter((s) => s.kind === 'math-block');
    expect(blocks).toHaveLength(1);
    expect(blocks[0].content).toContain('y+2');
  });

  it('無數學的純文字 → 單一 text 段', () => {
    const segs = splitMathSegments('只有文字\n第二行');
    expect(segs).toEqual([{ kind: 'text', content: '只有文字\n第二行' }]);
  });
});
