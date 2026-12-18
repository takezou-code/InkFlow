import { basicSetup } from 'codemirror';
import { EditorView, placeholder } from '@codemirror/view';
import { Compartment, EditorState } from '@codemirror/state';
import { redo as cmRedo, undo as cmUndo } from '@codemirror/commands';
import { oneDark } from '@codemirror/theme-one-dark';
import { forcedTheme } from './themeOverride';
import { planEdits, type EditBlock, type EditApplyResult } from '../core/editPlan';
import { inlineDiffExtension } from '../ai/inlineDiff';

export type { EditBlock, EditApplyResult };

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
 * 原生手感：Android WebView 的 CodeMirror 預設帶網頁痕跡（瀏覽器藍選取、
 * 深色模式下看不清的 caret、拼字紅線、行號欄）。只調這些，不動排版。
 */
const nativeFeelTheme = EditorView.theme({
  '&': { backgroundColor: 'transparent' },
  '&.cm-focused': { outline: 'none' },
  '.cm-content': { caretColor: 'var(--accent)' },
  '.cm-cursor, .cm-dropCursor': { borderLeftColor: 'var(--accent)', borderLeftWidth: '2px' },
  '.cm-selectionBackground': { background: 'var(--editor-selection) !important' },
  '&.cm-focused > .cm-scroller > .cm-selectionLayer .cm-selectionBackground': {
    background: 'var(--editor-selection) !important',
  },
  '.cm-activeLine': { backgroundColor: 'transparent' },
  // 行號欄是桌面編輯器的東西；這裡是筆記，不是 IDE。
  '.cm-gutters': { display: 'none' },
});

/** 關掉 WebView 的原生輸入輔助：拼字紅線／自動大小寫在 Markdown 裡只會礙眼。 */
const nativeInputAttributes = EditorView.contentAttributes.of({
  spellcheck: 'false',
  autocorrect: 'off',
  autocapitalize: 'off',
});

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
      // AI 編輯提案的文件內 inline diff（紅刪綠增＋逐段採用/捨棄）；平時 hunks 空集合零成本。
      inlineDiffExtension,
      themeCompartment.of(themeFor(isDark())),
      // 放在主題 compartment 之後：較晚的 extension 優先，才能蓋掉 oneDark 的選取色。
      nativeFeelTheme,
      nativeInputAttributes,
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
      // 規劃（比對、重疊／重複整份新增防線）抽到 core/editPlan 單測；這裡只負責 dispatch。
      const { accepted, failed } = planEdits(doc, blocks);
      if (accepted.length === 0) return { applied: 0, failed };

      // 座標都以原文件為準，一次 dispatch 由 ChangeSet 自己處理位移（不是逐段 setDoc）。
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
