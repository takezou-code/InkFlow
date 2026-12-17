import { describe, expect, it } from 'vitest';
import { planEdits } from '../src/core/editPlan';

describe('planEdits：整份新增（search 留空）', () => {
  it('空文件只接受一個整份新增；重複的 5 份草稿只套第一份', () => {
    const blocks = Array.from({ length: 5 }, (_, i) => ({
      search: '',
      replace: `# 練習題\n版本 ${i + 1}`,
    }));
    const plan = planEdits('', blocks);
    expect(plan.accepted).toHaveLength(1);
    expect(plan.accepted[0].insert).toBe('# 練習題\n版本 1');
    expect(plan.failed).toHaveLength(4);
    expect(plan.failed[0].reason).toContain('整份新增只能有一處');
  });

  it('非空文件拒絕整份新增', () => {
    const plan = planEdits('原本的內容', [{ search: '', replace: '# 新內容' }]);
    expect(plan.accepted).toHaveLength(0);
    expect(plan.failed[0].reason).toContain('空文件才能');
  });
});

describe('planEdits：一般搜尋取代', () => {
  it('命中一次就規劃成變更，依位置排序', () => {
    const doc = '第一段\n\n第二段\n\n第三段';
    const plan = planEdits(doc, [
      { search: '第三段', replace: '第三段改' },
      { search: '第一段', replace: '第一段改' },
    ]);
    expect(plan.failed).toEqual([]);
    expect(plan.accepted).toHaveLength(2);
    expect(plan.accepted[0]).toMatchObject({ insert: '第一段改' });
    expect(plan.accepted[1]).toMatchObject({ insert: '第三段改' });
    expect(plan.accepted[0].from).toBeLessThan(plan.accepted[1].from);
  });

  it('重疊的兩段只收第一段', () => {
    const doc = '甲乙丙丁戊';
    const plan = planEdits(doc, [
      { search: '甲乙丙', replace: 'A' },
      { search: '乙丙丁', replace: 'B' },
    ]);
    expect(plan.accepted).toHaveLength(1);
    expect(plan.accepted[0].insert).toBe('A');
    expect(plan.failed[0].reason).toContain('重疊');
  });

  it('同一段出現多次或找不到就回報失敗', () => {
    const plan = planEdits('甲甲', [
      { search: '甲', replace: '乙' },
      { search: '不存在', replace: '乙' },
    ]);
    expect(plan.accepted).toHaveLength(0);
    expect(plan.failed.map((f) => f.reason).join('；')).toContain('出現多次');
    expect(plan.failed.map((f) => f.reason).join('；')).toContain('找不到原文');
  });
});
