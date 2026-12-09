/**
 * Flow 編輯器的「存檔／狀態」核心（純 TS，無 DOM、無 bridge）。
 *
 * 為什麼要有這一層：原本 main.ts 把 `dirty`、`saveTimer`、`saveNow`、狀態列
 * 全部攤在一個函式裡，存檔是 fire-and-forget，錯誤只寫狀態列，呼叫端（原生）
 * 卻仍拿到「成功」。這裡把「誰是真相、什麼時候算存好、失敗怎麼重試」集中成
 * 一個可單測的狀態機：
 *
 *   idle → loading → ready ⇄ dirty → saving → saved
 *                                  ↘ error（保留 pending，下次 flush 重試）
 *
 * 設計約束：
 *  - 同一時間最多一筆 save in-flight；期間的新編輯合併成 pending，存完再補存。
 *  - `flush()` 只有在宿主真的回報存檔成功後才 resolve——呼叫端不該再自行假設。
 *  - 文件尚未載入時 `applyAppend()` 回 null，避免把整份文件覆寫成只剩 AI 文字。
 *  - 純字串函式 `appendBlockText()` 與狀態機分開，兩者都能直接單測。
 *
 * 這一層刻意不 import DOM 或 CodeMirror；宿主只透過 `SessionHost`（load/save）
 * 注入，因此 vitest 用假宿主就能跑完整流程。
 */

export interface SessionDoc {
  id: string;
  title: string;
  markdown: string;
  version: number;
  updatedAt: number;
}

/** 核心只需要這兩個能力；Bridge / LocalStorageBridge 都結構相容。 */
export interface SessionHost {
  load(id: string): Promise<SessionDoc>;
  save(id: string, markdown: string): Promise<SessionDoc>;
}

export type SessionPhase =
  | 'idle'
  | 'loading'
  | 'ready'
  | 'dirty'
  | 'saving'
  | 'saved'
  | 'error';

export interface SessionState {
  phase: SessionPhase;
  doc: SessionDoc | null;
  error: string | null;
}

export interface SessionOptions {
  host: SessionHost;
  /** 編輯後多久落庫；預設 800ms（與舊 main.ts 行為一致）。 */
  debounceMs?: number;
  /** 每次狀態變化都回呼；狀態列／測試用。 */
  onState?: (state: SessionState) => void;
}

const DEFAULT_DEBOUNCE_MS = 800;

/**
 * AI 圈選／外部內容接到文件後面：空行分隔，兩端 trim。
 * 空字串或純空白回傳原內容（呼叫端據此判斷「沒有可寫入的東西」）。
 */
export function appendBlockText(current: string, addition: string): string {
  const add = addition.trim();
  if (!add) return current;
  return `${current.trimEnd()}\n\n${add}`.trim();
}

export class SessionController {
  private readonly host: SessionHost;
  private readonly debounceMs: number;
  private readonly onState?: (state: SessionState) => void;

  private doc: SessionDoc | null = null;
  private pendingMarkdown: string | null = null;
  private phase: SessionPhase = 'idle';
  private error: string | null = null;
  private timer: ReturnType<typeof setTimeout> | null = null;
  private inFlight: Promise<SessionDoc> | null = null;
  private disposed = false;

  constructor(opts: SessionOptions) {
    this.host = opts.host;
    this.debounceMs = opts.debounceMs ?? DEFAULT_DEBOUNCE_MS;
    this.onState = opts.onState;
  }

  getState(): SessionState {
    return { phase: this.phase, doc: this.doc, error: this.error };
  }

  getDoc(): SessionDoc | null {
    return this.doc;
  }

  /** 有尚未落庫的編輯（不含正在 in-flight 的那一筆）。 */
  isDirty(): boolean {
    return this.pendingMarkdown != null;
  }

