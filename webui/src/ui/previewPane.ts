import type { RenderResult } from '../flow/renderFlowDoc';

export interface PreviewPane {
  readonly el: HTMLElement;
  render(result: RenderResult): void;
  /** 找 ≥ line 的最近 [data-source-line] 元素，scrollIntoView({block:'nearest'}) */
  scrollToLine(line: number): void;
}

/**
 * 預覽區：渲染容器 + 依 data-source-line 捲動。
 */
export function createPreviewPane(parent: HTMLElement): PreviewPane {
  const el = document.createElement('div');
  el.className = 'preview-content';
  parent.appendChild(el);

  return {
    el,
    render(result: RenderResult) {
      el.innerHTML = result.html;
    },
    scrollToLine(line: number) {
      const nodes = el.querySelectorAll<HTMLElement>('[data-source-line]');
      let best: HTMLElement | null = null;
      let bestLine = Number.POSITIVE_INFINITY;
      for (const node of nodes) {
        const value = Number(node.dataset.sourceLine);
        if (Number.isNaN(value)) continue;
        if (value >= line && value < bestLine) {
          best = node;
          bestLine = value;
        }
      }
      if (best) {
        best.scrollIntoView({ block: 'nearest' });
      } else if (nodes.length > 0) {
        // 所有區塊都早於目標行 → 捲到最後一個
        nodes[nodes.length - 1].scrollIntoView({ block: 'nearest' });
      }
    },
  };
}
