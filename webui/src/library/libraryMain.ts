import './libraryStyles.css';
import { hydrateIcons, icon, setIcon } from '../ui/icons';
import {
  NativeLibraryApi,
  type Folder,
  type LibraryApi,
  type LibraryDoc,
  type LibraryState,
  type SortKey,
} from './libraryApi';

/**
 * 殼層主題：`?theme=dark|light` 與 `?tokens=--x=#rrggbb;…`。
 *
 * 刻意不 import `ui/themeOverride`：多個 HTML entry 共用模組會被 Rollup 抽成
 * 獨立 chunk，vite-plugin-singlefile 不會 inline 它（見 ai/themeOverrideAi.ts 的說明），
 * 所以每個入口各留一份最小實作。
 */
function applyShellTheme(search: string = location.search): void {
  const params = new URLSearchParams(search);
  const theme = params.get('theme');
  if (theme === 'dark' || theme === 'light') document.documentElement.dataset.theme = theme;
  const raw = params.get('tokens');
  if (!raw) return;
  const root = document.documentElement;
  for (const pair of raw.split(';')) {
    const eq = pair.indexOf('=');
    if (eq <= 0) continue;
    const name = pair.slice(0, eq).trim();
    const value = pair.slice(eq + 1).trim();
    if (name.startsWith('--') && value) root.style.setProperty(name, value);
  }
}
applyShellTheme();

