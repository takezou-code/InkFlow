/**
 * 依序建置四個 HTML entry（理由見 vite.config.ts 的註解）。
 *
 * 不用 shell 串接：Windows（cmd）與 macOS（zsh）設環境變數的語法不同，
 * 這裡走 child_process，兩邊同一個指令。用 `node vite.js` 而不是 `.bin/vite`，
 * 免得碰到 Windows 的 .cmd 與路徑引號問題。
 */
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const entries = ['index', 'pdf', 'library', 'ai'];
const viteBin = fileURLToPath(new URL('../node_modules/vite/bin/vite.js', import.meta.url));

for (const [i, entry] of entries.entries()) {
  console.log(`\n[build-all] ${entry}`);
  const result = spawnSync(process.execPath, [viteBin, 'build'], {
    stdio: 'inherit',
    env: {
      ...process.env,
      WEBUI_ENTRY: entry,
      // 第一個入口負責清空 dist，其餘保留前面已建好的 HTML。
      WEBUI_KEEP_DIST: i === 0 ? '0' : '1',
    },
  });
  if (result.status !== 0) {
    console.error(`[build-all] ${entry} 建置失敗`);
    process.exit(result.status ?? 1);
  }
}
