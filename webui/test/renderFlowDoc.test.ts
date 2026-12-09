import { describe, it, expect } from 'vitest';
import { renderFlowDoc } from '../src/flow/renderFlowDoc';

describe('renderFlowDoc', () => {
  it('# 標題照常渲染，注入 data-source-line', () => {
    const { html, mathWarnings } = renderFlowDoc('# 微積分筆記');
    expect(html).toContain('<h1');
    expect(html).toContain('data-source-line="0"');
    expect(html).toContain('微積分筆記');
    expect(mathWarnings).toBe(0);
  });

  it('**粗體**／清單／引用照常渲染', () => {
    const { html } = renderFlowDoc('**粗體**\n\n- 項目一\n- 項目二\n\n> 引用');
    expect(html).toContain('<strong>粗體</strong>');
    expect(html).toContain('<li>項目一</li>');
    expect(html).toContain('<blockquote');
  });

  it('行內數學渲染為 KaTeX', () => {
    const { html, mathWarnings } = renderFlowDoc('半徑 $x^2$ 已知');
    expect(html).toContain('katex');
    expect(html).toContain('data-source-line="0"');
    expect(mathWarnings).toBe(0);
  });

  it('錨點：cases 區塊 → katex-display、0 警告', () => {
    const src = '$$\n\\begin{cases}x=1\\\\\n y=2\\end{cases}\n$$';
    const { html, mathWarnings } = renderFlowDoc(src);
    expect(html).toContain('katex-display');
    expect(mathWarnings).toBe(0);
  });

  it('壞公式（x^）→ .katex-error，mathWarnings ≥ 1', () => {
    const { html, mathWarnings } = renderFlowDoc('$x^$');
    expect(html).toContain('katex-error');
    expect(mathWarnings).toBeGreaterThanOrEqual(1);
  });

  it('data-source-line 行號跟原文一致（0-based）', () => {
    // 第 0 行 # 標題、第 1 行空、第 2 行段落、第 3 行 $$ 區塊
    const src = '# 標題\n\n一段文字\n$$\nx=1\n$$';
    const { html } = renderFlowDoc(src);
    expect(html).toMatch(/<h1[^>]*data-source-line="0"/);
    expect(html).toMatch(/<p[^>]*data-source-line="2"[^>]*>/);
    expect(html).toMatch(/class="katex-block" data-source-line="3"/);
  });

  it('& < > 被 markdown escape（html:false）', () => {
    const { html } = renderFlowDoc('a < b & c > d');
    expect(html).not.toContain('a < b');
    expect(html).toContain('&lt;');
  });

  it('圍欄內 $x$ 不當數學', () => {
    const { html, mathWarnings } = renderFlowDoc('```\n$x$\n```');
    expect(html).toContain('<code');
    expect(mathWarnings).toBe(0);
  });

  it('每個 block 都有穩定手寫錨點 key 與文字前綴', () => {
    const src = '# 標題\n\n牛頓法的迭代式\n\n$$\nx=1\n$$';
    const a = renderFlowDoc(src).html;
    const b = renderFlowDoc(`# 插入的新行\n\n${src}`).html;
    // 同一段的 key 不因前面插入行而改變
    const keyOf = (html: string, text: string) => {
      const m = html.match(new RegExp(`data-ink-anchor="([^"]+)"[^>]*>${text}`));
      return m?.[1];
    };
    expect(keyOf(a, '牛頓法的迭代式')).toBeTruthy();
    expect(keyOf(a, '牛頓法的迭代式')).toBe(keyOf(b, '牛頓法的迭代式'));
    expect(a).toMatch(/data-ink-anchor="t[a-z0-9]+"/);
    expect(a).toContain('data-ink-hint=');
  });
});
