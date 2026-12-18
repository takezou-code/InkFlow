/**
 * AI 逐字稿頁的強制主題（與 `src/ui/themeOverride.ts`、`src/pdf/themeOverridePdf.ts`
 * 同邏輯，**刻意各自一份**）。
 *
 * 為什麼不 import 共用：webui 有多個 HTML entry，Rollup 會把被兩個 entry 同時引用的模組
 * 抽成獨立 chunk；`vite-plugin-singlefile` 只 inline entry，不會 inline 那個 chunk，
 * 於是 HTML 裡留下 `import './themeOverride-xxxx.js'`。Android 用 `file://` 打開時
 * 模組 import 被 CORS 擋掉，整份 JS 不執行 → 畫面只剩 CSS、永遠「載入中」。
 */
export type ForcedTheme = 'light' | 'dark';

export function forcedThemeAi(search: string = window.location.search): ForcedTheme | null {
  const t = new URLSearchParams(search).get('theme');
  return t === 'dark' || t === 'light' ? t : null;
}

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

export function applyForcedThemeAi(search: string = window.location.search): ForcedTheme | null {
  const forced = forcedThemeAi(search);
  if (forced) {
    document.documentElement.dataset.theme = forced;
  }
  applyTokens(search);
  return forced;
}
