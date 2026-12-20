/**
 * PDF 頁面網格（Android SidebarPageGrid 對等）：
 * 縮圖、多選、拖曳排序、只看書籤、刪除/匯出選取頁。
 */
import { cefCall } from './pdfRpc';
import { icon } from './ui/icons';

export function createPageGrid(docUri: string, inkToolbar: HTMLElement): void {
  const btn = document.createElement('button');
  btn.className = 'pdf-ann-btn';
  btn.textContent = '頁面網格';
  btn.title = '縮圖、多選、拖曳排序、書籤篩選';
  inkToolbar.appendChild(btn);

  const panel = document.createElement('div');
  panel.className = 'anno-panel pagegrid-panel';
  panel.style.display = 'none';
  panel.style.left = '20px';
  panel.style.right = '';
  panel.style.width = '760px';
  panel.style.maxHeight = '78vh';
  panel.style.overflowY = 'auto';
  document.body.appendChild(panel);

  const selected = new Set<number>();
  let bookmarksOnly = false;
  let bookmarked = new Set<number>();
  let total = 0;

  const reloadMeta = async () => {
    try {
      const r = await cefCall('pdfPageCount', [docUri]) as { count?: number };
      total = r?.count ?? 0;
      const anns = await cefCall('listPdfAnnotations', [docUri]) as Array<{ page: number; kind: string }>;
      bookmarked = new Set(Array.isArray(anns) ? anns.filter((a) => a.kind === 'bookmark').map((a) => a.page) : []);
    } catch { /* dev / 無橋時略過 */ }
  };

  const render = async () => {
    await reloadMeta();
    panel.innerHTML = '<div class="anno-panel-title">頁面網格</div>' +
      '<div class="pagegrid-actions">' +
      '<button data-act="all">全選</button><button data-act="none">取消全選</button>' +
      '<button data-act="bm">只看書籤</button><button data-act="del">刪除選取</button>' +
      '<button data-act="export">匯出選取</button></div><div class="pagegrid-list"></div>';
    const list = panel.querySelector('.pagegrid-list') as HTMLElement;
    const pages = Array.from({ length: total }, (_, i) => i + 1)
      .filter((p) => !bookmarksOnly || bookmarked.has(p));
    for (const page of pages) {
      const item = document.createElement('div');
      item.className = 'pagegrid-item' + (selected.has(page) ? ' selected' : '');
      item.draggable = true;
      item.dataset.page = String(page);
      const canvas = document.createElement('canvas');
      canvas.className = 'pagegrid-thumb';
      const label = document.createElement('div');
      label.className = 'pagegrid-label';
      label.innerHTML = `第 ${page} 頁${bookmarked.has(page) ? ' ' + icon('bookmark') : ''}`;
      const check = document.createElement('input');
      check.type = 'checkbox';
      check.checked = selected.has(page);
      check.onchange = () => {
        if (check.checked) selected.add(page); else selected.delete(page);
        item.classList.toggle('selected', check.checked);
      };
      item.append(check, canvas, label);
      // 拖曳排序（Android PageOps.movePage）。
      item.addEventListener('dragstart', (e) => {
        e.dataTransfer?.setData('text/plain', String(page));
      });
      item.addEventListener('dragover', (e) => e.preventDefault());
      item.addEventListener('drop', (e) => {
        e.preventDefault();
        const from = Number(e.dataTransfer?.getData('text/plain'));
        if (!Number.isFinite(from) || from === page) return;
        void cefCall('pdfMovePage', [docUri, from, page]).then(() => location.reload());
      });
      list.appendChild(item);
      void window.pdfRenderThumb?.(page, canvas);
    }
    panel.querySelectorAll<HTMLButtonElement>('button[data-act]').forEach((b) => {
      b.onclick = async () => {
        const act = b.dataset.act;
        if (act === 'all') { selected.clear(); for (let p = 1; p <= total; p++) if (!bookmarksOnly || bookmarked.has(p)) selected.add(p); render(); }
        if (act === 'none') { selected.clear(); render(); }
        if (act === 'bm') { bookmarksOnly = !bookmarksOnly; render(); }
        if (act === 'del' && selected.size) {
          await cefCall('pdfDeletePages', [docUri, Array.from(selected)]);
          location.reload();
        }
        if (act === 'export' && selected.size) {
          const r = await cefCall('pdfExportWithInk', [docUri, Array.from(selected), '選取頁面（含註解）.pdf']) as { uri?: string };
          console.log(`[pagegrid] exported ${r?.uri ?? ''}`);
        }
      };
    });
  };

  btn.onclick = () => {
    panel.style.display = panel.style.display === 'none' ? 'block' : 'none';
    if (panel.style.display === 'block') void render();
  };
}
