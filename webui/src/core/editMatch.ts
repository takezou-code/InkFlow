/**
 * AI 編輯的搜尋比對（純邏輯，無 DOM，vitest 直接覆蓋）。
 *
 * 三層，一層比一層寬鬆；每層都要求「唯一」才放行：
 * 1. exact：文件裡原樣出現一次。
 * 2. normalized：NFKC＋摺疊所有空白後出現一次（救「多空行／全半形／行尾空白」）。
 * 3. fuzzy：以行為窗格的 bigram 相似度，救笨模型「SEARCH 沒逐字複製」
 *    （自行加了 `- `、把「這裡」寫成「此處」之類）。要過門檻＋明顯贏過第二名才命中。
 *
 * 為什麼要做模糊：實測 8B 本地模型（lfm2.5-8b）在 `edit-add` 這種任務上
 * 幾乎必會把 SEARCH 改一兩個字；精確比對等於大部分提案直接作廢。
 * 改錯段的風險由「逐段 diff 卡＋可撤回」吸收，不在比對端假裝嚴格。
 */

export type EditMatchTier = 'exact' | 'normalized' | 'fuzzy';

export type EditMatch =
  | { kind: 'match'; tier: EditMatchTier; from: number; to: number }
  | { kind: 'missing' }
  | { kind: 'ambiguous' };

const MIN_FUZZY_CHARS = 6;
const MAX_FUZZY_LINES = 20;
const FUZZY_THRESHOLD = 0.72;
const FUZZY_MARGIN = 0.05;
const MAX_FUZZY_DOC_CHARS = 200_000;

export function resolveSearch(doc: string, search: string): EditMatch {
  if (!search) return { kind: 'missing' };
  const at = doc.indexOf(search);
  if (at >= 0) {
    if (doc.indexOf(search, at + search.length) >= 0) return { kind: 'ambiguous' };
    return { kind: 'match', tier: 'exact', from: at, to: at + search.length };
  }
  const norm = normalizedContains(doc, search);
  if (norm) return norm;
  return fuzzyFind(doc, search);
}

/** NFKC＋摺疊所有空白（含換行）成單一空格；回傳壓縮後文字與每個字元在原文的位移。 */
function normalizedWithMap(s: string): { text: string; map: number[] } {
  const nfkc = s.normalize('NFKC');
  const out: string[] = [];
  const map: number[] = [];
  let pendingSpace = true; // 順便去掉頭部空白
  for (let i = 0; i < nfkc.length; i++) {
    const ch = nfkc[i];
    if (/\s/.test(ch)) {
      if (pendingSpace) continue;
      out.push(' ');
      map.push(i);
      pendingSpace = true;
      continue;
    }
    out.push(ch);
    map.push(i);
    pendingSpace = false;
  }
  while (out.length > 0 && out[out.length - 1] === ' ') {
    out.pop();
    map.pop();
  }
  return { text: out.join(''), map };
}

function normalizedText(s: string): string {
  return normalizedWithMap(s).text;
}

function normalizedContains(doc: string, search: string): EditMatch | null {
  const { text, map } = normalizedWithMap(doc);
  const q = normalizedText(search);
  if (!q) return { kind: 'missing' };
  const hits: number[] = [];
  let from = 0;
  for (;;) {
    const at = text.indexOf(q, from);
    if (at < 0) break;
    hits.push(at);
    from = at + q.length;
  }
  if (hits.length === 0) return null;
  if (hits.length > 1) return { kind: 'ambiguous' };
  const at = hits[0];
  return {
    kind: 'match',
    tier: 'normalized',
    from: map[at],
    to: map[at + q.length - 1] + 1,
  };
}

interface DocLine {
  text: string;
  from: number;
  to: number;
}

function docLines(doc: string): DocLine[] {
  const lines: DocLine[] = [];
  let start = 0;
  for (let i = 0; i <= doc.length; i++) {
    if (i === doc.length || doc[i] === '\n') {
      lines.push({ text: doc.slice(start, i), from: start, to: i });
      start = i + 1;
    }
  }
  return lines;
}

function squash(s: string): string {
  return normalizedText(s);
}

function bigrams(s: string): Set<string> {
  const set = new Set<string>();
  for (let i = 0; i < s.length - 1; i++) set.add(s.slice(i, i + 2));
  if (s.length === 1) set.add(s);
  return set;
}

/** Dice 係數：2|A∩B| / (|A|+|B|)；兩邊都空回 0（不把「都空行」當相似）。 */
function dice(a: Set<string>, b: Set<string>): number {
  if (a.size === 0 || b.size === 0) return 0;
  let inter = 0;
  for (const g of a) if (b.has(g)) inter++;
  return (2 * inter) / (a.size + b.size);
}

function fuzzyFind(doc: string, search: string): EditMatch {
  const qLines = search
    .replace(/\r\n/g, '\n')
    .split('\n')
    .map((l) => l.trim());
  while (qLines.length > 0 && qLines[0] === '') qLines.shift();
  while (qLines.length > 0 && qLines[qLines.length - 1] === '') qLines.pop();
  if (qLines.length === 0) return { kind: 'missing' };
  if (qLines.join('').length < MIN_FUZZY_CHARS) return { kind: 'missing' };
  if (qLines.length > MAX_FUZZY_LINES) return { kind: 'missing' };
  if (doc.length > MAX_FUZZY_DOC_CHARS) return { kind: 'missing' };

  const lines = docLines(doc);
  const lineSets = lines.map((l) => bigrams(squash(l.text)));
  // 以「整段窗格的 bigram 聯集」對「整段 search」算 Dice。
  // 不能逐行平均：SEARCH 裡的空行會讓該行拿 0 分，把整體拖到門檻下。
  const qSet = bigrams(squash(qLines.join('\n')));
  const L = qLines.length;
  let best = -1;
  let second = -1;
  let bestIdx = -1;
  for (let i = 0; i + L <= lines.length; i++) {
    const windowSet = new Set<string>();
    for (let k = 0; k < L; k++) {
      for (const g of lineSets[i + k]) windowSet.add(g);
    }
    const score = dice(qSet, windowSet);
    if (score > best) {
      second = best;
      best = score;
      bestIdx = i;
    } else if (score > second) {
      second = score;
    }
  }
  if (bestIdx < 0 || best < FUZZY_THRESHOLD) return { kind: 'missing' };
  if (best - second < FUZZY_MARGIN) return { kind: 'ambiguous' };
  return {
    kind: 'match',
    tier: 'fuzzy',
    from: lines[bestIdx].from,
    to: lines[bestIdx + L - 1].to,
  };
}
