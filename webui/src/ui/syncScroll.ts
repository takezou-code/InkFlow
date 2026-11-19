import type { EditorView } from '@codemirror/view';
import type { PreviewPane } from './previewPane';

/**
 * 編輯區 → 預覽區捲動同步（editor→preview 單向，rAF 節流）。
 * 取可見首行（0-based）→ preview.scrollToLine。
 *
 * preview → editor 方向（二分找 data-source-line 範圍、editor selectionSet 高亮對應行）
 * 為雙向同步，依 D6 紅線視實測再加，M1 先不做。
 *
 * @returns 解除監聽的清理函式
 */
export function setupSyncScroll(
  editorView: EditorView,
  preview: PreviewPane,
): () => void {
  let rafId = 0;
  let disposed = false;

  const onScroll = () => {
    if (rafId !== 0 || disposed) return;
    rafId = requestAnimationFrame(() => {
      rafId = 0;
      if (disposed) return;
      // 用 scrollTop 直接換算可見首行（0-based）；不依賴 CM6 的 viewport，
      // 否則 rAF 可能與 CM6 自己的捲動量測搶順序，讀到舊的 viewport.from。
      const sc = editorView.scrollDOM;
      const block = editorView.lineBlockAtHeight(sc.scrollTop);
      const line = block ? editorView.state.doc.lineAt(block.from).number - 1 : 0;
      preview.scrollToLine(line);
    });
  };

  editorView.scrollDOM.addEventListener('scroll', onScroll, { passive: true });

  return () => {
    disposed = true;
    if (rafId !== 0) cancelAnimationFrame(rafId);
    editorView.scrollDOM.removeEventListener('scroll', onScroll);
  };
}
