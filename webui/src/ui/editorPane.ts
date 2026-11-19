import { basicSetup } from 'codemirror';
import { EditorView, placeholder } from '@codemirror/view';
import { EditorState } from '@codemirror/state';

export interface EditorPane {
  readonly view: EditorView;
  getDoc(): string;
  setDoc(markdown: string): void;
  /** 註冊文件變更回呼；輸入後由 main 統一 debounce */
  onDocChange(cb: (doc: string) => void): void;
  focus(): void;
}

/**
 * CM6 編輯區：basicSetup（含 lineNumbers、history 綁 Mod-z/Mod-y、search keymap）
 * ＋ prose placeholder。
 */
export function createEditorPane(parent: HTMLElement): EditorPane {
  const listeners: ((doc: string) => void)[] = [];

  const state = EditorState.create({
    doc: '',
    extensions: [
      basicSetup,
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
