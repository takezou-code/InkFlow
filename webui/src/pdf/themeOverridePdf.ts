/**
 * PDF 頁強制主題（與 src/ui/themeOverride.ts 同邏輯，刻意各自一份以避免多入口共用 chunk）。
 * 見 src/pdf/touchContractPdf.ts 的說明：viteSingleFile 多入口共用 module 會留外部引用。
 */
export type ForcedTheme = 'light' | 'dark';

export function applyForcedTheme(search: string = window.location.search): ForcedTheme | null {
  const t = new URLSearchParams(search).get('theme');
  const forced = t === 'dark' || t === 'light' ? t : null;
  if (forced) document.documentElement.dataset.theme = forced;
  return forced;
}
