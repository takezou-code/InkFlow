/**
 * PDF 頁強制主題（與 src/ui/themeOverride.ts 同邏輯，刻意各自一份以避免多入口共用 chunk）。
 * 見 src/pdf/touchContractPdf.ts 的說明：viteSingleFile 多入口共用 module 會留外部引用。
 */
export type ForcedTheme = 'light' | 'dark';

/** 殼層注入的設計 token；與 src/ui/themeOverride.ts 同邏輯（多入口刻意各自一份）。 */
function applyTokens(search: string): void {
  const raw = new URLSearchParams(search).get('tokens');
  if (!raw) return;
  const root = document.documentElement;
  for (const pair of raw.split(';')) {
    const eq = pair.indexOf('=');
    if (eq <= 0) continue;
    const name = pair.slice(0, eq).trim();
    const value = pair.slice(eq + 1).trim();
    if (name.startsWith('--') && value) root.style.setProperty(name, value);
  }
}

export function applyForcedTheme(search: string = window.location.search): ForcedTheme | null {
  const t = new URLSearchParams(search).get('theme');
  const forced = t === 'dark' || t === 'light' ? t : null;
  if (forced) document.documentElement.dataset.theme = forced;
  applyTokens(search);
  return forced;
}
