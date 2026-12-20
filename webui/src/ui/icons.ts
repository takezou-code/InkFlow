/**
 * 共用內嵌 SVG 圖示：UI 一律用這裡的線稿，不用 emoji／文字符號。
 *
 * - 16×16 viewBox、`stroke="currentColor"`、1.5 圓頭：與 AI 面板既有的圖示同一套視覺。
 * - HTML 外殼用 `<span data-icon="…">` 佔位＋[hydrateIcons]；動態 DOM 用 [icon]／[setIcon]。
 * - 每個 HTML entry 都由 build-all 分開建置，這個模組會 inline 進各自的產物，
 *   不會在多個 entry 之間留下外部 chunk（見 vite.config.ts 的說明）。
 */
export type IconName =
  | 'search'
  | 'grid'
  | 'list'
  | 'plus'
  | 'star'
  | 'star-filled'
  | 'x'
  | 'edit'
  | 'download'
  | 'folder'
  | 'trash'
  | 'restore'
  | 'chevron-up'
  | 'chevron-down'
  | 'corner-up-left'
  | 'zoom-in'
  | 'zoom-out'
  | 'rotate-left'
  | 'rotate-right'
  | 'bookmark'
  | 'hand'
  | 'warn';

const PATHS: Record<IconName, string> = {
  search: '<circle cx="7" cy="7" r="4.2"/><path d="m10.2 10.2 3 3"/>',
  grid:
    '<rect x="2.2" y="2.2" width="4.8" height="4.8" rx="1.1"/><rect x="9" y="2.2" width="4.8" height="4.8" rx="1.1"/>' +
    '<rect x="2.2" y="9" width="4.8" height="4.8" rx="1.1"/><rect x="9" y="9" width="4.8" height="4.8" rx="1.1"/>',
  list:
    '<path d="M6 4h7M6 8h7M6 12h7"/>' +
    '<circle cx="3.2" cy="4" r=".9" fill="currentColor" stroke="none"/><circle cx="3.2" cy="8" r=".9" fill="currentColor" stroke="none"/><circle cx="3.2" cy="12" r=".9" fill="currentColor" stroke="none"/>',
  plus: '<path d="M8 3.2v9.6M3.2 8h9.6"/>',
  star: '<path d="m8 2.4 1.7 3.5 3.8.5-2.8 2.7.7 3.8L8 11.1l-3.4 1.8.7-3.8-2.8-2.7 3.8-.5z"/>',
  'star-filled':
    '<path fill="currentColor" d="m8 2.4 1.7 3.5 3.8.5-2.8 2.7.7 3.8L8 11.1l-3.4 1.8.7-3.8-2.8-2.7 3.8-.5z"/>',
  x: '<path d="m4 4 8 8M12 4l-8 8"/>',
  edit: '<path d="M11.2 2.2 13.8 4.8 5.4 13.2 2.2 13.8l.6-3.2z"/>',
  download: '<path d="M8 2.6v7.2"/><path d="m4.8 7 3.2 3.2L11.2 7"/><path d="M2.8 13.2h10.4"/>',
  folder: '<path d="M1.8 4.4h4.1l1.5 1.9h6.8v7.3H1.8z"/>',
  trash:
    '<path d="M2.8 4.4h10.4"/><path d="M6.2 4.4V2.8h3.6v1.6"/><path d="m4.2 4.4.6 8.8h6.4l.6-8.8"/>' +
    '<path d="M6.6 7v3.8M9.4 7v3.8"/>',
  restore: '<path d="M6.2 3.4 3 6.6l3.2 3.2"/><path d="M3 6.6h6.4a3.2 3.2 0 0 1 0 6.4H7"/>',
  'chevron-up': '<path d="m4.4 9.8 3.6-3.6 3.6 3.6"/>',
  'chevron-down': '<path d="m4.4 6.2 3.6 3.6 3.6-3.6"/>',
  'corner-up-left': '<path d="M6.4 3.4 3.2 6.6l3.2 3.2"/><path d="M3.2 6.6h6a3.6 3.6 0 0 1 3.6 3.6v2.4"/>',
  'zoom-in':
    '<circle cx="6.8" cy="6.8" r="4"/><path d="m9.8 9.8 3.4 3.4"/><path d="M6.8 5v3.6M5 6.8h3.6"/>',
  'zoom-out': '<circle cx="6.8" cy="6.8" r="4"/><path d="m9.8 9.8 3.4 3.4"/><path d="M5 6.8h3.6"/>',
  'rotate-left':
    '<path d="M2 8a6 6 0 1 0 6-6 6.5 6.5 0 0 0-4.5 1.8L2 5.3"/><path d="M2 2v3.3h3.3"/>',
  'rotate-right':
    '<path d="M14 8A6 6 0 1 1 8 2a6.5 6.5 0 0 1 4.5 1.8L14 5.3"/><path d="M14 2v3.3h-3.3"/>',
  bookmark: '<path d="M4 2.6h8v10.8l-4-2.8-4 2.8z"/>',
  hand:
    '<path d="M5.4 7.6V4.6a.9.9 0 0 1 1.8 0v2.5"/><path d="M7.2 7V3.5a.9.9 0 0 1 1.8 0V7"/>' +
    '<path d="M9 7.2V4.4a.9.9 0 0 1 1.8 0v3.4"/><path d="M10.8 7.8V6.2a.9.9 0 0 1 1.8 0v4a4.2 4.2 0 0 1-4.2 4.2h-.3a3.6 3.6 0 0 1-2.8-1.3l-2.4-3a.95.95 0 0 1 1.5-1.2l1.2 1.3"/>',
  warn: '<path d="M8 2.2 14 13H2z"/><path d="M8 6.4v3.2"/><path d="M8 11.6h.01"/>',
};

/** 圖示的 SVG 標記：inline、跟著 `currentColor` 與字級縮放。 */
export function icon(name: IconName): string {
  return (
    '<svg class="ic" viewBox="0 0 16 16" fill="none" stroke="currentColor" ' +
    `stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">${PATHS[name]}</svg>`
  );
}

/** 把元素內容換成圖示（按鈕請保留 title／aria-label 說明）。 */
export function setIcon(el: HTMLElement, name: IconName): void {
  el.innerHTML = icon(name);
}

/** 填滿 HTML 外殼裡的 `<span data-icon="…">` 佔位。 */
export function hydrateIcons(root: ParentNode = document): void {
  root.querySelectorAll<HTMLElement>('[data-icon]').forEach((el) => {
    const name = el.dataset.icon as IconName;
    if (name in PATHS) setIcon(el, name);
  });
}