// dev（無 cefQuery）用 localStorage mock，才能在瀏覽器先看到完整主畫面。
class DemoLibraryApi implements LibraryApi {
  private key = 'inkflow.demo.library';
  private load(): LibraryState {
    try {
      const raw = localStorage.getItem(this.key);
      if (raw) return JSON.parse(raw) as LibraryState;
    } catch { /* ignore */ }
    const seed: LibraryState = {
      folders: [
        { id: 'f1', name: '線性代數', sortOrder: 0, color: '#7c8cff' },
        { id: 'f2', name: '微積分', sortOrder: 1, color: '#4fc3a1' },
        { id: 'f3', name: '物理', sortOrder: 2, color: '#e3b341' },
      ],
      docs: [
        { id: 'd1', title: '期中考複習', kind: 'flow', folderId: 'f1', favorite: true, trashed: false, deletedAt: null, createdAt: -1, updatedAt: Date.now() - 1000, version: 3 },
        { id: 'd2', title: '牛頓法筆記', kind: 'flow', folderId: 'f2', favorite: false, trashed: false, deletedAt: null, createdAt: -1, updatedAt: Date.now() - 5000, version: 1 },
        { id: 'd3', title: '講義 Ch1-10', kind: 'pdf', folderId: 'f1', favorite: false, trashed: false, deletedAt: null, createdAt: -1, updatedAt: Date.now() - 90000, version: 1 },
        { id: 'd4', title: '電磁學公式', kind: 'flow', folderId: 'f3', favorite: true, trashed: false, deletedAt: null, createdAt: -1, updatedAt: Date.now() - 200000, version: 2 },
        { id: 'd5', title: '未分類草稿', kind: 'flow', folderId: null, favorite: false, trashed: false, deletedAt: null, createdAt: -1, updatedAt: Date.now() - 400000, version: 1 },
      ],
      trashRetentionDays: 30,
    };
    localStorage.setItem(this.key, JSON.stringify(seed));
    return seed;
  }
  private save(s: LibraryState): void { localStorage.setItem(this.key, JSON.stringify(s)); }
  async createBlankPdf(title: string, _paper: string, folderId: string | null): Promise<LibraryDoc> {
    const s = this.load();
    const d: LibraryDoc = {
      id: 'd' + Date.now(), title, kind: 'pdf', folderId,
      favorite: false, trashed: false, deletedAt: null,
      updatedAt: Date.now(), createdAt: Date.now(), version: 1
    };
    s.docs.unshift(d); this.save(s); return d;
  }
  async moveFolder() {}
  async moveFolderToParent() {}
  async mergePdfs(_ids: string[]): Promise<LibraryDoc> {
    const s = this.load();
    const d: LibraryDoc = {
      id: 'd' + Date.now(), title: '合併 PDF.pdf', kind: 'pdf', folderId: null,
      favorite: false, trashed: false, deletedAt: null,
      updatedAt: Date.now(), createdAt: Date.now(), version: 1
    };
    s.docs.unshift(d); this.save(s); return d;
  }
  async state() {
    const s = this.load();
    s.docs.forEach((d) => {
      if (typeof d.createdAt !== 'number' || d.createdAt <= 0) d.createdAt = d.updatedAt;
    });
    return s;
  }
  async createDoc(k: 'flow' | 'pdf', t: string, f: string | null) {
    const s = this.load();
    const d: LibraryDoc = { id: 'd' + Date.now(), title: t || (k === 'pdf' ? '示範.pdf' : '未命名'), kind: k, folderId: f, favorite: false, trashed: false, deletedAt: null, createdAt: Date.now(), updatedAt: Date.now(), version: 1 };
    s.docs.unshift(d); this.save(s); return d;
  }
  async renameDoc(id: string, t: string) { const s = this.load(); const d = s.docs.find(x => x.id === id); if (d) { d.title = t; d.updatedAt = Date.now(); this.save(s); } }
  async moveDoc(id: string, f: string | null) { const s = this.load(); const d = s.docs.find(x => x.id === id); if (d) { d.folderId = f; this.save(s); } }
  async toggleFavorite(id: string, f: boolean) { const s = this.load(); const d = s.docs.find(x => x.id === id); if (d) { d.favorite = f; this.save(s); } }
  async trashDoc(id: string) { const s = this.load(); const d = s.docs.find(x => x.id === id); if (d) { d.trashed = true; d.deletedAt = Date.now(); this.save(s); } }
  async restoreDoc(id: string) { const s = this.load(); const d = s.docs.find(x => x.id === id); if (d) { d.trashed = false; d.deletedAt = null; this.save(s); } }
  async purgeDoc(id: string) { const s = this.load(); s.docs = s.docs.filter(x => x.id !== id); this.save(s); }
  async purgeAll() { const s = this.load(); s.docs = s.docs.filter(x => !x.trashed); this.save(s); }
  async createFolder(name: string) { const s = this.load(); const f: Folder = { id: 'f' + Date.now(), name, sortOrder: s.folders.length, color: '#7c8cff' }; s.folders.push(f); this.save(s); return f; }
  async renameFolder(id: string, name: string) { const s = this.load(); const f = s.folders.find(x => x.id === id); if (f) { f.name = name; this.save(s); } }
  async deleteFolder(id: string) { const s = this.load(); s.folders = s.folders.filter(x => x.id !== id); s.docs.forEach(d => { if (d.folderId === id) d.folderId = null; }); this.save(s); }
  openDoc(id: string) { window.location.href = `index.html?openDoc=${encodeURIComponent(id)}`; }
  openSettings() { window.alert('設定（開發模式）'); }
  openAi() { window.alert('AI 面板（開發模式）'); }
  exportDoc() { window.alert('匯出（開發模式）'); }
  toggleTheme() {
    const cur = document.documentElement.dataset.theme;
    document.documentElement.dataset.theme = cur === 'light' ? 'dark' : 'light';
  }
}

type Nav = 'home' | 'folders' | 'favorites' | 'trash';

const api: LibraryApi = window.cefQuery ? new NativeLibraryApi() : new DemoLibraryApi();
let state: LibraryState = { docs: [], folders: [], trashRetentionDays: 30 };
let nav: Nav = 'home';
let query = '';
let sort: SortKey = 'recent';
let grid = true;
let activeFolder: string | null = null;
let selected = new Set<string>();

const $ = <T extends HTMLElement>(id: string) => document.getElementById(id) as T;
const content = $('content');
const heroTitle = $('hero-title');
const toastEl = $('toast');

// HTML 外殼的靜態圖示（搜尋、批次列…）統一由 ui/icons 填，不在 HTML 裡重複路徑。
hydrateIcons();