  /**
   * 載入文件。呼叫端提供 loader（含「找不到就退回最近一份／新建」的殼層邏輯），
   * 核心只負責狀態與錯誤。
   */
  async open(load: () => Promise<SessionDoc>): Promise<SessionDoc> {
    this.setPhase('loading');
    try {
      const doc = await load();
      this.doc = doc;
      this.pendingMarkdown = null;
      this.setPhase('ready');
      return doc;
    } catch (e) {
      this.setPhase('error', messageOf(e));
      throw e;
    }
  }

  /** 原生 ⋮ 重新命名後同步標題（不影響 markdown／版本）。 */
  setTitle(title: string): void {
    if (!this.doc) return;
    this.doc = { ...this.doc, title };
    this.emit();
  }

  /** 編輯器內容變更：記 pending、排 debounce。與已存內容相同時 no-op。 */
  edit(markdown: string): void {
    if (!this.doc || this.disposed) return;
    const current = this.pendingMarkdown ?? this.doc.markdown;
    if (markdown === current) return;
    this.pendingMarkdown = markdown;
    this.setPhase('dirty');
    this.schedule();
  }

  /**
   * 把一段文字接在目前內容後面（AI 圈選回覆用）。
   * 回傳新的 markdown；文件尚未載入或沒有實際變更時回 null。
   */
  applyAppend(text: string): string | null {
    if (!this.doc || this.phase === 'idle' || this.phase === 'loading') return null;
    const current = this.pendingMarkdown ?? this.doc.markdown;
    const next = appendBlockText(current, text);
    if (next === current) return null;
    this.pendingMarkdown = next;
    this.setPhase('dirty');
    this.schedule();
    return next;
  }

  /**
   * 立即落庫：取消 debounce、等掉 in-flight、必要時再存一次。
   * 只有宿主回報成功才 resolve；失敗會保留 pending 並 reject。
   */
  async flush(): Promise<SessionDoc> {
    if (!this.doc) throw new Error('文件尚未載入');
    this.clearTimer();
    if (this.inFlight) {
      try {
        await this.inFlight;
      } catch {
        // 上一筆失敗已把內容放回 pending；下面會重試一次。
      }
    }
    if (this.pendingMarkdown == null) return this.doc;
    return this.save();
  }

  /** 停止排程；之後的 edit／flush 不再動作（頁面卸載用）。 */
  dispose(): void {
    this.disposed = true;
    this.clearTimer();
  }

  private schedule(): void {
    this.clearTimer();
    this.timer = setTimeout(() => {
      this.timer = null;
      void this.save().catch(() => {
        // 錯誤已由 onState 回報；這裡只避免 unhandled rejection。
      });
    }, this.debounceMs);
  }

  private clearTimer(): void {
    if (this.timer != null) {
      clearTimeout(this.timer);
      this.timer = null;
    }
  }

  private save(): Promise<SessionDoc> {
    if (!this.doc) return Promise.reject(new Error('文件尚未載入'));
    if (this.inFlight) return this.inFlight;

    const markdown = this.pendingMarkdown ?? this.doc.markdown;
    this.pendingMarkdown = null;
    this.setPhase('saving');
    const docId = this.doc.id;

    const promise = (async () => {
      try {
        const saved = await this.host.save(docId, markdown);
        this.doc = saved;
        if (this.pendingMarkdown != null) {
          // 存檔期間又有新編輯：保持 dirty，等 debounce 再補存。
          this.setPhase('dirty');
          this.schedule();
        } else {
          this.setPhase('saved');
        }
        return saved;
      } catch (e) {
        // 失敗：把這一筆放回 pending（除非期間已有更新的編輯），下次 flush 重試。
        if (this.pendingMarkdown == null) this.pendingMarkdown = markdown;
        this.setPhase('error', messageOf(e));
        throw e;
      } finally {
        this.inFlight = null;
      }
    })();

    this.inFlight = promise;
    return promise;
  }

  private setPhase(phase: SessionPhase, error: string | null = null): void {
    this.phase = phase;
    this.error = error;
    this.emit();
  }

  private emit(): void {
    if (this.disposed) return;
    this.onState?.(this.getState());
  }
}

function messageOf(e: unknown): string {
  return e instanceof Error ? e.message : String(e);
}
