import { describe, expect, it } from 'vitest';
import { lineSpans } from '../src/ai/inlineDiff';

/** 模擬 CodeMirror 文件的行結尾查詢：lines[i] 是每一行文字（不含換行）。 */
function makeLineEndOf(lines: string[]): (pos: number) => number {
  // 行內容 + 換行字元串接；lineEndOf(pos) = 該行結尾（不含換行）。
  const ends: number[] = [];
  let acc = 0;
  for (const line of lines) {
    acc += line.length;
    ends.push(acc);
    acc += 1; // 換行字元
  }
  return (pos: number) => {
    for (const end of ends) if (pos <= end) return end;
    return acc;
  };
}

describe('lineSpans（mark decoration 不得跨行）', () => {
  it('單行區間原樣切出', () => {
    const lineEndOf = makeLineEndOf(['hello world']);
    expect(lineSpans(0, 5, lineEndOf)).toEqual([[0, 5]]);
  });

  it('跨行區間切成逐段，換行字元不上色', () => {
    const lineEndOf = makeLineEndOf(['abc', 'def', 'ghi']);
    // 0..11 覆蓋三行（3+1+3+1+3 = 11）
    expect(lineSpans(0, 11, lineEndOf)).toEqual([
      [0, 3],
      [4, 7],
      [8, 11],
    ]);
  });

  it('中間含空白行不產生區間，也不會卡死', () => {
    const lineEndOf = makeLineEndOf(['ab', '', 'cd']);
    // "ab\n\ncd"：'ab'(0-2) + '\n' + ''(3) + '\n' + 'cd'(4-6)
    expect(lineSpans(0, 6, lineEndOf)).toEqual([
      [0, 2],
      [4, 6],
    ]);
  });

  it('區間結尾落在行中間會被切齊', () => {
    const lineEndOf = makeLineEndOf(['abcdef', 'xyz']);
    expect(lineSpans(2, 8, lineEndOf)).toEqual([
      [2, 6],
      [7, 8],
    ]);
  });

  it('空區間回空陣列', () => {
    const lineEndOf = makeLineEndOf(['abc']);
    expect(lineSpans(2, 2, lineEndOf)).toEqual([]);
  });
});
