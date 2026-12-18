/**
 * 把原生端塞進 `reasoning` 的純文字拆成可渲染的「過程」條目。
 *
 * 契約（見 RoomProjectCorpus.agentStepLabel）：
 *   ▸ …  工具呼叫
 *   ✓ …  工具結果（成功）
 *   ✗ …  工具結果（失敗）
 *   ⚠ …  警告
 *   其餘  模型思考文字（一段一段的散文）
 *
 * 原生端只送純文字，所以在這裡解析；不碰 DOM，方便單獨測試。
 */

export interface ToolOutcome {
  ok: boolean;
  text: string;
}

export type ActivityEntry =
  | { kind: 'thought'; text: string }
  | { kind: 'tool'; label: string; outcome: ToolOutcome | null }
  | { kind: 'warn'; text: string };

export interface ParsedReasoning {
  entries: ActivityEntry[];
  /** 工具呼叫次數（含只有結果、沒有呼叫行的孤兒結果）。 */
  toolCount: number;
  /** 最後一個工具呼叫還沒有結果：agent 正在等它。 */
  running: boolean;
}

/** 解析 reasoning 純文字。刻意容忍空行、縮排與多行結果。 */
export function parseReasoning(text: string): ParsedReasoning {
  const entries: ActivityEntry[] = [];
  let thought: string[] = [];

  const flushThought = (): void => {
    // 思考段首尾的空行只是排版，不要留成空白段落。
    while (thought.length && !thought[0].trim()) thought.shift();
    while (thought.length && !thought[thought.length - 1].trim()) thought.pop();
    if (thought.length) entries.push({ kind: 'thought', text: thought.join('\n') });
    thought = [];
  };

  /** 最近一次工具呼叫：結果行可能被思考段落隔開，仍要掛回它。 */
  const lastTool = (): Extract<ActivityEntry, { kind: 'tool' }> | null => {
    for (let i = entries.length - 1; i >= 0; i--) {
      const e = entries[i];
      if (e.kind === 'tool') return e;
    }
    return null;
  };

  for (const raw of text.split('\n')) {
    const line = raw.trimEnd();
    const trimmed = line.trimStart();
    if (!trimmed) {
      if (thought.length) thought.push('');
      continue;
    }
    if (trimmed.startsWith('▸')) {
      flushThought();
      entries.push({ kind: 'tool', label: trimmed.slice(1).trim(), outcome: null });
    } else if (trimmed.startsWith('✓') || trimmed.startsWith('✗')) {
      flushThought();
      const ok = trimmed.startsWith('✓');
      const body = trimmed.slice(1).trim();
      const tool = lastTool();
      if (!tool) {
        entries.push({ kind: 'tool', label: '', outcome: { ok, text: body } });
      } else if (tool.outcome) {
        // 同一次呼叫可能有多行結果：接在同一張卡片下，不要變成新步驟。
        tool.outcome = {
          ok: tool.outcome.ok && ok,
          text: `${tool.outcome.text}\n${body}`,
        };
      } else {
        tool.outcome = { ok, text: body };
      }
    } else if (trimmed.startsWith('⚠')) {
      flushThought();
      entries.push({ kind: 'warn', text: trimmed.slice(1).trim() });
    } else {
      thought.push(line);
    }
  }
  flushThought();

  const tools = entries.filter((e) => e.kind === 'tool') as Extract<ActivityEntry, { kind: 'tool' }>[];
  return {
    entries,
    toolCount: tools.length,
    running: tools.length > 0 && tools[tools.length - 1].outcome === null,
  };
}

export type ToolIcon = 'search' | 'read' | 'list' | 'edit' | 'create' | 'tool';

/** 依中文動作文字挑圖示（原生端標籤是給人看的，沒有機器可讀的 tool 名）。 */
export function toolIcon(label: string): ToolIcon {
  if (/^(搜尋|搜索)/.test(label)) return 'search';
  if (label.includes('清單')) return 'list';
  if (/^(讀取|翻閱)/.test(label)) return 'read';
  if (/^(提出修改|修改|編輯)/.test(label)) return 'edit';
  if (/^(草擬|建立|新增)/.test(label)) return 'create';
  return 'tool';
}
