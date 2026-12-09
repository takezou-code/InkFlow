/**
 * 主畫面（書庫）的資料契約。Android 有的功能，web 版全部對等：
 * 首頁／資料夾／收藏／垃圾桶、搜尋、排序、網格/清單、多選、復原。
 *
 * 橋接 transport：桌面用 cefQuery、dev 用 localStorage mock（同一個介面）。
 */

export interface LibraryDoc {
  id: string;
  title: string;
  kind: 'flow' | 'pdf';
  folderId: string | null;
  favorite: boolean;
  trashed: boolean;
  deletedAt: number | null;
  updatedAt: number;
  createdAt: number;
  version: number;
}

export interface Folder {
  id: string;
  name: string;
  sortOrder: number;
  color: string;
}

export interface LibraryState {
  docs: LibraryDoc[];
  folders: Folder[];
  trashRetentionDays: number;
}

export type SortKey = 'recent' | 'title' | 'created';

export interface LibraryApi {
  state(): Promise<LibraryState>;
  createDoc(kind: 'flow' | 'pdf', title: string, folderId: string | null): Promise<LibraryDoc>;
  renameDoc(id: string, title: string): Promise<void>;
  moveDoc(id: string, folderId: string | null): Promise<void>;
  toggleFavorite(id: string, favorite: boolean): Promise<void>;
  trashDoc(id: string): Promise<void>;
  restoreDoc(id: string): Promise<void>;
  purgeDoc(id: string): Promise<void>;
  purgeAll(): Promise<void>;
  createBlankPdf(title: string, paper: string, folderId: string | null): Promise<LibraryDoc>;
  mergePdfs(ids: string[]): Promise<LibraryDoc>;
  createFolder(name: string): Promise<Folder>;
  renameFolder(id: string, name: string): Promise<void>;
  deleteFolder(id: string): Promise<void>;
  moveFolder(id: string, up: boolean): Promise<void>;
  moveFolderToParent(id: string, parentId: string | null): Promise<void>;
  openDoc(id: string): void;
  openSettings(): void;
  openAi(): void;
  exportDoc(id: string, kind: 'flow' | 'pdf'): void;
  toggleTheme(): void;
}

// cefQuery 的全域宣告在 nativeBridge.ts / pdfMain.ts 已有，這裡不重複宣告（TS2717）。
// window.cefQuery 的結構相容：request/onSuccess/onFailure 共用同一條 JSON-RPC。

function call(method: string, args: unknown[] = []): Promise<unknown> {
  return new Promise((resolve, reject) => {
    const cef = window.cefQuery;
    if (!cef) {
      reject(new Error('cefQuery 不可用（主畫面須在桌面殼執行）'));
      return;
    }
    cef({
      request: JSON.stringify({ method, args }),
      onSuccess: (r) => {
        try { resolve(JSON.parse(r) as unknown); } catch (e) { reject(e); }
      },
      onFailure: (_c, m) => reject(new Error(m || '橋呼叫失敗')),
    });
  });
}

export class NativeLibraryApi implements LibraryApi {
  async state() { return await call('libraryState') as LibraryState; }
  async createDoc(k: 'flow' | 'pdf', t: string, f: string | null) { return await call('libraryCreateDoc', [k, t, f]) as LibraryDoc; }
  async renameDoc(id: string, t: string) { await call('libraryRenameDoc', [id, t]); }
  async moveDoc(id: string, f: string | null) { await call('libraryMoveDoc', [id, f]); }
  async toggleFavorite(id: string, f: boolean) { await call('libraryFavorite', [id, f]); }
  async trashDoc(id: string) { await call('libraryTrash', [id]); }
  async restoreDoc(id: string) { await call('libraryRestore', [id]); }
  async purgeDoc(id: string) { await call('libraryPurge', [id]); }
  async purgeAll() { await call('libraryPurgeAll'); }
  async createBlankPdf(title: string, paper: string, folderId: string | null): Promise<LibraryDoc> {
    const r = await call('libraryCreateBlankPdf', [title, paper, folderId]) as { id: string };
    return {
      id: r.id, title, kind: 'pdf', folderId, favorite: false,
      trashed: false, deletedAt: null, updatedAt: Date.now(), createdAt: Date.now(), version: 1
    };
  }
  async mergePdfs(ids: string[]): Promise<LibraryDoc> {
    const r = await call('pdfMerge', [ids, '合併 PDF.pdf']) as { uri: string };
    return {
      id: r.uri, title: '合併 PDF.pdf', kind: 'pdf' as const, folderId: null,
      favorite: false, trashed: false, deletedAt: null,
      updatedAt: Date.now(), createdAt: Date.now(), version: 1
    };
  }
  async createFolder(name: string) { return await call('libraryCreateFolder', [name]) as Folder; }
  async renameFolder(id: string, name: string) { await call('libraryRenameFolder', [id, name]); }
  async deleteFolder(id: string) { await call('libraryDeleteFolder', [id]); }
  async moveFolder(id: string, up: boolean) { await call('libraryMoveFolder', [id, up]); }
  async moveFolderToParent(id: string, parentId: string | null) {
    await call('libraryMoveFolderToParent', [id, parentId]);
  }
  openDoc(id: string) { call('libraryOpenDoc', [id]).catch(() => {}); }
  openSettings() { call('libraryOpenSettings').catch(() => {}); }
  openAi() { call('libraryOpenAi').catch(() => {}); }
  exportDoc(id: string, kind: 'flow' | 'pdf') { call('libraryExportDoc', [id, kind]).catch(() => {}); }
  toggleTheme() { call('libraryToggleTheme').catch(() => {}); }
}
