/**
 * 原生壳強制主題：URL `?theme=dark|light`。
 * 設定時覆蓋 prefers-color-scheme（Android WebView 不保證跟隨系統深色；
 * JCEF windowed 也會維持白底——Chrome 149/152 的 WebView2/JCEF 行為各自不同）。
 * 未設定時回傳 null，全站仍走 prefers-color-scheme。
 */
export type ForcedTheme = 'light' | 'dark';

export function forcedTheme(search: string = window.location.search): ForcedTheme | null {
  const t = new URLSearchParams(search).get('theme');
  return t === 'dark' || t === 'light' ? t : null;
}

/**
 * 殼層注入的設計 token（`?tokens=--bg=#...;--fg=#...`）。
 *
 * 值由 :shared-core 的 InkTokens 從當下的 Material3 ColorScheme 推導，
 * 原生與網頁因此永遠同一套顏色。inline style 優先於 stylesheet 的
 * :root／[data-theme]，所以不必改任何 CSS。
 */
export function applyTokens(search: string = window.location.search): void {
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
  const forced = forcedTheme(search);
  if (forced) {
    document.documentElement.dataset.theme = forced;
  }
  applyTokens(search);
  return forced;
}
