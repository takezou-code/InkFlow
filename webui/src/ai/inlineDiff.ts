import { Decoration, DecorationSet, EditorView, WidgetType } from '@codemirror/view';
import { StateEffect, StateField, type Range, type Text } from '@codemirror/state';
import { planEdits, type EditBlock } from '../core/editPlan';

/**
 * 文件內 inline diff：把 AI 的 SEARCH/REPLACE 提案攤在 CodeMirror 上——
 * SEARCH 段紅底刪除線，REPLACE 內容以綠底區塊接在後面，附「採用／捨棄」逐段按鈕。
 *
 * 為什麼不直接套用：使用者要先看清楚會改哪裡（同 GitHub PR 的逐段 review）。
 * 座標以「規劃當下」的文件為準，之後的編輯由 StateField 用 `tr.changes.mapPos`
 * 映射，使用者邊審邊打字不會讓裝飾跑位。
 */

/** 一個待決的編輯段（= 一個 SEARCH/REPLACE 區塊規劃後的結果）。 */
export interface PendingHunk {
  id: number;
  from: number;
  to: number;
  insert: string;
}

/**
 * 把 [from, to) 切成不跨行的區間：CM6 的 mark decoration 不得跨行。
 * `lineEndOf(pos)` 回傳 pos 所在行的結尾（含行尾、不含換行字元）。
 * 純函式方便單測；空白行不產生區間，換行字元本身不上色。
 */
export function lineSpans(
  from: number,
  to: number,
  lineEndOf: (pos: number) => number
): Array<[number, number]> {
  const spans: Array<[number, number]> = [];
  let pos = from;
  while (pos < to) {
    const end = Math.min(lineEndOf(pos), to);
    if (end > pos) spans.push([pos, end]);
    pos = end + 1; // 跳過換行字元本身
  }
  return spans;
}

class DiffInsertWidget extends WidgetType {
  constructor(
    readonly insert: string,
    readonly id: number,
    readonly onAccept: () => void,
    readonly onReject: () => void
  ) {
    super();
  }

  override eq(other: DiffInsertWidget): boolean {
    return (
      other.insert === this.insert &&
      other.id === this.id &&
      other.onAccept === this.onAccept &&
      other.onReject === this.onReject
    );
  }

  toDOM(): HTMLElement {
    const wrap = document.createElement('div');
    wrap.className = 'cm-ai-diff-add';
    const body = document.createElement('div');
    body.className = 'cm-ai-diff-add-body';
    body.textContent = this.insert;
    const bar = document.createElement('div');
    bar.className = 'cm-ai-diff-bar';
    const ok = document.createElement('button');
    ok.type = 'button';
    ok.className = 'cm-ai-diff-btn ok';
    ok.textContent = '採用';
    ok.addEventListener('click', (e) => {
      e.preventDefault();
      e.stopPropagation();
      this.onAccept();
    });
    const no = document.createElement('button');
    no.type = 'button';
    no.className = 'cm-ai-diff-btn no';
    no.textContent = '捨棄';
    no.addEventListener('click', (e) => {
      e.preventDefault();
      e.stopPropagation();
      this.onReject();
    });
    bar.append(ok, no);
    wrap.append(body, bar);
    return wrap;
  }

  // 按鈕的 click 要走 DOM，不被 CodeMirror 攔去處理編輯。
  override ignoreEvent(): boolean {
    return true;
  }
}

const delMark = Decoration.mark({ class: 'cm-ai-diff-del' });

const setEdits = StateEffect.define<PendingHunk[] | null>();
const resolveEffect = StateEffect.define<number>();

interface InlineDiffState {
  hunks: PendingHunk[];
  deco: DecorationSet;
}

/** 掛進 EditorState 的欄位：唯一真相是 hunks，裝飾永遠由 hunks 現算。 */
const inlineDiffField = StateField.define<InlineDiffState>({
  create: () => ({ hunks: [], deco: Decoration.none }),
  update(value, tr) {
    let hunks = value.hunks;
    let dirty = false;
    for (const e of tr.effects) {
      if (e.is(setEdits)) {
        hunks = e.value ?? [];
        dirty = true;
      } else if (e.is(resolveEffect)) {
        hunks = hunks.filter((h) => h.id !== e.value);
        dirty = true;
      }
    }
    if (tr.docChanged) {
      // 逐段「採用」會在同一個 transaction 裡又改文件又移除 hunk：
      // 剩下的 hunks 座標是舊文件的，全部用 changes 映射到新文件。
      hunks = hunks.map((h) => ({
        ...h,
        from: tr.changes.mapPos(h.from),
        to: tr.changes.mapPos(h.to, -1),
      }));
      dirty = true;
    }
    if (!dirty) return value;
    return { hunks, deco: buildDeco(hunks, tr.state.doc, callbacksFor(tr)) };
  },
});

/**
 * 逐段決策的回呼不進 StateField（欄位只放資料）：handle 建立時把
 *「id → 採用／捨棄」的對照掛在模組層，buildDeco 取用。
 */
let activeHandle: {
  callbacks: Map<number, { accept: () => void; reject: () => void }>;
} | null = null;

function callbacksFor(_tr: unknown): Map<
  number,
  { accept: () => void; reject: () => void }
> {
  return activeHandle?.callbacks ?? new Map();
}

