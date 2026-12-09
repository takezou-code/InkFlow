# InkFlow Flow 編輯器（webui）

Markdown + KaTeX 即時預覽的 Flow 文件編輯器。M1：編輯器本體（localStorage 模擬存儲）；M2：Android WebView 內嵌（app 模組 APK assets）；M3：Windows 新殼（:flowShell，JCEF windowed，共用本文件）。

## 指令

```bash
npm install     # 安裝依賴
npm run dev     # 開 http://localhost:5173
npm test        # vitest（51 個測試，含語料渲染／nativeBridge／themeOverride 測試）
npm run build   # tsc --noEmit + vite build → dist/index.html（單檔，base: './'）
npm run preview # 預覽 build 結果
```

Android（`:app`）與 Windows 殼（`:flowShell`）都透過根目錄 `npmBuildWebUI` gradle task 觸發本目錄的 `npm run build`；`dist/` 不入版控，APK/殼內资源皆由建置生成。

## 啟動參數（原生殼）

`file:///…/index.html?docId=<id>&theme=dark|light`

- `docId`：要開的文件（缺省 → 原生殼開最近一份；localStorage 模式走 lastId）
- `theme`：強制深/淺色覆蓋 prefers-color-scheme（Android WebView 不保證跟隨系統；JCEF windowed 亦同）。未設定時仍跟隨系統

## Bridge（三個 transport，同一介面）

`Bridge`（list/create/load/save/remove）實作：

- `LocalStorageBridge` — 開發/M1 用（`inkflow.flowdocs`）
- `NativeBridge` — `window.flowBridge.call(json)`（Android addJavascriptInterface，同步）或
  `window.cefQuery({request, onSuccess, onFailure})`（JCEF CefMessageRouter，非同步）
  → 單一 JSON-RPC `{method, args}`；native 回 `{"error": …}` → JS 拋出（例：8MB 上限）

JSON-RPC 契約（Android `FlowBridge`／JCEF `FlowRpc` 同一線格式）：
`list / create / load / save / remove`，輸出 FlowDoc JSON 或 `{"ok": true}`。
手寫筆跡（D10/D11）另走 `listStrokes(docId)` / `saveStrokes(docId, strokes)`，
`InkStroke = {id, anchor:{key,hint,left,top}, color, width, points:[{dx,dy,w}]}`；
兩平台都存進 `flow_strokes` 表（點位 BLOB 12 bytes/點）。

## 手寫模式與留白
- 右上角切〔編輯／手寫〕：手寫時預覽全寬，透明 canvas 蓋在渲染結果上。
- 狀態列〔＋ 留白〕或在源碼寫 `::blank(160, id)` → 一塊固定高度的手寫紙（40–1200px）。
- 錨點錨在**內容**（`data-ink-anchor` 內容指紋／留白 id），不是行號；改字、插行都不跑位。
- 工具列：筆／橡皮（整筆）／四色／復原／重做／清除；hot path 全在 JS，不過橋。

## 驗收紅線（M1/M2/M3 共用）

1. **中文 IME**：注音／倉頡＋標點（。，？！）——不丟字、不雙按。**Chrome/Edge 過關 ≠ 殼內過關；裁決依據是殼內複測（Android WebView / JCEF windowed）**
2. **KaTeX 離線渲染**：74 語料，console 零 error（實測 mathWarnings = 2）
3. **雙窗同步**：editor → preview 跟手（單向；D6）
4. **列印**：Ctrl+P / `window.print()` / 殼內「列印」按鈕（JCEF `browser.print()`）

殼內快捷鍵：JCEF 聚焦時 Compose 收不到鍵盤事件——本殼僅暴露殼層按鈕（列印），編輯器內快捷鍵（Ctrl+S 等）由 webui 處理。

## 目錄

```
src/flow/    純邏輯（無 DOM，單元測試覆蓋）：splitMathSegments / renderFlowDoc / applyLineOps
src/ui/      editorPane（CM6）/ previewPane / syncScroll / statusBar / themeOverride
src/bridge/  bridge.ts（介面）/ localStorageBridge.ts（M1）/ nativeBridge.ts（M2/M3 JSON-RPC）
```

## 限制

- 側欄／多文件管理 UI（殼層書庫負責，不做進 webui）
- Flow 文件同步／備份納入（D4：v1 不做跨端同步；.inkbak 目前不含 flow_documents）
- 行內數學不跨行（跨行請用 `$$...$$` 區塊）；`\(...\)` 不支援
