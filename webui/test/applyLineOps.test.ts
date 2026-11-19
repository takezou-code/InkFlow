import { describe, it, expect } from 'vitest';
import { applyLineOps } from '../src/flow/applyLineOps';

describe('applyLineOps', () => {
  it('replace 行 999 不存在 → refused，不 throw', () => {
    const { doc, report } = applyLineOps('a\nb', [{ op: 'replace', line: 999, text: 'x' }]);
    expect(doc).toBe('a\nb');
    expect(report.applied).toBe(0);
    expect(report.refused).toHaveLength(1);
    expect(report.refused[0].reason).toContain('999');
  });

  it('insert_before 夾行：a\\nb 在第 2 行前插 x → a\\nx\\nb', () => {
    const { doc, report } = applyLineOps('a\nb', [{ op: 'insert_before', line: 2, text: 'x' }]);
    expect(doc).toBe('a\nx\nb');
    expect(report.applied).toBe(1);
  });

  it('insert_after 夾行：a\\nb 在第 1 行後插 x → a\\nx\\nb', () => {
    const { doc, report } = applyLineOps('a\nb', [{ op: 'insert_after', line: 1, text: 'x' }]);
    expect(doc).toBe('a\nx\nb');
    expect(report.applied).toBe(1);
  });

  it('insert_before line = 行數+1 → 附加到文末', () => {
    const { doc } = applyLineOps('a\nb', [{ op: 'insert_before', line: 3, text: 'c' }]);
    expect(doc).toBe('a\nb\nc');
  });

  it('insert_after line = 0 → 插在最前面', () => {
    const { doc } = applyLineOps('a\nb', [{ op: 'insert_after', line: 0, text: 'x' }]);
    expect(doc).toBe('x\na\nb');
  });

  it('多行 text 拆行插入', () => {
    const { doc } = applyLineOps('a\nb', [{ op: 'insert_after', line: 1, text: 'x\ny' }]);
    expect(doc).toBe('a\nx\ny\nb');
  });

  it('delete 行', () => {
    const { doc, report } = applyLineOps('a\nb\nc', [{ op: 'delete', line: 2 }]);
    expect(doc).toBe('a\nc');
    expect(report.applied).toBe(1);
  });

  it('replace 直接套用', () => {
    const { doc } = applyLineOps('a\nb\nc', [{ op: 'replace', line: 2, text: 'B' }]);
    expect(doc).toBe('a\nB\nc');
  });

  it('串行語義：後一個 op 看的是前一個之後的文件', () => {
    const { doc, report } = applyLineOps('a\nb', [
      { op: 'replace', line: 1, text: 'X' },
      { op: 'insert_after', line: 1, text: 'Y' },
      { op: 'replace', line: 3, text: 'Z' }, // 此時文件為 X\nY\nb → 第 3 行 = b
    ]);
    expect(doc).toBe('X\nY\nZ');
    expect(report.applied).toBe(3);
  });

  it('被拒絕的 op 不中斷其餘 ops', () => {
    const { doc, report } = applyLineOps('a\nb', [
      { op: 'replace', line: 999, text: 'x' },
      { op: 'replace', line: 1, text: 'ok' },
    ]);
    expect(doc).toBe('ok\nb');
    expect(report.applied).toBe(1);
    expect(report.refused).toHaveLength(1);
  });

  it('delete 不存在的行 → refused，不 throw', () => {
    const { doc, report } = applyLineOps('a', [{ op: 'delete', line: 0 }]);
    expect(doc).toBe('a');
    expect(report.refused).toHaveLength(1);
  });
});
