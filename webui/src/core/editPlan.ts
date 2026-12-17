import { resolveSearch } from './editMatch';

export interface EditBlock {
  search: string;
  replace: string;
}

export interface PlannedChange {
  from: number;
  to: number;
  insert: string;
}

export interface EditApplyResult {
  applied: number;
  failed: Array<{ search: string; reason: string }>;
}

export interface EditPlan {
  /** 已驗證、排序好的變更（座標以原文件為準）。 */
  accepted: PlannedChange[];
  failed: Array<{ search: string; reason: string }>;
}

/**
 * 把一批 SEARCH/REPLACE 區塊對原文件規劃成可套用的變更。
 *
 * 規則與 `FlowEditBlocks.resolveMatch` 同一套（exact → normalized → fuzzy），
 * 每段都要求唯一命中；重疊與重複的整份新增一律擋下。
 *
 * 「整份新增」（search 留空）只允許一次：模型實測會把同一份空文件草稿
 * 分多輪反覆提出，舊版會把每個區塊都當成合法的新增 → 同一份文件被插入 5 次。
 * 這裡是最後一道機械防線：不管上游給幾個，最多只接受一個。
 */
export function planEdits(doc: string, blocks: EditBlock[]): EditPlan {
  const failed: Array<{ search: string; reason: string }> = [];
  const accepted: PlannedChange[] = [];
  let wholeDocPlanned = false;

  for (const block of blocks) {
    const search = String(block.search ?? '');
    const replace = String(block.replace ?? '');
    if (search === '') {
      if (doc.trim() !== '') {
        failed.push({ search, reason: '空文件才能用空白 SEARCH 整份新增' });
        continue;
      }
      if (wholeDocPlanned) {
        failed.push({ search, reason: '整份新增只能有一處（已略過重複的整份新增）' });
        continue;
      }
      wholeDocPlanned = true;
      accepted.push({ from: 0, to: doc.length, insert: replace });
      continue;
    }
    // 三層比對（exact → normalized → fuzzy）：笨模型的 SEARCH 常差一兩個字，
    // 精確比對等於大部分提案作廢。命中位置由 resolveSearch 決定，一律要求唯一。
    const match = resolveSearch(doc, search);
    if (match.kind === 'missing') {
      failed.push({ search, reason: '找不到原文（含近似比對）' });
      continue;
    }
    if (match.kind === 'ambiguous') {
      failed.push({ search, reason: '原文出現多次或比對不明確' });
      continue;
    }
    const overlaps = accepted.some((c) => match.from < c.to && match.to > c.from);
    if (overlaps) {
      failed.push({ search, reason: '與另一段編輯重疊' });
      continue;
    }
    accepted.push({ from: match.from, to: match.to, insert: replace });
  }

  // CodeMirror 的多段 change 必須依 from 由小到大。
  accepted.sort((a, b) => a.from - b.from);
  return { accepted, failed };
}
