import { describe, expect, it } from 'vitest';
import { resolveSearch } from '../src/core/editMatch';

const DOC = [
  '# 傅立葉級數筆記',
  '',
  '這裡記住兩個值：$\\cos(0) = 1$，而 $\\cos(n\\pi) = (-1)^n$。代進去變成：',
  '',
  '$$b_n = \\frac{1-(-1)^n}{n\\pi}$$',
  '',
  '下次要記得：先確認函數是不是奇函數，可以少算一半的積分。',
].join('\n');

describe('resolveSearch 第一層：exact', () => {
  it('原樣出現一次', () => {
    const m = resolveSearch(DOC, '下次要記得：先確認函數是不是奇函數');
    expect(m).toMatchObject({ kind: 'match', tier: 'exact' });
  });

  it('出現多次 → ambiguous', () => {
    const doc = '甲乙甲';
    expect(resolveSearch(doc, '甲')).toEqual({ kind: 'ambiguous' });
  });
});

describe('resolveSearch 第二層：normalized（NFKC＋空白摺疊）', () => {
  it('多空行／行尾空白照樣命中', () => {
    const doc = '第一行\n\n\n第二行   \n第三行';
    const m = resolveSearch(doc, '第一行\n\n第二行\n第三行');
    expect(m).toMatchObject({ kind: 'match', tier: 'normalized' });
    if (m.kind === 'match') expect(doc.slice(m.from, m.to)).toBe('第一行\n\n\n第二行   \n第三行');
  });

  it('全形／半形差異（NFKC）', () => {
    const doc = '值：ＡＢＣ（全形）';
    const m = resolveSearch(doc, '值:ABC(全形)');
    expect(m).toMatchObject({ kind: 'match', tier: 'normalized' });
  });

  it('正規化後出現多次 → ambiguous', () => {
    const doc = 'a  b\na  b';
    expect(resolveSearch(doc, 'a b')).toEqual({ kind: 'ambiguous' });
  });
});

describe('resolveSearch 第三層：fuzzy（笨模型沒逐字複製）', () => {
  it('自行加了清單符號 → 仍命中同一行', () => {
    const m = resolveSearch(DOC, '- 下次要記得：先確認函數是不是奇函數，可以少算一半的積分。');
    expect(m).toMatchObject({ kind: 'match', tier: 'fuzzy' });
    if (m.kind === 'match') {
      expect(DOC.slice(m.from, m.to)).toBe('下次要記得：先確認函數是不是奇函數，可以少算一半的積分。');
    }
  });

  it('同義改寫一個詞 → 仍命中', () => {
    const m = resolveSearch(DOC, '此處記住兩個值：$\\cos(0) = 1$，而 $\\cos(n\\pi) = (-1)^n$。代進去變成：');
    expect(m).toMatchObject({ kind: 'match', tier: 'fuzzy' });
  });

  it('太短的 search 不做模糊（誤命中風險高）', () => {
    // 5 個字、文件裡沒有原樣字串 → 低於模糊門檻，直接放棄。
    expect(resolveSearch(DOC, '記得兩個值')).toEqual({ kind: 'missing' });
  });

  it('兩個窗格都很像 → ambiguous，不賭運氣', () => {
    const doc = '先把溫度加熱到一百度的步驟很重要\n先把溫度加熱到一百度的步驟很重要吧';
    const m = resolveSearch(doc, '先把溫度加熱到一百度的步驟很重');
    expect(m.kind).toBe('ambiguous');
  });

  it('整份都不像 → missing', () => {
    expect(resolveSearch(DOC, '這是一段完全不存在文件裡的任意文字內容')).toEqual({ kind: 'missing' });
  });
});
