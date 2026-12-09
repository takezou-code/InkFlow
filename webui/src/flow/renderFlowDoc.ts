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

/** FNV-1a 的字串指紋：同一段內容永遠得到同一個 key，拿來當手寫錨點。 */
function fingerprint(s: string): string {
  const norm = s.replace(/\s+/g, ' ').trim();
  let h = 0x811c9dc5;
  for (let i = 0; i < norm.length; i++) {
    h ^= norm.charCodeAt(i);
    h = Math.imul(h, 0x01000193);
  }
  return (h >>> 0).toString(36);
}

function hintOf(s: string): string {
  return s.replace(/\s+/g, ' ').trim().slice(0, 24);
}

interface MathRender {
  placeholder: string;
  html: string;
  tex: string;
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

  // D10 留白：::blank(160) 單獨一行 → 一塊固定高度的空 div，可在上面寫手寫。
  // 與數學段用同一套佔位符技巧：先換成不帶換行的 token，行號才不會漂。
  const BLANK_RE = /^::blank\((\d+)(?:\s*,\s*([A-Za-z0-9_-]{1,16}))?\)\s*$/;
  interface BlankRender {
    placeholder: string;
    line: number;
    height: number;
    anchor: string;
  }
  const blankRenders: BlankRender[] = [];
  const extractBlanks = (text: string, startLine: number): string =>
    text
      .split('\n')
      .map((line, i) => {
        const m = BLANK_RE.exec(line.trim());
        if (!m) return line;
        const height = Math.max(40, Math.min(1200, Number(m[1])));
        // 有 explicit id 就用它；手打的用整行指紋 → 前面插入行也不會換 id。
        const anchor = `b${m[2] ?? fingerprint(line)}`;
        const placeholder = `@@INKBLANK${blankRenders.length}@@`;
        blankRenders.push({ placeholder, line: startLine + i, height, anchor });
        return placeholder;
      })
      .join('\n');

  // Pass 1：KaTeX 渲染數學段，組出帶佔位符的 markdown 文件
  const mathRenders: MathRender[] = [];
  const parts: string[] = [];
  let lineOffset = 0;

  for (const seg of segments) {
    const startLine = lineOffset;
    if (seg.kind === 'text') {
      parts.push(extractBlanks(seg.content, lineOffset));
    } else {
      const displayMode = seg.kind === 'math-block';
      const inner = renderTex(seg.content, displayMode);
      const placeholder = `@@INKMATH${mathRenders.length}@@`;
      mathRenders.push({ placeholder, html: inner, tex: seg.content, startLine, displayMode });
      // 佔位符補齊原數學段的換行數 → 後續 block 行號不漂移
      parts.push(placeholder + '\n'.repeat(countNewlines(seg.content)));
    }
    lineOffset += countNewlines(seg.content);
  }

  // Pass 2：markdown-it 渲染，注入 data-source-line ＋ 稳定的手寫錨點
  const mdSource = parts.join('');
  const srcLines = mdSource.split('\n');
  const tokens = md.parse(mdSource, {});
  for (const token of tokens) {
    if (token.level !== 0 || token.map == null) continue;
    const [start, end] = token.map;
    const raw = srcLines.slice(start, end).join('\n');
    const attrs = token.attrs ? [...token.attrs] : [];
    attrs.push(['data-source-line', String(start)]);
    // 佔位符段落不要加 key/hint：Pass 3/4 是全字串替換，會把 hint 裡的同名 token
    // 也換成 HTML，產生多餘的 <p>。數學／留白會在 Pass 3/4 自己帶上正式錨點。
    if (!raw.includes('@@INKBLANK') && !raw.includes('@@INKMATH')) {
      attrs.push(['data-ink-anchor', `t${fingerprint(raw)}`]);
      attrs.push(['data-ink-hint', escapeHtml(hintOf(raw))]);
    }
    token.attrs = attrs;
  }
  let html = md.renderer.render(tokens, md.options, {});

  // Pass 3：佔位符換回 KaTeX HTML（用 split/join 避免 replacement 字串特殊字元問題）
  for (const m of mathRenders) {
    const attrs = `data-source-line="${m.startLine}" data-ink-anchor="t${fingerprint(m.tex)}" data-ink-hint="${escapeHtml(hintOf(m.tex))}"`;
    const replacement = m.displayMode
      ? `<div class="katex-block" ${attrs}>${m.html}</div>`
      : `<span class="katex-inline" ${attrs}>${m.html}</span>`;
    html = html.split(m.placeholder).join(replacement);
  }

  // Pass 4：留白佔位符換回空 div（保留 data-source-line 讓手寫錨點抓得到）。
  for (const b of blankRenders) {
    const paragraph = `<p data-source-line="${b.line}">${b.placeholder}</p>`;
    const div = `<div class="ink-space" data-source-line="${b.line}" data-ink-anchor="${b.anchor}" data-ink-hint="::blank" style="height:${b.height}px" aria-label="手寫留白"></div>`;
    // 正常情況是獨立段落；若被 markdown 合進相鄰段落，退化成直接替換 token。
    html = html.includes(paragraph)
      ? html.split(paragraph).join(div)
      : html.split(b.placeholder).join(div);
  }

  return { html, mathWarnings };
}
