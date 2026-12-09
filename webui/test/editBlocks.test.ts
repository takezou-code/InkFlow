import { describe, expect, it } from 'vitest';
import { hasEditBlocks, stripEditBlocks } from '../src/ai/editBlocks';

describe('stripEditBlocks（逐字稿只留說明，區塊交給提案卡）', () => {
  it('沒有區塊時原樣保留', () => {
    expect(stripEditBlocks('這份文件在講傅立葉級數。')).toBe('這份文件在講傅立葉級數。');
  });

  it('去掉單一區塊', () => {
    const text = [
      '把第二段改短：',
      '<<<<<<< SEARCH',
      '第二段很長很長',
      '=======',
      '第二段改短了',
      '>>>>>>> REPLACE',
    ].join('\n');
    expect(stripEditBlocks(text)).toBe('把第二段改短：');
  });

  it('多個區塊全部去掉，說明合併', () => {
    const text = [
      '開頭說明',
      '<<<<<<< SEARCH',
      'a',
      '=======',
      'b',
      '>>>>>>> REPLACE',
      '中間說明',
      '<<<<<<< SEARCH',
      'c',
      '=======',
      '',
      '>>>>>>> REPLACE',
      '結尾說明',
    ].join('\n');
    const out = stripEditBlocks(text);
    expect(out).toBe('開頭說明\n\n中間說明\n\n結尾說明');
  });

  it('只刪到第一個 REPLACE，不會吃掉後面的內容', () => {
    const text = [
      '<<<<<<< SEARCH',
      'x',
      '=======',
      'y',
      '>>>>>>> REPLACE',
      '之後的話',
    ].join('\n');
    expect(stripEditBlocks(text)).toBe('之後的話');
  });

  it('不完整（未閉合）的區塊視為普通文字保留', () => {
    const text = '<<<<<<< SEARCH\n還沒寫完';
    expect(stripEditBlocks(text)).toBe('<<<<<<< SEARCH\n還沒寫完');
  });
});

describe('hasEditBlocks', () => {
  it('有完整區塊才回 true', () => {
    expect(hasEditBlocks('<<<<<<< SEARCH\na\n=======\nb\n>>>>>>> REPLACE')).toBe(true);
    expect(hasEditBlocks('<<<<說明')).toBe(false);
    expect(hasEditBlocks('<<<<<<< SEARCH\na')).toBe(false);
  });
});
