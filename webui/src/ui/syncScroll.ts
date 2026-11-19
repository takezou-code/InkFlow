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
      // viewport.from 是文件位置；換算成 0-based 行號
      const pos = editorView.viewport.from;
      const line = editorView.state.doc.lineAt(pos).number - 1;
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