function toast(msg: string, action?: () => void): void {
  toastEl.innerHTML = '';
  const span = document.createElement('span');
  span.textContent = msg;
  toastEl.appendChild(span);
  if (action) {
    const b = document.createElement('button');
    b.textContent = '復原';
    b.onclick = () => { action(); toastEl.classList.remove('show'); };
    toastEl.appendChild(b);
  }
  toastEl.classList.add('show');
  window.setTimeout(() => toastEl.classList.remove('show'), 3500);
}

function relTime(ts: number): string {
  const d = new Date(ts);
  return `${d.getFullYear()}/${d.getMonth() + 1}/${d.getDate()} ${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`;
}

function dialog(title: string, bodyHtml: string, onConfirm: (root: HTMLElement) => Promise<void> | void): void {
  const root = $('dialog-root');
  root.innerHTML = `
    <div class="dialog-backdrop">
      <div class="dialog">
        <div class="dialog-title">${title}</div>
        <div class="dialog-body">${bodyHtml}</div>
        <div class="dialog-actions">
          <button class="btn cancel">取消</button>
          <button class="btn ok">確認</button>
        </div>
      </div>
    </div>`;
  const close = () => { root.innerHTML = ''; };
  (root.querySelector('.cancel') as HTMLButtonElement).onclick = close;
  (root.querySelector('.ok') as HTMLButtonElement).onclick = async () => {
    await onConfirm(root);
    close();
  };
}

async function refresh(): Promise<void> {
  state = await api.state();
  render();
}

function visibleDocs(): LibraryDoc[] {
  let docs = state.docs.slice();
  if (nav === 'trash') docs = docs.filter((d) => d.trashed);
  else docs = docs.filter((d) => !d.trashed);
  if (nav === 'favorites') docs = docs.filter((d) => d.favorite);
  if (nav === 'folders') docs = docs.filter((d) => d.folderId === activeFolder);
  if (query) docs = docs.filter((d) => d.title.toLowerCase().includes(query.toLowerCase()));
  const cmp = (a: LibraryDoc, b: LibraryDoc) => {
    if (sort === 'title') return a.title.localeCompare(b.title, 'zh-Hant');
    // 「建立時間」與「最近修改」是不同的排序鍵（Android 對等）。
    if (sort === 'created') return (b.createdAt ?? b.updatedAt) - (a.createdAt ?? a.updatedAt);
    return b.updatedAt - a.updatedAt;
  };
  return docs.sort(cmp);
}

function folderName(id: string | null): string {
  if (!id) return '未分類';
  return state.folders.find((f) => f.id === id)?.name ?? '未分類';
}

function escapeHtml(s: string): string {
  return s.replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]!));
}

function docCard(d: LibraryDoc): HTMLElement {
  const card = document.createElement('div');
  card.className = `doc-card ${grid ? 'grid' : 'list'}${selected.has(d.id) ? ' selected' : ''}`;
  card.innerHTML = `
    <div class="doc-icon ${d.kind === 'pdf' ? 'pdf' : 'flow'}">${d.kind === 'pdf' ? 'PDF' : 'MD'}</div>
    <div class="doc-info">
      <div class="doc-title" title="${escapeHtml(d.title || '未命名')}">${escapeHtml(d.title || '未命名')}</div>
      <div class="doc-meta">${relTime(d.updatedAt)} · v${d.version} · ${folderName(d.folderId)}</div>
    </div>
    <div class="doc-actions">
      ${d.trashed
        ? `<button data-act="restore" title="還原">${icon('restore')}</button><button data-act="purge" title="永久刪除">${icon('x')}</button>`
        : `<button data-act="fav" title="收藏">${icon(d.favorite ? 'star-filled' : 'star')}</button>
           <button data-act="rename" title="重新命名">${icon('edit')}</button>
           <button data-act="export" title="匯出／分享">${icon('download')}</button>
           <button data-act="move" title="移動">${icon('folder')}</button>
           <button data-act="trash" title="移入垃圾桶">${icon('trash')}</button>`}
    </div>`;
  card.draggable = true;
  card.addEventListener('dragstart', (e) => {
    e.dataTransfer?.setData('text/inkflow-doc', d.id);
  });
  card.addEventListener('click', (e) => {
    const t = e.target as HTMLElement;
    const btn = t.closest('button');
    if (btn) { void handleDocAction(btn.dataset.act ?? '', d); return; }
    if (e.shiftKey) {
      if (selected.has(d.id)) selected.delete(d.id); else selected.add(d.id);
      render();
    } else {
      api.openDoc(d.id);
    }
  });
  return card;
}

