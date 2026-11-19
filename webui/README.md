# InkFlow Flow 編輯器（webui）

Markdown + KaTeX 即時預覽的 Flow 文件編輯器。M1：編輯器本體一個文件，localStorage 模擬存儲。

## 指令

```bash
npm install     # 安裝依賴
npm run dev     # 開 http://localhost:5173
npm test        # vitest（34 個測試，含語料渲染測試）
npm run build   # tsc --noEmit + vite build → dist/index.html（單檔，base: './'）
npm run preview # 預覽 build 結果
```

## 驗收紅線（M1，四條實測）

1. **中文 IME**：Chrome/Edge 輸入微軟注音／倉頡繁體＋標點（。，？！）——不丟字、不雙按、組字候選不漂移
2. **KaTeX 離線渲染**：斷網載入 `app/src/test/resources/ai-math/gemini_calculus_80.txt` 的內容，console 零 error；語料測試實測 mathWarnings = 2（兩個中文字落進數學模式，上限 10）
3. **雙窗同步**：editor → preview 跟手（rAF 節流單向同步）；失敗 → 退 D6 單窗混合預覽（先不做）
4. **列印**：`Ctrl+P`／`window.print` 出含數學字體的 PDF（列印 CSS 只輸出預覽區）

## 目錄

```
src/flow/    純邏輯（無 DOM，單元測試覆蓋）：splitMathSegments / renderFlowDoc / applyLineOps
src/ui/      editorPane（CM6）/ previewPane / syncScroll / statusBar
src/bridge/  文件橋接介面（M2/M3 換 Android/Desktop 實現）；M1 = localStorage + .md 下載
```

## 限制（M1 不做）

- 側欄／多文件管理、Android／Windows 殼、Flow 文件同步
- `edit` 模式 AI diff 按鈕（`applyLineOps` 已可單測，UI 按鈕 M2 才做）
- 行內數學不跨行（跨行請用 `$$...$$` 區塊）；`\(...\)` 不支援
