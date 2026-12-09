/**
 * SEARCH/REPLACE 區塊的顯示端處理（無 DOM，vitest 直接覆蓋）。
 *
 * 對話模式的 AI 可能「說明＋區塊」混著回。區塊本身由原生提案卡逐段呈現，
 * 逐字稿裡只保留說明文字，不然整段 SEARCH/REPLACE 會洗版。
 */

/** 去掉所有 SEARCH/REPLACE 區塊，回傳剩下的說明文字（壓掉連續空行、去頭尾空白）。 */
export function stripEditBlocks(text: string): string {
  return text
    .replace(/<<<<<<< SEARCH[\s\S]*?>>>>>>> REPLACE/g, '')
    .replace(/\n{3,}/g, '\n\n')
    .trim();
}

/** 這段回覆裡有沒有可套用的區塊（決定要不要顯示「編輯提案」樣式）。 */
export function hasEditBlocks(text: string): boolean {
  return /<<<<<<< SEARCH[\s\S]*?>>>>>>> REPLACE/.test(text);
}
