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

export function applyForcedTheme(search: string = window.location.search): ForcedTheme | null {
  const forced = forcedTheme(search);
  if (forced) {
    document.documentElement.dataset.theme = forced;
  }
  return forced;
}
