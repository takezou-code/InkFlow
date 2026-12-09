/**
 * 建置後護欄：dist 的 HTML 必須完全自帶 JS，不能有任何外部 script／模組 import。
 *
 * 為什麼需要：`vite-plugin-singlefile` 只 inline「entry」，多個 HTML entry 同時引用的
 * 模組會被 Rollup 抽成共用 chunk，HTML 裡就留下 `import './xxx-hash.js'`。
 * Android 用 `file:///android_asset/...` 開頁，模組 import 會被 CORS 擋掉，
 * 結果是「CSS 有套用、JS 完全沒跑」——畫面空白、頂欄永遠載入中，而一般瀏覽器
 * （http://）完全看不出問題。
 *
 * 這裡直接把這種產物判成建置失敗，不要等到裝機才發現。
 */
import { readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';

const dist = join(import.meta.dirname, '..', 'dist');
const files = readdirSync(dist).filter((f) => f.endsWith('.html'));

/** 只看真正的標記／import 語句，避免 inline bundle 裡的一般字串誤判。 */
const checks = [
  { name: '外部 script src', re: /<script\b[^>]*\bsrc\s*=/i },
  { name: '模組 import 外部檔', re: /\bfrom\s*["']\.\/[^"']+\.js["']/ },
  { name: '動態 import 外部檔', re: /\bimport\s*\(\s*["']\.\/[^"']+\.js["']\s*\)/ },
];

let failed = false;
for (const file of files) {
  const html = readFileSync(join(dist, file), 'utf8');
  for (const { name, re } of checks) {
    const m = html.match(re);
    if (m) {
      failed = true;
      console.error(`[singlefile] ${file}：${name} → ${m[0].slice(0, 80)}`);
    }
  }
}

if (failed) {
  console.error(
    '[singlefile] 產物無法在 file:// 下執行。' +
      '請讓每個 entry 各自使用自己的模組（見 src/ai/themeOverrideAi.ts、src/pdf/themeOverridePdf.ts），' +
      '不要在多個 entry 之間共用被 import 的模組。'
  );
  process.exit(1);
}

console.log(`[singlefile] OK：${files.length} 份 HTML 全自帶 JS`);
