<div align="center">

# InkFlow

### 框住它，問它，答案回到你的筆記頁上。
### Box it. Ask it. The answer lands back on your page.

**Android 平板 PDF 手寫筆記 × AI** — 不是又一個筆記 App，是 AI 直接住在你的筆記裡。

[![Release](https://img.shields.io/github/v/release/takezou-code/InkFlow?label=latest&color=2ea44f)](https://github.com/takezou-code/InkFlow/releases)
[![Android](https://img.shields.io/badge/Android-12L%2B%20(API%2032%2B)-3ddc84?logo=android&logoColor=white)](#download-下載)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.4-7f52ff?logo=kotlin&logoColor=white)](#tech-stack)
[![License](https://img.shields.io/badge/license-personal%20%26%20educational-blue)](#license)

**[⬇ 下載最新版 APK](https://github.com/takezou-code/InkFlow/releases/latest)** · [功能](#features-功能) · [AI 怎麼接](#ai-怎麼運作先講清楚) · [Windows 桌面版](#三個平臺)

</div>

---

## Why InkFlow 為什麼

讀論文、看講義 PDF 時，你是不是這樣：看到不懂的段落或公式，切出去開 ChatGPT，截圖、貼上、問完再切回來抄答案。InkFlow 把這整串砍掉：

1. **套索框住**任何區域——PDF 內容、你的手寫、圖片、甚至空白處
2. **一鍵問 AI**：Explain 講解 / Summarize 五點摘要 / Translate 翻成繁中
3. **答案回到頁面上**：數學公式用 KaTeX 離線排版好、寫進新筆記頁，不是丟一張截圖給你

|  | InkFlow | Goodnotes / Notability | Flexcil |
|---|---|---|---|
| 框選任意區域問 AI | ✅ Lasso → AI | ❌ | ❌ |
| 數學答案排版落頁 | ✅ KaTeX 離線渲染 | ❌ | ❌ |
| AI 來源自己選 | ✅ 本機模型 / BYOK / 網頁版 | 訂閱制雲端 | 內建雲端 |
| 價格 | 免費下載 | US$11.99/年起 | US$9.99 買斷 |
| Android 平板原生 | ✅ | 移植版 | ✅ |

## Features 功能

- 🖊️ **手寫筆記全套**：鋼筆、螢光筆、橡皮擦、形狀、文字、貼圖、圖片，筆壓與傾斜
- 📄 **PDF 閱讀標註**：縮圖側欄、插頁刪頁、undo/redo、向量 PDF 匯出
- 🤖 **Lasso → AI**：框哪問哪，繁中一鍵 Explain / Summarize / Translate
- ∑ **數學落頁**：公式偵測 + KaTeX 離線渲染，答案直接變筆記
- 🖥️ **Windows 桌面同步**：同 Wi-Fi 拉取平板文件與筆跡，桌面加註不污染平板
- 💾 **備份還原**：`.inkbak` 一鍵備份

## Download 下載

- **Latest release / 最新版**：[GitHub Releases](https://github.com/takezou-code/InkFlow/releases)（目前 1.6.27）
- 下載 APK 後在平板上開啟安裝；第一次安裝需允許瀏覽器／檔案管理員「安裝未知應用程式」。
- **系統需求**：Android 12L（API 32）以上平板，建議有觸控筆（支援筆壓與傾斜）。

## AI 怎麼運作（先講清楚）

InkFlow 不內建雲端 AI 額度，AI 來源由你自己接，設定頁四選一：

- **本機模型**：OpenAI 相容端點，接你自己電腦上的 Basalt／LM Studio／Ollama（平板需能連到電腦的區網或 Tailscale 位址）。
- **NVIDIA 雲端 API（BYOK）**：填你自己的 nvapi key。
- **DeepSeek**：填你自己的 API key。
- **網頁版（實驗功能）**：在 App 內開 Gemini／ChatGPT 網頁版，用你自己的帳號登入；網站改版可能失效。

框選的截圖只會送到你選的那個 AI 來源；API key 只存在你的裝置上。

---
![IMG_20260408_224011](https://github.com/user-attachments/assets/ac6b68e7-a6fa-49a8-9f0e-575311146733)

---

## AI features

### Box anything, ask about it (Lasso → AI)
Draw a lasso around any region and a bubble offers **AI Parse**: the region — PDF content plus your ink, images, and text — is screenshotted and sent to the assistant.

It works on empty regions too. The bubble anchors to the boxed area itself rather than to selected strokes, so boxing a blank patch of the page still produces a valid capture.

One-tap shortcuts submit automatically (in Traditional Chinese):
- **Explain** — a thorough walkthrough of the content with key points
- **Summarize** — at most five bullet points
- **Translate** — translates pictured text into Traditional Chinese

**Extract to new page** renders the boxed region as an image, inserts a fresh page, and places it ready for further editing.

### Math answers become notes, not screenshots
The built-in Q&A panel watches for math in the conversation (MathML / MathJax / annotation signals). When an answer contains formulas, it takes a different path from plain text:

1. Text is split into blocks; formula regions are pixel-cropped from screenshots (S0/S1/S2 crop pipeline).
2. Blocks carrying TeX source are rendered offline by a bundled **KaTeX engine** (a persistent hidden WebView — no network round-trip, falls back to text on failure).
3. Text and rendered math are laid out together, written into a blank page, and the reader jumps there.

The TeX source is recovered from `data-math` attributes and KaTeX annotations — read out of the page, not guessed by OCR.

### Text import
Prose answers can be imported into notes as cleaned-up paragraphs (`AiTextImport`). Inline `$..$` math containing `\ ^ _` is converted to KaTeX-renderable form; plain dollar amounts are left alone.

## Everything else
Pen, highlighter, eraser, shapes, text, stamps, images; pinch zoom and pan; thumbnail sidebar; insert/delete pages; undo/redo; vector PDF export; `.inkbak` backup and restore. The basics are covered — this README won't enumerate them.

---

## Tech stack

Kotlin 2.4.21 · Compose BOM 2026.08.00 · Compose Multiplatform 1.12.2 · Room 2.8.4 · PdfBox-Android 2.0.27.0 · AGP 9.3.2 · Gradle 9.7.1 · minSdk 32 / targetSdk 36

---

## 三個平臺

同一個 repo、同一個 Gradle build：

```
app/          Android 平板（真相來源：唯一的寫入者）
flowShell/    Windows 桌面（薄殼 + JCEF）：Flow 文件／PDF 檢視／手寫
shared/       跨平臺共用（KMP，UI 層）：幾何、繪製、玻璃設計系統
shared-core/  跨平臺共用（KMP，無 UI 的核心）：同步協定、文件模型、儲存契約、agent、undo
```

- **Android**：Room、SAF、haze 真折射玻璃、筆壓與傾斜
- **Windows**：SQLite JDBC、PDFBox、jpackage 打包、faux 玻璃
- **iOS**：進行中（`:shared`／`:shared-core` 已經能編譯成 iOS framework；App 本身待做）

平板是唯一寫入者。桌面在同一個 Wi-Fi 下單向 pull：拉取平板的文件、PDF 與筆跡，
並可在本地加註（本地加註**不**推回平板——要改平板的內容要走提案）。

### 共用模組（`:shared` / `:shared-core`）裡有什麼

一份規則只寫一次，兩個平臺共用同一份實作：

| 內容 | 位置 |
|---|---|
| 同步協定（幀格式、wire DTO、雜湊、版本） | `shared-core/.../sync/` |
| 文件模型（Document / Stroke / Text / Image） | `shared-core/.../data/Model.kt` |
| 儲存契約（`StrokeStore` / `DocumentStore` …）與平台實作 | `shared-core/.../data/store/` ＋ 各平臺 |
| 幾何（選取命中、形狀、座標換算、折行、筆寬） | `shared/.../util/` ＋ `shared/.../ui/SelectionGeometry.kt` |
| 繪製（畫法、高亮混合、跨頁畫布） | `shared/.../ui/StrokePaint.kt`、`CrossPageCanvas.kt` |
| 設計系統（玻璃、主題、動態背景） | `shared/.../ui/` |

三個平臺各自要做的只有「這個平台怎麼存檔、怎麼開檔、怎麼畫 PDF」——
那是 `DocumentSource` / `PdfEngine` / `ImageDecoder` 三個介面，各平台一份實作。

### 墨跡格式：只有一份實作

平板記錄的是**每個採樣點各自的寬度**（速度推導，對無壓感筆是 fallback），
不是整筆一個寬度。實際同步資料裡，一筆 1,174 點的筆跡就有 457 種不同寬度。

- `EnvelopeUtils.generateEnvelopePath()` — 由中心線與半寬生成填充外框
- `InkWidthModel` — 由速度推導每點寬度

`strokes.strokeWidth` 只是**使用者選的基礎寬度**，供 PDF 匯出用；實際畫出來的寬度在
`points.width`。這兩個檔案住在 `shared/`：桌面端不再手抄一份，因為手抄過一次，
而且漂移了。

---

## 目錄結構

```
├── app/                   Android 平板（來源）
│   └── src/{main,debug}/
├── flowShell/             Windows 桌面（薄殼 + JCEF）
├── webui/                 Flow 編輯器 + PDF.js（單一 bundle，兩平台共用）
├── shared/                跨平臺共用（KMP，UI 層：android / jvm("desktop") / iosArm64 / iosSimulatorArm64）
└── shared-core/           跨平臺共用（KMP，無 UI 的核心；shared 以 api() 轉出）
```

---

## 同步協定（v6）

完整規格見根目錄 `SYNC_PROTOCOL.md`（協定的唯一人工文件）。

- **平板是唯一寫入者**；桌面端 pull 完整 manifest，逐份比對 `docVersion`（內容雜湊）決定要不要重抓。
- **桌面端不能改平板的文件**。它只能送**提案**（`upsert_stroke` / `upsert_text` / `delete_*`），
  平板逐 op 仲裁：提案帶的 `baseVersion` 比平板現在的版本舊 → **判成衝突，不套用**。
- 缺席＝已刪除（平板是唯一寫入者，manifest 每次都是完整的），但只在**連續兩輪**缺席後才刪，
  而且只刪**曾經從平板同步來**的文件——你自己在桌面匯入的本機檔不受影響。
- 平板重灌（`instanceId` 變了）→ 桌面端清空鏡像重抓。

---

## Build & run

這個 repo 用 `ink` 這支工具做建置／裝機／提交（它擋 release、擋 `git add -A`、
會等建置鎖，避免兩個 agent 同時 build 互相毀產物）。

```powershell
ink doctor              # 環境與不變量自我檢查
ink build                # assembleDebug + compile
ink build -Install       # 裝到平板並啟動（debug 軌）
ink stage <檔案...>      # 只 stage 明列的檔案
ink commit "訊息"        # 訊息走 UTF-8 檔案，中文不會被吃掉
```

簽章的正式包走 `inkflow-quick-release`（只裝到平板）或 `inkflow-release`（連 tag 與
GitHub Release 一起出）。

或者用 Android Studio 開啟這個專案，跑 `app` 設定（建議用 API 32+ 的實機平板）。

---

## 驗證

### Android
```powershell
ink build :app:testDebugUnitTest
```

### 共用模組（三個平臺都跑）
```powershell
ink build :shared:desktopTest :shared:testAndroidHostTest :shared-core:desktopTest
```

`commonTest` 放的是**兩端必須逐位元一致**的東西：協定的黃金向量（`docVersion` 的分隔符與
雜湊、幀格式、SHA-256 對照 JDK 的差異測試）、文件模型的語意、形狀幾何、筆寬規則。

### Windows
```powershell
ink build :flowShell:test
ink build :flowShell:createDistributable
```

`:flowShell:test` 裡的 `FlowBundleTest` 驗證 `gradlew run` 看不出來的事：jar 裡
是否真有 `webui/index.html`、`webui/pdf.html`、cmaps 與 standard_fonts。少了它們
打包的 EXE 看起來會啟動但編輯器／PDF 是空白，開發時 classpath 卻一切正常。

### 對真實平板的同步測試

沒有自動化入口：協定本身由 `:shared-core` 的黃金向量與 `:flowShell:test` 釘住，
實機同步則是手動的——平板開著 app（背景就探索不到），桌面啟動後在同一 Wi-Fi 下配對，
配對碼在平板設定頁。舊文件寫的 `INKFLOW_PAIRING_CODE`／`INKFLOW_TABLET_HOST` 環境變數
目前沒有任何程式讀取，已移除。

---

## Branches

- `beta` — day-to-day development
- `main` — stable (merged only on explicit request)

平板與桌面已合併到同一分支；`windows` 分支的桌面原始碼已併入 `beta`。

---

## License

For personal and educational use.
