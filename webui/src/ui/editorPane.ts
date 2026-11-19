import { basicSetup } from 'codemirror';
import { EditorView, placeholder } from '@codemirror/view';
import { Compartment, EditorState } from '@codemirror/state';
import { oneDark } from '@codemirror/theme-one-dark';

export interface EditorPane {
  readonly view: EditorView;
  getDoc(): string;
  setDoc(markdown: string): void;
  /** 註冊文件變更回呼；輸入後由 main 統一 debounce */
  onDocChange(cb: (doc: string) => void): void;
  focus(): void;
}

const darkQuery = () => window.matchMedia('(prefers-color-scheme: dark)');

/**
 * CM6 編輯區：basicSetup（含 lineNumbers、history 綁 Mod-z/Mod-y、search keymap）
 * ＋ prose placeholder。
 * 主題跟隨 prefers-color-scheme：深色用 @codemirror/theme-one-dark，亮色用預設。
 * 系統主題切換時動態 reconfigure（Compartment）。
 */
export function createEditorPane(parent: HTMLElement): EditorPane {
  const listeners: ((doc: string) => void)[] = [];
  const themeCompartment = new Compartment();

  const themeFor = (dark: boolean) => (dark ? oneDark : []);

  const state = EditorState.create({
    doc: '',
    extensions: [
      basicSetup,
      themeCompartment.of(themeFor(darkQuery().matches)),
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

  // 系統深淺色切換 → 重配主題
  darkQuery().addEventListener('change', (e) => {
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
    onDocChange(cb: (doc: string) => void) {
      listeners.push(cb);
    },
    focus() {
      view.focus();
    },
  };
}
