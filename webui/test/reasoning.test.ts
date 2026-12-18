import { describe, expect, it } from 'vitest';
import { parseReasoning, toolIcon } from '../src/ai/reasoning';

describe('parseReasoning（逐字稿過程列）', () => {
  it('純思考文字合併成一段，保留換行', () => {
    const p = parseReasoning('先看文件。\n再找講義。');
    expect(p.entries).toEqual([{ kind: 'thought', text: '先看文件。\n再找講義。' }]);
    expect(p.toolCount).toBe(0);
    expect(p.running).toBe(false);
  });

  it('工具呼叫配對成功結果', () => {
    const p = parseReasoning('▸ 搜尋「電容」\n✓ 找到 3 段');
    expect(p.entries).toEqual([
      { kind: 'tool', label: '搜尋「電容」', outcome: { ok: true, text: '找到 3 段' } },
    ]);
    expect(p.toolCount).toBe(1);
    expect(p.running).toBe(false);
  });

  it('失敗結果標成不 ok', () => {
    const p = parseReasoning('▸ 讀取來源 #12（第 0 段起）\n✗ 來源不存在');
    const tool = p.entries[0];
    expect(tool.kind).toBe('tool');
    if (tool.kind === 'tool') expect(tool.outcome).toEqual({ ok: false, text: '來源不存在' });
  });

  it('還沒有結果時 running 為 true', () => {
    const p = parseReasoning('▸ 提出修改（2 處）');
    expect(p.running).toBe(true);
  });

  it('中間夾著思考文字，結果仍歸屬最近一次呼叫', () => {
    const p = parseReasoning('▸ 搜尋「a」\n想想還有沒有別的。\n✓ 找到 1 段');
    const tools = p.entries.filter((e) => e.kind === 'tool');
    expect(tools).toHaveLength(1);
    if (tools[0].kind === 'tool') expect(tools[0].outcome?.text).toBe('找到 1 段');
    expect(p.entries.map((e) => e.kind)).toEqual(['tool', 'thought']);
  });

  it('同一次呼叫的多行結果接在同一張卡', () => {
    const p = parseReasoning('▸ 讀取\n✓ 第一行\n✓ 第二行');
    const tool = p.entries[0];
    if (tool.kind === 'tool') expect(tool.outcome?.text).toBe('第一行\n第二行');
  });

  it('孤兒結果（沒有呼叫行）也保留，label 為空', () => {
    const p = parseReasoning('✓ 已寫入');
    expect(p.entries).toEqual([
      { kind: 'tool', label: '', outcome: { ok: true, text: '已寫入' } },
    ]);
    expect(p.toolCount).toBe(1);
  });

  it('警告獨立成列', () => {
    const p = parseReasoning('⚠ 上下文過長，已截斷');
    expect(p.entries).toEqual([{ kind: 'warn', text: '上下文過長，已截斷' }]);
  });

  it('空字串沒有任何條目', () => {
    expect(parseReasoning('').entries).toEqual([]);
    expect(parseReasoning('\n\n').entries).toEqual([]);
  });

  it('空白行不會切斷思考段', () => {
    const p = parseReasoning('第一段\n\n第二段');
    expect(p.entries).toEqual([{ kind: 'thought', text: '第一段\n\n第二段' }]);
  });
});

describe('toolIcon（依動作文字挑圖示）', () => {
  it('認得搜尋、讀取、清單、修改、草擬', () => {
    expect(toolIcon('搜尋「電容」')).toBe('search');
    expect(toolIcon('讀取來源 #12（第 0 段起）')).toBe('read');
    expect(toolIcon('查看講義清單')).toBe('list');
    expect(toolIcon('提出修改（2 處）')).toBe('edit');
    expect(toolIcon('草擬新文件《筆記》')).toBe('create');
    expect(toolIcon('使用 project_list')).toBe('tool');
  });
});
