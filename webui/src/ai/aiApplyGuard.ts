/**
 * 「撤回這次 AI 套用」的守衛（無 DOM，vitest 直接覆蓋）。
 *
 * 為什麼不能直接 `editor.undo()`：
 * CodeMirror 的 undo 只還原「最後一個 transaction」。使用者套用 AI 編輯後若又打了字，
 * 無條件 undo 會吃掉使用者剛打的內容。這裡用文件變更序號確認「AI 套用仍是最後一次變更」，
 * 才允許撤回。
 */
export class AiApplyGuard {
  private seq = 0;
  private appliedSeq: number | null = null;

  /** 文件有任何變更（使用者打字、AI 套用、撤回、整份覆寫）都要呼叫。 */
  changed(): void {
    this.seq += 1;
  }

  /** AI 套用完成後呼叫；序號必須是這次套用造成的變更**之後**的值。 */
  markApplied(): void {
    this.appliedSeq = this.seq;
  }

  /** 只有「AI 套用是最後一次文件變更」才可撤回。 */
  canUndo(): boolean {
    return this.appliedSeq !== null && this.appliedSeq === this.seq;
  }

  /** 撤回後（或放棄撤回）清掉標記，避免同一筆被重複撤回。 */
  clearApplied(): void {
    this.appliedSeq = null;
  }
}