async function handleDocAction(act: string, d: LibraryDoc): Promise<void> {
  switch (act) {
    case 'fav': await api.toggleFavorite(d.id, !d.favorite); await refresh(); break;
    case 'export': api.exportDoc(d.id, d.kind); break;
    case 'rename':
      dialog('重新命名', `<input id="d-title" value="${escapeHtml(d.title)}" />`, async (root) => {
        const v = (root.querySelector('#d-title') as HTMLInputElement).value.trim();
        if (v) await api.renameDoc(d.id, v);
        await refresh();
      });
      break;
    case 'move':
      dialog('移動到資料夾', `<select id="d-folder"><option value="">未分類</option>${state.folders.map((f) => `<option value="${f.id}"${f.id === d.folderId ? ' selected' : ''}>${escapeHtml(f.name)}</option>`).join('')}</select>`, async (root) => {
        const v = (root.querySelector('#d-folder') as HTMLSelectElement).value || null;
        await api.moveDoc(d.id, v);
        await refresh();
      });
      break;
    case 'trash':
      await api.trashDoc(d.id);
      toast('已移入垃圾桶', () => { void api.restoreDoc(d.id).then(refresh); });
      await refresh();
      break;
    case 'restore': await api.restoreDoc(d.id); await refresh(); break;
    case 'purge': await api.purgeDoc(d.id); await refresh(); break;
  }
}

function renderFolders(): HTMLElement {
  const wrap = document.createElement('div');
  wrap.className = 'folder-grid';
  for (const f of state.folders) {
    const el = document.createElement('div');
    el.className = 'folder-card';
    const count = state.docs.filter((d) => !d.trashed && d.folderId === f.id).length;
    el.innerHTML = `<div class="folder-ic" style="color:${f.color}">${icon('folder')}</div><div class="folder-name">${escapeHtml(f.name)}</div><div class="folder-count">${count} 份文件</div>`;
    el.ondblclick = () => { activeFolder = f.id; nav = 'folders'; syncNav(); render(); };
    // Android dragAndDropTarget 對等：把文件卡拖到資料夾卡即移動。
    el.addEventListener('dragover', (e) => { e.preventDefault(); el.classList.add('drop-target'); });
    el.addEventListener('dragleave', () => el.classList.remove('drop-target'));
    el.addEventListener('drop', (e) => {
      e.preventDefault();
      el.classList.remove('drop-target');
      const id = e.dataTransfer?.getData('text/inkflow-doc');
      if (id) void api.moveDoc(id, f.id).then(refresh);
    });
    const rename = document.createElement('button');
    setIcon(rename, 'edit'); rename.className = 'folder-btn'; rename.title = '重新命名';
    rename.onclick = (e) => {
      e.stopPropagation();
      dialog('重新命名資料夾', `<input id="d-name" value="${escapeHtml(f.name)}" />`, async (root) => {
        const v = (root.querySelector('#d-name') as HTMLInputElement).value.trim();
        if (v) await api.renameFolder(f.id, v);
        await refresh();
      });
    };
    const del = document.createElement('button');
    setIcon(del, 'x'); del.className = 'folder-btn'; del.title = '刪除資料夾';
    del.onclick = (e) => {
      e.stopPropagation();
      dialog('刪除資料夾', `<p>「${escapeHtml(f.name)}」裡的文件會變成未分類（不會被刪除）。</p>`, async () => {
        await api.deleteFolder(f.id);
        if (activeFolder === f.id) activeFolder = null;
        await refresh();
      });
    };
    const up = document.createElement('button');
    setIcon(up, 'chevron-up'); up.className = 'folder-btn'; up.title = '上移';
    up.onclick = (e) => { e.stopPropagation(); void api.moveFolder(f.id, true).then(refresh); };
    const down = document.createElement('button');
    setIcon(down, 'chevron-down'); down.className = 'folder-btn'; down.title = '下移';
    down.onclick = (e) => { e.stopPropagation(); void api.moveFolder(f.id, false).then(refresh); };
    const toParent = document.createElement('button');
    setIcon(toParent, 'corner-up-left'); toParent.className = 'folder-btn'; toParent.title = '移到上層';
    toParent.onclick = (e) => {
      e.stopPropagation();
      void api.moveFolderToParent(f.id, null).then(refresh);
    };
    el.append(rename, up, down, toParent, del);
    wrap.appendChild(el);
  }
  const add = document.createElement('div');
  add.className = 'folder-card add';
  add.innerHTML = `<div class="folder-ic">${icon('plus')}</div><div class="folder-name">新增資料夾</div>`;
  add.onclick = () => {
    dialog('新增資料夾', `<input id="d-name" placeholder="資料夾名稱" />`, async (root) => {
      const v = (root.querySelector('#d-name') as HTMLInputElement).value.trim();
      if (v) await api.createFolder(v);
      await refresh();
    });
  };
  wrap.appendChild(add);
  return wrap;
}

