import { basicSetup } from 'codemirror';
import { EditorView, placeholder } from '@codemirror/view';
import { Compartment, EditorState } from '@codemirror/state';
import { redo as cmRedo, undo as cmUndo } from '@codemirror/commands';
import { oneDark } from '@codemirror/theme-one-dark';
import { forcedTheme } from './themeOverride';
import { resolveSearch } from '../core/editMatch';

export interface EditBlock {
  search: string;
  replace: string;
}

export interface EditApplyResult {
  applied: number;
  failed: Array<{ search: string; reason: string }>;
}

export interface EditorPane {
  readonly view: EditorView;
  getDoc(): string;
  setDoc(markdown: string): void;
  /** 復原上一個可復原的變更（含 setDoc 造成的整份替換）；無可復原時回 false。 */
  undo(): boolean;
  /** 重做上一個被復原的變更。 */
  redo(): boolean;
  /** 目前選取文字；沒有選取回空字串。 */
  getSelectionText(): string;
  /** 搜尋／取代（AI 編輯用）。只套用恰好命中一次的段落。 */
  applyEdits(blocks: EditBlock[]): EditApplyResult;
  /** 註冊文件變更回呼；輸入後由 main 統一 debounce */
  onDocChange(cb: (doc: string) => void): void;
  /** 在游標所在行後插入一塊手寫留白（::blank(N)）。 */
  insertBlank(height: number): void;
  /** 在文件最後插入留白；手寫模式沒有游標時用這條。 */
  insertBlankAtEnd(height: number): void;
  focus(): void;
}

const darkQuery = () => window.matchMedia('(prefers-color-scheme: dark)');
const isDark = () => forcedTheme() === 'dark' || (forcedTheme() === null && darkQuery().matches);

/**
 * CM6 編輯區：basicSetup（含 lineNumbers、history 綁 Mod-z/Mod-y、search keymap）
 * ＋ prose placeholder。
 * 主題跟隨 prefers-color-scheme：深色用 @codemirror/theme-one-dark，亮色用預設。
 * URL `?theme=dark|light` 可強制覆蓋（Android 殼層以 isDarkTheme 傳入）。
 * 系統主題切換時動態 reconfigure（Compartment；強制模式下忽略系統變更）。
 */
export function createEditorPane(parent: HTMLElement): EditorPane {
  const listeners: ((doc: string) => void)[] = [];
  const themeCompartment = new Compartment();

  const themeFor = (dark: boolean) => (dark ? oneDark : []);

  const state = EditorState.create({
    doc: '',
    extensions: [
      basicSetup,
      themeCompartment.of(themeFor(isDark())),
      placeholder('開始寫…（支援 $行內數學$、$$區塊數學$$）'),
      EditorView.lineWrapping,
      EditorView.updateListener.of((update) => {
        if (update.docChanged) {
          const doc = update.state.doc.toString();
          for (const cb of listeners) cb(doc);
        }
      }),
    ],
  });

  const view = new EditorView({ state, parent });

  // 系統深淺色切換 → 重配主題（強制主題時忽略系統變更）
  darkQuery().addEventListener('change', (e) => {
    if (forcedTheme() !== null) return;
    view.dispatch({ effects: themeCompartment.reconfigure(themeFor(e.matches)) });
  });

  return {
    view,
    getDoc: () => view.state.doc.toString(),
    setDoc(markdown: string) {
      view.dispatch({
        changes: { from: 0, to: view.state.doc.length, insert: markdown },
      });
    },
    undo: () => cmUndo(view),
    redo: () => cmRedo(view),
    getSelectionText(): string {
      const { from, to } = view.state.selection.main;
      return from === to ? '' : view.state.sliceDoc(from, to);
    },
    applyEdits(blocks: EditBlock[]): EditApplyResult {
      const doc = view.state.doc.toString();
      const failed: Array<{ search: string; reason: string }> = [];
      const accepted: Array<{ from: number; to: number; insert: string }> = [];

      for (const block of blocks) {
        const search = String(block.search ?? '');
        const replace = String(block.replace ?? '');
        if (search === '') {
          if (doc.trim() !== '') {
            failed.push({ search, reason: '空文件才能用空白 SEARCH 整份新增' });
            continue;
          }
          accepted.push({ from: 0, to: doc.length, insert: replace });
          continue;
        }
        // 三層比對（exact → normalized → fuzzy）：笨模型的 SEARCH 常差一兩個字，
        // 精確比對等於大部分提案作廢。命中位置由 resolveSearch 決定，一律要求唯一。
        const match = resolveSearch(doc, search);
        if (match.kind === 'missing') {
          failed.push({ search, reason: '找不到原文（含近似比對）' });
          continue;
        }
        if (match.kind === 'ambiguous') {
          failed.push({ search, reason: '原文出現多次或比對不明確' });
          continue;
        }
        const overlaps = accepted.some((c) => match.from < c.to && match.to > c.from);
        if (overlaps) {
          failed.push({ search, reason: '與另一段編輯重疊' });
          continue;
        }
        accepted.push({ from: match.from, to: match.to, insert: replace });
      }

      if (accepted.length === 0) return { applied: 0, failed };

      // CodeMirror 的多段 change 必須依 from 由小到大；座標都以原文件為準，
      // 一次 dispatch 由 ChangeSet 自己處理位移（不是逐段 setDoc）。
      accepted.sort((a, b) => a.from - b.from);
      view.dispatch({
        changes: accepted.map((c) => ({ from: c.from, to: c.to, insert: c.insert })),
        selection: { anchor: Math.min(accepted[0].from, view.state.doc.length) },
      });
      return { applied: accepted.length, failed };
    },
    onDocChange(cb: (doc: string) => void) {
      listeners.push(cb);
    },
    insertBlank(height: number) {
      const pos = view.state.selection.main.head;
      const line = view.state.doc.lineAt(pos);
      insertBlankAt(line.to, height);
    },
    insertBlankAtEnd(height: number) {
      insertBlankAt(view.state.doc.length, height);
    },
    focus() {
      view.focus();
    },
  };

  function insertBlankAt(pos: number, height: number): void {
    const clamped = Math.max(40, Math.min(1200, Math.round(height)));
    // explicit id：留在源碼裡，前面插入多少行都不會換 id，筆永遠找得到這塊紙。
    const id = Math.random().toString(36).slice(2, 7);
    const insert = `\n\n::blank(${clamped}, ${id})\n\n`;
    view.dispatch({
      changes: { from: pos, insert },
      selection: { anchor: pos + insert.length },
    });
    view.focus();
  }
}
