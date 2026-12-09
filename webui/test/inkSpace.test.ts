import { describe, it, expect } from 'vitest';
import { renderFlowDoc } from '../src/flow/renderFlowDoc';

describe('::blank(N) 手寫留白', () => {
  it('渲染成有高度的空 div，並帶 data-source-line', () => {
    const src = '# 標題\n\n::blank(160)\n\n後面的字';
    const { html, mathWarnings } = renderFlowDoc(src);
    expect(html).toContain('class="ink-space"');
    expect(html).toContain('style="height:160px"');
    expect(html).toMatch(/class="ink-space" data-source-line="2"/);
    expect(html).toContain('後面的字');
    expect(mathWarnings).toBe(0);
  });

  it('行號不因佔位符而漂移', () => {
    const src = '# 標題\n\n::blank(80)\n\n一段文字';
    const { html } = renderFlowDoc(src);
    expect(html).toMatch(/<h1[^>]*data-source-line="0"/);
    expect(html).toMatch(/class="ink-space" data-source-line="2"/);
    expect(html).toMatch(/<p[^>]*data-source-line="4"[^>]*>/);
  });

  it('高度夾在 40–1200px', () => {
    expect(renderFlowDoc('::blank(1)').html).toContain('height:40px');
    expect(renderFlowDoc('::blank(99999)').html).toContain('height:1200px');
  });

  it('格式不對就當普通文字，不產生留白', () => {
    const { html } = renderFlowDoc('::blank(abc)');
    expect(html).not.toContain('ink-space');
    expect(html).toContain('::blank(abc)');
  });

  it('有 explicit id 時當穩定錨點；前面插入行也不會換 id', () => {
    const a = renderFlowDoc('::blank(160, ab12)').html;
    const b = renderFlowDoc('# 新標題\n\n::blank(160, ab12)').html;
    expect(a).toContain('data-ink-anchor="bab12"');
    expect(b).toContain('data-ink-anchor="bab12"');
  });

  it('手打沒 id 也有內容指紋當錨點', () => {
    const html = renderFlowDoc('::blank(90)').html;
    expect(html).toMatch(/class="ink-space"[^>]*data-ink-anchor="b[a-z0-9]+"/);
  });

  it('不會殘留包住 div 的多餘 <p>（佔位符不能進 data-ink-hint）', () => {
    const html = renderFlowDoc('# 標題\n\n::blank(160, ab12)\n').html;
    expect(html).not.toMatch(/<p[^>]*data-ink-hint="[^"]*&lt;div/);
    expect(html.match(/<div class="ink-space"/g)?.length).toBe(1);
  });
});
