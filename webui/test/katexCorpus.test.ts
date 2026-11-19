import { describe, it, expect } from 'vitest';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { resolve, dirname } from 'node:path';
import katex from 'katex';
import { splitMathSegments } from '../src/flow/splitMathSegments';
import { renderFlowDoc } from '../src/flow/renderFlowDoc';

const corpusPath = resolve(
  dirname(fileURLToPath(import.meta.url)),
  '../../app/src/test/resources/ai-math/gemini_calculus_80.txt',
);
const src = readFileSync(corpusPath, 'utf8');

describe('gemini_calculus_80 語料', () => {
  it('有數學段可找', () => {
    const segments = splitMathSegments(src);
    const mathSegments = segments.filter((s) => s.kind !== 'text');
    expect(mathSegments.length).toBeGreaterThan(0);
  });

  it('splitMathSegments → katex.renderToString 全數不 throw（throwOnError:false 保證）', () => {
    const segments = splitMathSegments(src);
    for (const seg of segments) {
      if (seg.kind === 'text') continue;
      expect(() =>
        katex.renderToString(seg.content, {
          displayMode: seg.kind === 'math-block',
          throwOnError: false,
          trust: false,
          strict: 'warn',
        }),
      ).not.toThrow();
    }
  });

  it('renderFlowDoc 整份語料 mathWarnings 不超過上限（實測 2，收緊為 10）', () => {
    const { html, mathWarnings } = renderFlowDoc(src);
    // 實測（2026-11-19）：2 條 unicodeTextInMathMode（語料中兩個中文字落進數學模式）。
    // 上限 10：抓退化（例如整份語料渲染崩壞會遠超此值），允許少量語料噪訊。
    expect(mathWarnings).toBeLessThanOrEqual(10);
    expect(html.length).toBeGreaterThan(0);
  });
});
