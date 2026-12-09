/// <reference types="vitest/config" />
import { defineConfig } from 'vite';
import { viteSingleFile } from 'vite-plugin-singlefile';
import { resolve } from 'node:path';

/**
 * 四個 HTML entry 各自獨立建置（`WEBUI_ENTRY=index|pdf|library|ai`）。
 *
 * 為什麼不是一次 build 四個入口：Rollup 會把「被多個入口同時引用」的模組抽成共用
 * chunk（例如 ai 與 index 都用的 `renderFlowDoc`），而 `vite-plugin-singlefile`
 * 只 inline entry、不 inline 共用 chunk。產物就留下 `import './renderFlowDoc-xxx.js'`，
 * Android／JCEF 用 `file://` 開頁時被 CORS 擋掉 → 整份 JS 不執行（畫面只剩 CSS）。
 * 一次只建一個入口，Rollup 把它整包成單一 chunk，就不會有外部 import。
 *
 * 建置流程見 `scripts/build-all.mjs`；產物再由 `scripts/check-singlefile.mjs` 把關。
 */
const entries = {
  // Android 只打包 index.html（Flow-only，沒有 PDF.js 的 37MB）。
  index: resolve(import.meta.dirname, 'index.html'),
  // 桌面殼用 pdf.html（Flow + PDF.js）。
  pdf: resolve(import.meta.dirname, 'pdf.html'),
  // 主畫面書庫（與 Android 對等：資料夾/搜尋/收藏/垃圾桶）。
  library: resolve(import.meta.dirname, 'library.html'),
  // Android 本地 AI 逐字稿（重用 markdown-it + KaTeX；獨立 entry 才不會帶 PDF.js）。
  ai: resolve(import.meta.dirname, 'ai.html'),
} as const;

export default defineConfig(() => {
  const entry = process.env.WEBUI_ENTRY as keyof typeof entries | undefined;
  if (entry && !(entry in entries)) {
    throw new Error(`WEBUI_ENTRY 必須是 ${Object.keys(entries).join(' / ')}，收到：${entry}`);
  }
  return {
    base: './',
    plugins: [viteSingleFile()],
    build: {
      target: 'chrome110',
      // 關掉 modulepreload：viteSingleFile 多入口下會留一個外部 polyfill .js 引用，
      // 在 file:// 被 CORS 擋掉 → 真正的 JCEF 殼整頁空白（dev server 測不出来）。
      modulePreload: false,
      // 依序建四個入口時，第二個之後不能把前一個的產物清掉。
      emptyOutDir: process.env.WEBUI_KEEP_DIST !== '1',
      rollupOptions: {
        // 單入口時 viteSingleFile 已把 codeSplitting 關掉，整包一定只有一個 chunk。
        input: entry ? { [entry]: entries[entry] } : entries,
      },
    },
    test: {
      environment: 'jsdom',
      globals: true,
    },
  };
});
