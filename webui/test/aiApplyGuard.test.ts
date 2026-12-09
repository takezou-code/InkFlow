import { describe, expect, it } from 'vitest';
import { AiApplyGuard } from '../src/ai/aiApplyGuard';

describe('AiApplyGuard（撤回守衛：AI 套用必須仍是最後一次變更）', () => {
  it('還沒套用過不能撤回', () => {
    const guard = new AiApplyGuard();
    guard.changed();
    expect(guard.canUndo()).toBe(false);
  });

  it('套用後可以撤回', () => {
    const guard = new AiApplyGuard();
    guard.changed(); // AI 套用造成的變更
    guard.markApplied();
    expect(guard.canUndo()).toBe(true);
  });

  it('套用後使用者又打字 → 不可撤回', () => {
    const guard = new AiApplyGuard();
    guard.changed();
    guard.markApplied();
    guard.changed(); // 使用者的後續編輯
    expect(guard.canUndo()).toBe(false);
  });

  it('清掉標記後不能重複撤回', () => {
    const guard = new AiApplyGuard();
    guard.changed();
    guard.markApplied();
    guard.clearApplied();
    expect(guard.canUndo()).toBe(false);
  });

  it('撤回本身也是一次文件變更，不會讓舊標記復活', () => {
    const guard = new AiApplyGuard();
    guard.changed();
    guard.markApplied();
    guard.clearApplied();
    guard.changed(); // undo 造成的變更
    expect(guard.canUndo()).toBe(false);
  });

  it('第二次套用取代第一次的標記', () => {
    const guard = new AiApplyGuard();
    guard.changed();
    guard.markApplied();
    guard.changed();
    guard.markApplied();
    expect(guard.canUndo()).toBe(true);
    guard.changed();
    expect(guard.canUndo()).toBe(false);
  });
});
