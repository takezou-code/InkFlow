import type { Bridge, FlowDoc } from './bridge';

const STORAGE_KEY = 'inkflow.flowdocs';
const LAST_ID_KEY = 'inkflow.flowdocs.lastId';
/** localStorage 寫入上限（UTF-16 字元數，約 8MB 以 2 bytes/char 計） */
const MAX_STORE_CHARS = 4 * 1024 * 1024;

function newId(): string {
  // crypto.randomUUID 在 Chrome 92+ 與現代 Node 皆可用；不支援時退回時間戳+隨機數
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  return `doc-${Date.now()}-${Math.random().toString(36).slice(2)}`;
}

function readAll(): FlowDoc[] {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) return [];
    const parsed: unknown = JSON.parse(raw);
    if (!Array.isArray(parsed)) return [];
    return parsed.filter(
      (d): d is FlowDoc =>
        typeof d === 'object' && d !== null &&
        typeof (d as FlowDoc).id === 'string' &&
        typeof (d as FlowDoc).markdown === 'string',
    );
  } catch (err) {
    console.error('[bridge] 讀取 localStorage 失敗:', err);
    return [];
  }
}

function writeAll(docs: FlowDoc[]): void {
  const raw = JSON.stringify(docs);
  if (raw.length > MAX_STORE_CHARS) {
    throw new Error('文件儲存已超過 8MB 上限，此次未寫入。請先下載 .md 備份或刪除舊文件。');
  }
  localStorage.setItem(STORAGE_KEY, raw);
}

export function getLastDocId(): string | null {
  return localStorage.getItem(LAST_ID_KEY);
}

export function setLastDocId(id: string): void {
  localStorage.setItem(LAST_ID_KEY, id);
}

/**
 * M1 用 localStorage 模擬文件存儲。M2（Android）/ M3（Desktop）換實現，保持 Bridge 介面不變。
 * key: `inkflow.flowdocs`（JSON 陣列）；save 時 version+1；超過 8MB 上限拒絕寫入並拋出錯誤。
 */
export class LocalStorageBridge implements Bridge {
  async list(): Promise<FlowDoc[]> {
    return readAll().sort((a, b) => b.updatedAt - a.updatedAt);
  }

  async create(title: string): Promise<FlowDoc> {
    const docs = readAll();
    const doc: FlowDoc = {
      id: newId(),
      title: title.trim() || '未命名',
      markdown: '',
      version: 1,
      updatedAt: Date.now(),
    };
    writeAll([...docs, doc]);
    setLastDocId(doc.id);
    return doc;
  }

  async load(id: string): Promise<FlowDoc> {
    const doc = readAll().find((d) => d.id === id);
    if (!doc) throw new Error(`找不到文件：${id}`);
    setLastDocId(doc.id);
    return doc;
  }

  async save(id: string, markdown: string): Promise<FlowDoc> {
    const docs = readAll();
    const idx = docs.findIndex((d) => d.id === id);
    if (idx === -1) throw new Error(`找不到文件：${id}`);
    const updated: FlowDoc = {
      ...docs[idx],
      markdown,
      version: docs[idx].version + 1,
      updatedAt: Date.now(),
    };
    docs[idx] = updated;
    writeAll(docs); // 超過上限 → throw，由呼叫端提示
    return updated;
  }

  async remove(id: string): Promise<void> {
    writeAll(readAll().filter((d) => d.id !== id));
  }
}

/** 下載文件為 .md（M1 驗收用） */
export function downloadDoc(doc: FlowDoc): void {
  const blob = new Blob([doc.markdown], { type: 'text/markdown;charset=utf-8' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  const safeTitle = doc.title.replace(/[\\/:*?"<>|]/g, '_').trim() || 'flowdoc';
  a.href = url;
  a.download = `${safeTitle}.md`;
  a.click();
  URL.revokeObjectURL(url);
}
