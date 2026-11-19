export type LineOp =
  | { op: 'replace'; line: number; text: string }
  | { op: 'insert_before'; line: number; text: string }
  | { op: 'insert_after'; line: number; text: string }
  | { op: 'delete'; line: number };

export interface ApplyReport {
  applied: number;
  refused: { op: LineOp; reason: string }[];
}

/**
 * 依輸入順序逐個套用 LineOp。行號 1-based，對應 `src.split('\n')`。
 *
 * 規則（plan.md §2.1）：
 * - replace / delete 的 line 不存在 → refused（不 throw）
 * - insert_before(line=N) 夾在第 N 行之前；line = lines.length + 1 表示附加到文末
 * - insert_after(line=N) 夾在第 N 行之後；line = 0 表示插在最前面，line = lines.length 附加到文末
 * - ops 依輸入順序逐個套用，後者看的是前一個之後的文件（串行語義）
 * - 被拒絕的 op 不套用，但不中斷其餘 ops
 * - op.text 可含換行 → 拆成多行插入
 */
export function applyLineOps(
  src: string,
  ops: LineOp[],
): { doc: string; report: ApplyReport } {
  const lines = src.split('\n');
  const report: ApplyReport = { applied: 0, refused: [] };

  const refuse = (op: LineOp, reason: string) => {
    report.refused.push({ op, reason });
  };

  for (const op of ops) {
    switch (op.op) {
      case 'replace': {
        if (op.line < 1 || op.line > lines.length) {
          refuse(op, `replace: 行 ${op.line} 不存在（文件共 ${lines.length} 行）`);
          break;
        }
        lines[op.line - 1] = op.text;
        report.applied++;
        break;
      }
      case 'delete': {
        if (op.line < 1 || op.line > lines.length) {
          refuse(op, `delete: 行 ${op.line} 不存在（文件共 ${lines.length} 行）`);
          break;
        }
        lines.splice(op.line - 1, 1);
        report.applied++;
        break;
      }
      case 'insert_before': {
        if (op.line < 1 || op.line > lines.length + 1) {
          refuse(op, `insert_before: 行 ${op.line} 超出範圍 1..${lines.length + 1}`);
          break;
        }
        const insertLines = op.text.split('\n');
        lines.splice(op.line - 1, 0, ...insertLines);
        report.applied++;
        break;
      }
      case 'insert_after': {
        if (op.line < 0 || op.line > lines.length) {
          refuse(op, `insert_after: 行 ${op.line} 超出範圍 0..${lines.length}`);
          break;
        }
        const insertLines = op.text.split('\n');
        lines.splice(op.line, 0, ...insertLines);
        report.applied++;
        break;
      }
    }
  }

  return { doc: lines.join('\n'), report };
}