function buildDeco(
  hunks: PendingHunk[],
  doc: Text,
  callbacks: Map<number, { accept: () => void; reject: () => void }>
): DecorationSet {
  const ranges: Array<Range<Decoration>> = [];
  for (const h of hunks) {
    if (h.to > h.from) {
      for (const [from, to] of lineSpans(h.from, h.to, (pos) => doc.lineAt(pos).to)) {
        ranges.push(delMark.range(from, to));
      }
    }
    if (h.insert.length > 0) {
      const cb = callbacks.get(h.id);
      ranges.push(
        Decoration.widget({
          widget: new DiffInsertWidget(
            h.insert,
            h.id,
            cb?.accept ?? (() => {}),
            cb?.reject ?? (() => {})
          ),
          block: true,
          side: 1,
        }).range(h.to)
      );
    }
  }
  return ranges.length > 0 ? Decoration.set(ranges, true) : Decoration.none;
}

export interface InlineDiffHandle {
  /** 規劃並掛上裝飾；回傳可套用段數與失敗數（0 段＝沒有進入預覽）。 */
  show(blocks: EditBlock[]): { planned: number; failed: number };
  /** 是否正在預覽。 */
  isActive(): boolean;
  /** 剩餘未決段數。 */
  pending(): number;
  /** 依序跳到下一處（循環）；回傳 1-based 位置，0＝沒有待決段。 */
  next(): number;
  /** 套用全部剩餘段；回傳累計已套用數。 */
  acceptAll(): number;
  /** 拆掉裝飾、結束預覽（不動文件）。 */
  discard(): void;
}

export function createInlineDiff(
  view: EditorView,
  onSettled: (applied: number, total: number, failedJson: string) => void
): InlineDiffHandle {
  const callbacks = new Map<number, { accept: () => void; reject: () => void }>();
  activeHandle = { callbacks };
  let total = 0;
  let applied = 0;
  let failedJson = '[]';
  let settled = true;
  /** 「下一處」的游標（對 hunks 取模，逐段採用後自動落到還存在的段）。 */
  let navCursor = 0;

  const settle = (): void => {
    if (settled) return;
    settled = true;
    onSettled(applied, total, failedJson);
  };

  const state = (): InlineDiffState =>
    view.state.field(inlineDiffField, false) ?? { hunks: [], deco: Decoration.none };

  const acceptHunk = (id: number): void => {
    const h = state().hunks.find((x) => x.id === id);
    if (!h) return;
    applied += 1;
    view.dispatch({
      changes: { from: h.from, to: h.to, insert: h.insert },
      effects: resolveEffect.of(id),
      scrollIntoView: true,
    });
    if (state().hunks.length === 0) settle();
  };

  const rejectHunk = (id: number): void => {
    if (!state().hunks.some((x) => x.id === id)) return;
    view.dispatch({ effects: resolveEffect.of(id) });
    if (state().hunks.length === 0) settle();
  };

  return {
    show(blocks: EditBlock[]): { planned: number; failed: number } {
      const doc = view.state.doc.toString();
      const { accepted, failed } = planEdits(doc, blocks);
      failedJson = JSON.stringify(failed);
      // 同一時間只有一份提案在審：重進預覽先清掉舊的（重編 id，回呼跟著重掛）。
      let nextId = 1;
      const hunks: PendingHunk[] = accepted.map((c) => ({
        id: nextId++,
        from: c.from,
        to: c.to,
        insert: c.insert,
      }));
      callbacks.clear();
      for (const h of hunks) {
        callbacks.set(h.id, {
          accept: () => acceptHunk(h.id),
          reject: () => rejectHunk(h.id),
        });
      }
      total = hunks.length;
      applied = 0;
      settled = hunks.length === 0;
      // 不自動跳轉：提案是突然出現的，硬把畫面拉到第一個 diff 會打斷閱讀
      // （實機回報「Diff 自動跳轉」）。留在使用者的位置，要跳由審閱列自己做。
      navCursor = 0;
      view.dispatch({ effects: setEdits.of(hunks) });
      return { planned: hunks.length, failed: failed.length };
    },
    isActive: () => state().hunks.length > 0,
    pending: () => state().hunks.length,
    next(): number {
      const hunks = state().hunks;
      if (hunks.length === 0) return 0;
      const i = navCursor % hunks.length;
      navCursor = (i + 1) % hunks.length;
      const h = hunks[i];
      view.dispatch({
        selection: { anchor: h.from },
        effects: EditorView.scrollIntoView(h.from, { y: 'center' }),
      });
      return i + 1;
    },
    acceptAll(): number {
      const hunks = state().hunks;
      if (hunks.length > 0) {
        applied += hunks.length;
        view.dispatch({
          changes: hunks.map((h) => ({ from: h.from, to: h.to, insert: h.insert })),
          effects: setEdits.of(null),
          selection: { anchor: Math.max(0, hunks[0].from) },
          scrollIntoView: true,
        });
      }
      settle();
      return applied;
    },
    discard(): void {
      if (state().hunks.length > 0) {
        view.dispatch({ effects: setEdits.of(null) });
      }
      settle();
    },
  };
}

/** 給 editorPane 掛進 EditorState.extensions。 */
export const inlineDiffExtension = inlineDiffField;