// 診斷/深連結用：?nav=folders|favorites|trash（一般啟動為 home）。
(function applyNavQuery() {
  const q = new URLSearchParams(location.search).get('nav') as Nav | null;
  if (q && ['home', 'folders', 'favorites', 'trash'].includes(q)) {
    nav = q;
    if (q === 'folders') activeFolder = null;
  }
})();

function syncNav(): void {
  document.querySelectorAll<HTMLElement>('.nav-item').forEach((b) => b.classList.toggle('active', b.dataset.nav === nav));
}

function updateBatchBar(): void {
  const bar = $('batch-bar');
  bar.classList.toggle('show', selected.size > 0);
  $('batch-count').textContent = `已選 ${selected.size} 項`;
  const ids = Array.from(selected);
  const allPdf = ids.length > 1 && ids.every((id) => state.docs.find((d) => d.id === id)?.kind === 'pdf');
  ($('batch-merge') as HTMLElement).style.display = allPdf ? '' : 'none';
}

function render(): void {
  const titles: Record<Nav, string> = { home: '所有文件', folders: activeFolder ? folderName(activeFolder) : '資料夾', favorites: '收藏', trash: '垃圾桶' };
  heroTitle.textContent = titles[nav];
  // 垃圾桶頁才有「清空垃圾桶」；其他地方隱藏。
  ($('empty-trash') as HTMLElement).style.display = nav === 'trash' ? '' : 'none';
  updateBatchBar();
  content.innerHTML = '';
  if (nav === 'folders' && activeFolder === null) { content.appendChild(renderFolders()); return; }
  const docs = visibleDocs();
  if (docs.length === 0) {
    const empty = document.createElement('div');
    empty.className = 'empty';
    empty.textContent = nav === 'trash' ? '垃圾桶是空的' : query ? '找不到符合的文件' : '這裡還沒有文件';
    content.appendChild(empty);
    return;
  }
  const wrap = document.createElement('div');
  wrap.className = `doc-list ${grid ? 'grid' : 'list'}`;
  for (const d of docs) wrap.appendChild(docCard(d));
  content.appendChild(wrap);
}

function setNav(next: Nav): void {
  nav = next;
  if (nav === 'folders') activeFolder = null;
  selected.clear();
  syncNav();
  render();
}

document.querySelectorAll<HTMLElement>('.nav-item').forEach((b) => {
  b.onclick = () => setNav(b.dataset.nav as Nav);
});

