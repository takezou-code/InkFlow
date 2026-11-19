import MarkdownIt from 'markdown-it';
import katex from 'katex';
import { splitMathSegments } from './splitMathSegments';

export interface RenderResult {
  html: string;
  mathWarnings: number;
}

const md = new MarkdownIt({
  html: false,
  breaks: false,
  linkify: true,
});

function escapeHtml(s: string): string {
  return s
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}

function countNewlines(s: string): number {
  let n = 0;
  for (let i = 0; i < s.length; i++) {
    if (s.charCodeAt(i) === 10) n++;
  }
  return n;
}

interface MathRender {
  placeholder: string;
  html: string;
  startLine: number;
  displayMode: boolean;
}

/**
 * 把 Flow Markdown 渲染成預覽 HTML。
 *
 * 流程：splitMathSegments → 數學段先以 KaTeX 渲染、換成佔位符 → markdown-it 渲染 →
 * 佔位符換回 KaTeX HTML（inline 留在段落內；block 換成 <div class="katex-block">）。
 * 佔位符補齊原數學段的換行數，保證所有 data-source-line 行號與原文一致。
 *
 * - 文字段：markdown-it（html:false、breaks:false、linkify:true、開啟 token.map）
 * - 數學段：直接 KaTeX 渲染（不經 markdown）
 * - 每個頂層 block 注入 data-source-line（行號 0-based）
 * - 渲染異常計數 mathWarnings：KaTeX strict（等同 'warn'，另做計數）＋ catch 兜底；
 *   throwOnError:false 時 KaTeX 不丟例外，解析錯誤會渲染為 .katex-error 紅字，一併計數。
 */
export function renderFlowDoc(src: string): RenderResult {
  const norm = src.replace(/\r\n/g, '\n');
  const segments = splitMathSegments(norm);
  let mathWarnings = 0;

  const renderTex = (tex: string, displayMode: boolean): string => {
    try {
      const html = katex.renderToString(tex, {
        displayMode,
        throwOnError: false,
        trust: false,
        // 'warn' 等價：console.warn ＋ 計數（StrictFunction 要求回傳層級）
        strict: (code: string, msg: string) => {
          mathWarnings++;
          console.warn(`[katex] ${code}: ${msg}`);
          return 'warn' as const;
        },
      });
      // throwOnError:false 時解析錯誤會被包進 .katex-error 紅字而不 throw → 計數
      if (html.includes('katex-error')) mathWarnings++;
      return html;
    } catch (err) {
      mathWarnings++;
      console.error('[katex] render failed:', err);
      return `<span class="katex-error">${escapeHtml(tex)}</span>`;
    }
  };

  // Pass 1：KaTeX 渲染數學段，組出帶佔位符的 markdown 文件
  const mathRenders: MathRender[] = [];
  const parts: string[] = [];
  let lineOffset = 0;

  for (const seg of segments) {
    const startLine = lineOffset;
    if (seg.kind === 'text') {
      parts.push(seg.content);
    } else {
      const displayMode = seg.kind === 'math-block';
      const inner = renderTex(seg.content, displayMode);
      const placeholder = `@@INKMATH${mathRenders.length}@@`;
      mathRenders.push({ placeholder, html: inner, startLine, displayMode });
      // 佔位符補齊原數學段的換行數 → 後續 block 行號不漂移
      parts.push(placeholder + '\n'.repeat(countNewlines(seg.content)));
    }
    lineOffset += countNewlines(seg.content);
  }

  // Pass 2：markdown-it 渲染，並為頂層 block token 注入 data-source-line
  const tokens = md.parse(parts.join(''), {});
  for (const token of tokens) {
    if (token.level !== 0 || token.map == null) continue;
    const attrs = token.attrs ? [...token.attrs] : [];
    attrs.push(['data-source-line', String(token.map[0])]);
    token.attrs = attrs;
  }
  let html = md.renderer.render(tokens, md.options, {});

  // Pass 3：佔位符換回 KaTeX HTML（用 split/join 避免 replacement 字串特殊字元問題）
  for (const m of mathRenders) {
    const replacement = m.displayMode
      ? `<div class="katex-block" data-source-line="${m.startLine}">${m.html}</div>`
      : `<span class="katex-inline" data-source-line="${m.startLine}">${m.html}</span>`;
    html = html.split(m.placeholder).join(replacement);
  }

  return { html, mathWarnings };
}
