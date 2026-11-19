export type MathSegment =
  | { kind: 'text'; content: string }
  | { kind: 'math-inline'; content: string } // $...$ 行內
  | { kind: 'math-block'; content: string }; // $$...$$ 區塊

/**
 * 把 Markdown 原文切成 text / math-inline / math-block 區段。
 *
 * 規則（plan.md §2.1）：
 * - `\r\n` → `\n` 正規化
 * - 跳過 ``` 圍欄內的一切（圍欄內 `$` 不當數學）；圍欄行本身也是 literal
 * - `$$...$$` 先配對，其次 `$...$`
 * - `$` 後緊跟空白、或找不到關閉 `$` → 該 `$` 當 literal text，不准無限掃描
 *   （行內數學不允許跨行；跨行請用 $$ 區塊）
 * - 未閉合 `$$` 到 EOF → 餘文當 literal text
 * - 不區分注釋
 */
export function splitMathSegments(src: string): MathSegment[] {
  const norm = src.replace(/\r\n/g, '\n');
  const segments: MathSegment[] = [];
  let textBuf = '';
  const flushText = () => {
    if (textBuf.length > 0) {
      segments.push({ kind: 'text', content: textBuf });
      textBuf = '';
    }
  };

  // 判斷 index 所在行是否為圍欄行（行首可有至多 3 個空格的 ```）
  const isFenceLineAt = (idx: number): boolean => {
    let j = idx;
    let spaces = 0;
    while (j < norm.length && norm[j] === ' ' && spaces < 3) {
      j++;
      spaces++;
    }
    return norm.startsWith('```', j);
  };

  const endOfLine = (idx: number): number => {
    const nl = norm.indexOf('\n', idx);
    return nl === -1 ? norm.length : nl + 1; // 包含換行符
  };

  let i = 0;
  let inFence = false;
  let atLineStart = true;

  while (i < norm.length) {
    // 圍欄行 → 整行 literal，並切換 inFence
    if (atLineStart && isFenceLineAt(i)) {
      const eol = endOfLine(i);
      textBuf += norm.slice(i, eol);
      i = eol;
      inFence = !inFence;
      atLineStart = true;
      continue;
    }

    const ch = norm.charAt(i);
    const prevIsNewline = i > 0 && norm.charAt(i - 1) === '\n';
    atLineStart = i === 0 || prevIsNewline;

    // 圍欄內一切當 literal
    if (inFence) {
      textBuf += ch;
      i++;
      continue;
    }

    // $$...$$ 先配對
    if (norm.startsWith('$$', i)) {
      const close = norm.indexOf('$$', i + 2);
      if (close === -1) {
        // 未閉合到 EOF → 餘文當 literal
        textBuf += norm.slice(i);
        i = norm.length;
        break;
      }
      flushText();
      segments.push({ kind: 'math-block', content: norm.slice(i + 2, close) });
      i = close + 2;
      continue;
    }

    // $...$ 行內（不跨行）
    if (ch === '$') {
      const next = i + 1 < norm.length ? norm.charAt(i + 1) : '';
      if (next === '' || /\s/.test(next)) {
        // $ 後緊跟空白或 EOF → literal
        textBuf += '$';
        i++;
        continue;
      }
      // 在同一行內找關閉 $（indexOf 無法設定上限，故掃描 [i+1, searchEnd)）
      const lineEnd = norm.indexOf('\n', i + 1);
      const searchEnd = lineEnd === -1 ? norm.length : lineEnd;
      let close = -1;
      for (let j = i + 1; j < searchEnd; j++) {
        if (norm.charAt(j) === '$') {
          close = j;
          break;
        }
      }
      if (close === -1) {
        // 找不到關閉 $ → 這個 $ 當 literal，繼續掃描（不回頭、不無限）
        textBuf += '$';
        i++;
        continue;
      }
      flushText();
      segments.push({ kind: 'math-inline', content: norm.slice(i + 1, close) });
      i = close + 1;
      continue;
    }

    textBuf += ch;
    i++;
  }

  flushText();
  return segments;
}