// 桌面殼的原生側欄呼叫：window.inkLibraryNav('home'|'folders'|'favorites'|'trash')
(window as unknown as { inkLibraryNav?: (n: string) => void }).inkLibraryNav = (n: string) => {
  if (['home', 'folders', 'favorites', 'trash'].includes(n)) setNav(n as Nav);
};


$('search').addEventListener('input', (e) => { query = (e.target as HTMLInputElement).value; render(); });
$('sort').addEventListener('change', (e) => { sort = (e.target as HTMLSelectElement).value as SortKey; render(); });
$('view-btn').addEventListener('click', () => {
  grid = !grid;
  setIcon($('view-btn'), grid ? 'grid' : 'list');
  render();
});
// 舊網頁 Dock 已移除：主題／設定／AI 由原生側欄與選單負責。
$('new-flow').addEventListener('click', () => {
  dialog('新增 Flow 文件', `<input id="d-title" placeholder="文件名稱" value="未命名" />`, async (root) => {
    const v = (root.querySelector('#d-title') as HTMLInputElement).value.trim() || '未命名';
    const d = await api.createDoc('flow', v, nav === 'folders' ? activeFolder : null);
    await refresh();
    api.openDoc(d.id);
  });
});
$('new-pdf').addEventListener('click', () => {
  // 原生殼：直接開本機選檔對話框（FlowRpc.libraryCreateDoc("pdf") 負責複製＋註冊）。
  // 取消時 bridge 回 error，這裡安靜忽略，不當成錯誤。
  void api.createDoc('pdf', '', nav === 'folders' ? activeFolder : null)
    .then(() => refresh())
    .catch(() => {});
});

$('new-blank').addEventListener('click', () => {
  dialog('新增空白筆記', `<input id="d-title" value="未命名筆記" placeholder="檔案名稱" />
    <select id="d-paper"><option value="A4">A4（595×842）</option><option value="A5">A5（420×595）</option><option value="LETTER">Letter（612×792）</option></select>`,
    async (root) => {
      const title = (root.querySelector('#d-title') as HTMLInputElement).value.trim() || '未命名筆記';
      const paper = (root.querySelector('#d-paper') as HTMLSelectElement).value;
      const d = await api.createBlankPdf(title, paper, nav === 'folders' ? activeFolder : null);
      await refresh();
      api.openDoc(d.id);
    });
});

$('empty-trash').addEventListener('click', () => {
  dialog('清空垃圾桶', '<p>垃圾桶內的所有文件會被永久刪除，無法復原。確定嗎？</p>', async () => {
    await api.purgeAll();
    selected.clear();
    await refresh();
    toast('垃圾桶已清空');
  });
});

async function batchDone(): Promise<void> {
  selected.clear();
  await refresh();
}

$('batch-merge').addEventListener('click', () => {
  const ids = Array.from(selected);
  void api.mergePdfs(ids)
    .then(() => batchDone())
    .then(() => toast('PDF 已合併'))
    .catch((e) => toast(`合併失敗：${String(e)}`));
});

$('batch-fav').addEventListener('click', () => {
  void Promise.all(Array.from(selected).map((id) => api.toggleFavorite(id, true)))
    .then(batchDone);
});

$('batch-move').addEventListener('click', () => {
  dialog('移動到資料夾', `<select id="d-folder"><option value="">未分類</option>${state.folders.map((f) => `<option value="${f.id}">${escapeHtml(f.name)}</option>`).join('')}</select>`, async (root) => {
    const v = (root.querySelector('#d-folder') as HTMLSelectElement).value || null;
    await Promise.all(Array.from(selected).map((id) => api.moveDoc(id, v)));
    await batchDone();
  });
});

$('batch-trash').addEventListener('click', () => {
  void Promise.all(Array.from(selected).map((id) => api.trashDoc(id)))
    .then(batchDone)
    .then(() => toast('已移入垃圾桶'));
});

$('batch-clear').addEventListener('click', () => { selected.clear(); render(); });

void refresh().catch((e) => {
  content.innerHTML = `<div class="empty">載入失敗：${escapeHtml(String(e))}</div>`;
});
