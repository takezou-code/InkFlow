# InkFlow Local LAN Sync Protocol — v6

> 本文件是 Android 平板端與 Windows 桌面端之間的**唯一協定真相來源（single source of truth）**。
>
> 實作（2026-10-21 起，兩端共用同一份程式碼）：
> - **協定的程式碼**：`shared-core/src/commonMain/kotlin/com/vic/inkflow/sync/`
>   （常數、wire DTO、幀格式、`docVersion`／`pskProof`、SHA-256），
>   以及 `shared-core/src/androidJvmMain/kotlin/com/vic/inkflow/sync/SyncWire.kt`
>   （java.io 串流與檔案讀取，只有 Android 與 Windows 看得見）。
> - **文件的模型**：`shared-core/src/commonMain/kotlin/com/vic/inkflow/data/Model.kt`
>   —— wire 上一筆／文字／圖片／文件就是這個形狀，兩端的儲存（Room / JDBC）
>   各自映射到它。
> - 桌面端：`flowShell/src/main/kotlin/com/vic/inkflow/flowshell/DesktopSync.kt`
>   （舊 `LocalSyncManager` 已隨 legacy 桌面移除）
> - 平板端：`app/src/main/java/com/vic/inkflow/sync/`
>
> 這兩份 `SyncProtocol.kt` 曾在兩端各留一份，而且已經漂移過（DTO 的 nullability、
> 幀長度上限的例外型別、`docVersion` 的所在位置都不一樣）。現在常數、DTO、幀格式、
> 雜湊都在 `:shared-core`，一份檔案不會漂移。
>
> 同目錄 `SYNC_GUIDE.md` 是舊的桌面端建置／防火牆說明（v1 時代的動詞描述已過時）；
> 協定內容以本文件為準。

---

## 1. 總覽

```
┌───────────────┐   UDP broadcast :53530    ┌───────────────┐
│   Desktop     │ ◄───────────────────────► │    Tablet     │
│  (Windows)    │      device discovery     │  (Android)    │
└──────┬────────┘                           └──────▲────────┘
       │        TCP :53531  length-prefixed         │
       └────────── JSON frames / binary chunks ─────┘
```

| 層 | 傳輸 | 端口 | 用途 |
|---|---|---|---|
| Discovery | UDP Broadcast | **53530** | 設備發現與在線狀態 |
| Transfer  | TCP Socket  | **53531** | 元資料 diff、筆跡拉取、PDF 文件傳輸 |

設計原則：

- **零雲端**：僅局域網內通信，不經公網。
- **Desktop 為 client、Tablet 為 server**：連線總是由桌面發起。
- ** tablet 仲裁，預設 tablet-wins**：v5 起桌面可以送提案（proposal），但接受與否由平板按
  `baseDocVersion` 決定；對不上就整筆駁回，不合併。合併是靜默覆寫的另一種寫法。
- **JSON over length-prefixed frames**：易調試，且能安全承載大體積二進制。

> **規劃中的替換**：UDP 廣播與自架幀格式在 v4 會分別換成 `NsdManager`（DNS-SD）與
> HTTP/1.1（Ktor）。兩者的原因與遷移時機見 §11。v3 的邏輯（diff 條件、世代、刪除）
> 不受影響，所以 Android 端**現在就照 v3 實作**不會白做。

---

## 2. 線格式（Wire Format）

TCP 上的每條消息是一個幀：

```
[4-byte big-endian int: payload length][payload bytes]
```

- 文本幀：payload 為 UTF-8 JSON。
- 二進制幀（僅 `file_data` 應答）：payload 為原始字節。
- 單幀上限 **512 MiB**（超出即斷連並報錯）。
- 空幀（length = 0）語義：「文件已無剩餘數據」（EOF marker）。

---

## 3. Discovery（UDP :53530）

### 3.1 請求（Desktop → broadcast）

```json
{
  "app": "InkFlow",
  "type": "discover",
  "requesterRole": "desktop",
  "deviceId": "pc-1a2b3c4d",
  "deviceName": "DESKTOP-ABC",
  "instanceId": null
}
```

### 3.2 應答（單播回 sender）

```json
{
  "app": "InkFlow",
  "type": "response",
  "deviceId": "tab-9f8e7d6c",
  "deviceName": "Galaxy Tab S9",
  "role": "tablet",
  "ip": "192.168.1.42",
  "transferPort": 53531,
  "protocolVersion": 3,
  "instanceId": "3f2a9c10-..."
}
```

規則：

1. 只回應**不同 role** 的請求（desktop 不回應 desktop）。
2. `protocolVersion` 不相容時，桌面端**拒絕建立 TCP 連線**並顯示升級提示（v3 新增：v2 只是不警告然後繼續，會在後面以神祕的方式失敗）。
3. 設備在 **90 秒**未見任何廣播後視為離線（TTL = 3 × 廣播間隔）。

---

## 4. TCP 會話流程

```
Desktop                                   Tablet (server)
   │ ── handshake (psk) ───────────────────► │
   │ ◄─ ack { protocolVersion, instanceId } ─│
   │ ── doc_manifest ──────────────────────► │
   │ ◄─ [DocumentManifestEntry] ──────────── │
   │   (for each entry whose docVersion differs from the stored one)
   │ ── document_detail ───────────────────► │
   │ ◄─ payload ───────────────────────────── │
   │ ── file_meta ────────────────────────► │
   │ ◄─ FileMetaPayload ──────────────────── │
   │ ── file_data(offset,limit) ───────────► │
   │ ◄─ binary frame (≤1 MiB chunk) ──────── │
   │   ... repeat until offset == size ...    │
   │ ── close ─────────────────────────────► │
```

一次同步 = 一個 TCP 連接，串行處理請求（request/response lock-step，無 pipelining）。

### 4.1 請求信封 `SyncRequest`

```json
{ "type": "<verb>", "deviceId": "...", "instanceId": "...?",
  "documentUri": "...?", "pageIndex": 0?, "offset": 0?, "limit": 1048576?,
  "psk": "...?  /* 僅 handshake */" }
```

| Verb | 必要欄位 | 應答 |
|---|---|---|
| `handshake` | `psk`（若已配對） | `ack` + `{protocolVersion, instanceId, pskProof}` |
| `doc_manifest` | – | JSON：`[DocumentManifestEntry]` |
| `document_detail` | `documentUri` | JSON：`DocumentDetailPayload`（v4 含 `texts`） |
| `stroke_delta` | `documentUri` | JSON：`StrokeDeltaPayload` |
| `stroke_page` | `documentUri`, `pageIndex` | JSON：`StrokeDeltaPayload` |
| `file_meta` | `documentUri` | JSON：`FileMetaPayload` |
| `file_data` | `documentUri`, `offset`, `limit` | **二進制幀** |
| `proposal_submit` | `documentUri`, `proposal` | JSON：`ProposalStatusPayload`（v5 新增） |
| `proposal_status` | `proposalId` | JSON：`ProposalStatusPayload`（v5 新增） |
| `folder_list` | – | JSON：`[FolderEntity]`（加法 verb，不升版；舊端回 unknown 即跳過） |
| `page_counts` | `documentUri` | JSON：`PageCountsPayload`（加法 verb，不升版；舊端回 unknown 即退回整份拉取） |
| `text_page` | `documentUri`, `pageIndex` | JSON：`TextDeltaPayload`（`stroke_page` 的文字版） |

### 4.2 應答信封 `SyncResponse`

```json
{ "type": "<mirrored verb | error | ack>", "ok": true, "error": null, "payload": "<JSON string>" }
```

錯誤時 `ok=false`、`error` 為人類可讀訊息；客戶端應跳過該文件繼續其餘同步。

---

## 5. 跨設備身分：`instanceId`（v3 新增）

平板端的 `documents.uri` 是 `file://` 路徑，檔名是隨機 UUID，位於 **app 私有儲存**。
它在「單次安裝」內是穩定的 join key，但 **Android 解除安裝會清空 app 私有儲存**，
於是所有 uri 全換新。

v2 無法分辨以下三種情況（三者的共同點都是「該 uri 不再出現在 manifest 中」）：

1. 使用者刪除了文件
2. 平板重灌／工廠重設
3. App 崩潰遺失狀態

再加上 v2「manifest 缺席一律不刪」規則，結果是**平板重灌一次，桌面端就永久累積一批
再也無法被任何 manifest 命中的孤兒列與 PDF，且沒有任何復原路徑**。

### 解法

平板端在**首次啟動時生成一個隨機 UUID** 存進 SharedPreferences，並在每次
`handshake` 的 ack 與每個 `SyncRequest` 中攜帶。

> **平板端不需要改任何 schema。** 這只是一個 app 自己產生並儲存的值的。

桌面端行為：

- 記住上次看到的 `instanceId`。
- 收到**不同**的 `instanceId` → 視為重灌：清空本地鏡像（documents / strokes / points /
  text_annotations / sync_docs / sync_proposals / sync_oplog），從乾淨狀態重新同步。
  `SyncResult.generationWiped = true`。提案佇列必須一起清：舊世代的 base 版本在新世代
  永遠仲裁不過，留著只會每輪送必被駁回的提案。
- 收到**相同**的 `instanceId` → 同一世代，缺席 manifest 才代表刪除（見 §6）。

---

## 6. 變更判定：`docVersion`（v3 新增，v4 加入 `textCount`）

### 為什麼廢除 `lastOpenedAt`

v2 用 `lastOpenedAt` 當修改時間戳（newer wins）。這在**兩個方向**都錯：

- **假陽性**：使用者只是打開文件閱讀、沒有畫任何東西 → 時間戳前進 → 桌面端判定
  遠端較新 → 重拉整列 + 全部筆跡 + 整份 PDF。搭配 v2 那個無條件的 28 秒輪詢，
  這會持續發生。
- **假陰性（危險）**：任何沒有同步更新 `lastOpenedAt` 的寫入路徑——undo/redo、
  匯入、頁面重排——會讓文件在桌面端**永久停留在舊狀態，且無法自癒**，
  因為 manifest 會一直說「不是較新的」。

### 解法：內容定址的雜湊

```
v3: docVersion = SHA-256(instanceId ‖ uri ‖ strokeCount ‖ fileSha256 ‖ fileSize)
v4: docVersion = SHA-256(instanceId ‖ uri ‖ strokeCount ‖ fileSha256 ‖ fileSize ‖ textCount)
```

分隔符是 NUL byte（URI 與 hex digest 都不含 NUL），避免 `("ab","c")` 與 `("a","bc")`
雜湊相同的串接歧義。

**v4 為什麼加了 `textCount`**：同步迴圈是「拿 manifest 的 `docVersion` 與自己存的那
個比對」。若文字筆數不參與雜湊，使用者在平板加一條註解時桌面端看到的雜湊一模一樣，
於是**根本不會去拉那份文件**，註解就永遠不會出現。這是 v4 存在的唯一理由。

它附加在 `fileSize` 之後（prefix-extension）而非重排欄位，是為了讓欄位順序保持
「舊欄位是新欄位的前綴」。

**為什麼只算筆數**：註解座標改變而筆數不變會漏判，這與「改一個筆跡點、刪一個點
又加一個點」是完全相同的取捨，而且代價相同——偶發漏判的話，下次整份快照拉取時會
順便修正。反過來把每個座標都雜湊進去，會讓**每一輪 manifest** 都變成一次整份文件
讀取。

**缺席哨兵是刻意別名的**：`null` 與 `"-"`（或 `-1L`）語意相同，都是「沒有檔案
內容」，所以**必須**雜湊成同一個值。若兩者算出不同結果，一份文件會因為兩端用不同
寫法表達「不存在」而每輪都被判成有變更。真正的雜湊（64 個 hex 字元）不可能等於
`"-"`，所以這個別名是安全的。

> ⚠️ **兩端必須位元組級一致。** 對應平板端：
> `app/src/main/java/com/vic/inkflow/sync/SyncIdentity.kt` 的
> `SyncIdentity.docVersion`。任一邊改了分隔符、缺席哨兵、欄位順序或多寡，兩邊就會
> 算出不同雜湊，結果是**每一份文件每輪都被判成「有更新」而整份重拉**，而且看起來像
> 網路問題——極難診斷。改這邊之前先改那邊。

正確性是**建構上成立**的：內容相同 → 雜湊必然相同；筆跡數、文字數、檔案內容或大小
任一改變 → 雜湊必然改變。它不可能假陽性，也不可能假陰性，並且**完全不需要兩台機器
的時鐘一致**。

桌面端把 `docVersion` 存進**自己的** `sync_docs(instanceId, uri)` 表——平板端的
schema 完全不需要動。

> `lastOpenedAt` 仍保留在 manifest 中，供 UI 顯示「上次開啟時間」與未來的雙向 push
> 使用，但**不再用於同步判定**。

---

## 7. 刪除傳播（v3 新增）

平板是刪除的唯一仲裁者，而且桌面端每次都請求**完整** manifest，所以「完整 manifest 中
缺席」在語意上就是「已被刪除」。提案（v5）只能增改物件，不能刪除文件——文件級刪除
永遠以 manifest 缺席為準。

v2 從不刪除任何東西，這是孤兒問題的另一半。v3：

- 每次成功同步後，manifest 中出現的文件把 `lastSeenPass` 更新為本次的 pass 編號。
- 對於本地持有、但本次 manifest 未提及，且 `lastSeenPass < pass - 1` 的文件
  → 刪除（列、筆跡、點、PDF 一併移除）。

**一個 pass 的寬限期**：文件必須連續兩次完整 manifest 都缺席才會被刪除。這防止
manifest 因任何原因被截斷時造成資料遺失。

pass 編號持久化在 `sync_meta.passCounter`——**不能放在記憶體**，因為 sync manager
每次 App 啟動都會重建，記憶體計數會歸零，刪除偵測就永遠不會觸發。

---

## 8. 認證（v3 新增）

威脅模型中最強的一項**不是區域網路，而是平板本身**：平板上任何擁有 `INTERNET`
權限的 App 都可以連到 `localhost:53531` 讀走全部文件與 PDF。Android 的沙箱
**不會**保護你 App 的 inbound socket。

- 平板首次啟動時生成隨機 PSK，以 8 位數字或 QR 呈現。
- 桌面端配對輸入後，兩端在 `handshake` 驗證。
- 平板回傳 `pskProof`（= `SHA-256(psk ‖ "inkflow-sync-v3")`），桌面端以
  **constant-time** 比對。雙向皆然。

未配對（`psk == null`）時仍可運作，適用於單人環境；v4 將要求預設開啟。

---

## 9. 資料模型對齊

> **v3 起，兩端的 SQL schema 不再需要逐欄一致。** 線上的 DTO 才是契約；SQL 是各端
> 的實作細節。桌面端是唯讀鏡像，可以自由決定自己的欄位；好處是 Android 端未來
> 加欄位時不會變成桌面端的潛在 bug（v2 的「schema 必須相同」規則讓每一次未來的
> 欄位變更都變成長期稅負）。

桌面端實際儲存的表（見 `DatabaseManager`）：`documents`、`folders`、`strokes`
（**含 v3 新增的 `docY`**）、`points`、`sync_meta`、`sync_docs`、`text_annotations`
（v3 新增），以及 v5 提案 outbox `sync_proposals`／`sync_oplog`（桌面 schema v4）。

> v5 起桌面不再是唯讀鏡像：本地修改會按物件 id 記入 `sync_oplog`，下輪同步時以
> 提案送往平板仲裁。上面的「唯讀鏡像」只描述 v4 以前的行為。

### documents

| 欄位 | 型別 | 說明 |
|---|---|---|
| `uri` | TEXT PK | 平板的 `file://` 路徑。**只在搭配 `instanceId` 時有意義**（見 §5），不是全域身分。 |
| `displayName` | TEXT | 標題 |
| `lastOpenedAt` | INTEGER | 顯示用；**不參與同步判定** |
| `lastPageIndex` | INTEGER | 閱讀進度 |
| `isFavorite` | INTEGER(0/1) | 收藏 |
| `folderId` | TEXT NULL | 分類 |

> 桌面端的「本地文件實際位置」不落 DB：由 `resolveLocalFile()` 依「documentsDir
> mirror 優先、原始路徑回退」規則派生。

### strokes（v3：含 `docY`）

- Stroke：`id`(PK)、`documentUri`(FK)、`pageIndex`、`docY`、顏色、粗細、外框等。
- `docY` = 平板 S1 單畫布的文件座標錨點（`pageIndex × stride + boundsTop`）。
- **`docY` 必須可為 NULL**：平板 v24 前的舊資料尚未回填。桌面端**不得自行推算**，
  猜 stride 會把墨跡畫到錯誤位置；平板在開檔時會用自己的 live modelH 惰性回填。
- Point：`x`、`y`、`width?`、順序索引。**順序就是筆劃順序**，接收端必須保留。

---

## 10. 檔案本體傳輸（PDF Body Transfer）

觸發條件：本地缺少該檔案，或本地 SHA-256 ≠ manifest 的 `fileSha256`。

流程：

1. `file_meta` → `{exists, size, sha256}`。
2. 循環 `file_data(offset, limit=1MiB)`，寫入 `<filename>.part`。
3. 完成後校驗 SHA-256：不符 → 刪除 `.part`、報錯、跳過。
4. 校驗通過 → rename 為 `documents/<filename>`。

> ⚠️ **絕不改寫 `uri`**。它是跨世代的 join key，被改寫後下一輪 diff 就找不到對應。

---

## 11. 傳輸層遠期規劃（與協定版本號無關，尚未實作）

1. **`NsdManager` 取代 UDP 廣播**。`255.255.255.255` 不會穿過路由器；客用網路、
   IoT VLAN、mesh WiFi 的 client isolation 會直接讓它失效。更關鍵的是
   **Android 16 開始 local network access 需使用者授權、API 37 強制
   `ACCESS_LOCAL_NETWORK`**，官方受影響清單同時列了「UDP 廣播」與 `NsdManager`。
   自己維護廣播等於自己找死。
2. **HTTP/1.1（Ktor）取代自架幀格式**。`file_data(offset,limit)` 直接變成標準
   `Range` / 206，斷點續傳免費；認證變成一個 header；錯誤變成 status code；
   **除錯可以用 `curl` 和 DevTools**——對一個從沒在真機上跑過的協定這點極重要。
3. **背景同步改為事件驅動**。v2 的無條件 28 秒輪詢在長文件上是持續的頻寬與耗電。
4. **明文雜湊改為增量筆跡 delta**（整份取代在約 50 MB 變更量以上才成為問題，
   而且那時瓶頸是 PDF 不是筆跡）。

---

## 12. 平板端待辦（Sync Server v3 實作清單）

平板端 `app/src/main/java/com/vic/inkflow/sync/` 的實作狀態：

- [x] `SyncIdentity.kt`：首次啟動生成 `instanceId`（UUID）與 `psk`（8 位數字），
      存 SharedPreferences。**不改任何 entity。**
- [x] `TabletSyncServer.kt`：`ServerSocket(53531)`，實作 §4 的 9 個 verb。
      - `handshake`：回 `{protocolVersion: 5, instanceId, pskProof}`，用 constant-time 比對 psk
      - `doc_manifest`：Room `documents` LEFT JOIN `count(strokes)`，逐筆算 `docVersion`
      - `document_detail`：整列 + 全部筆跡 +（v4）全部文字註解
      - `document_detail` / `stroke_delta` / `stroke_page`：**回傳前依 `points.id` 排序**
        （Room 的 `@Relation` 不保證順序，而順序就是筆劃順序）
      - `file_meta` / `file_data`：`RandomAccessFile.seek(offset)` 讀 chunk
      - `proposal_submit` / `proposal_status`（v5）：`ProposalArbiter.decide` 比對
        `baseDocVersion`，接受則 `repos.transaction` 同事務寫入並刷新筆數快取，否則
        整筆駁回；最近 64 筆結果留記憶體供冪等重送
      - `folder_list`（加法 verb）：全部資料夾快照，桌面整批替換並把懸空 `folderId`
        歸零；舊端回 unknown 即跳過，不影響文件同步
- [x] `DiscoveryResponder.kt`：UDP 53530，回應不同 role 的 discover
- [x] `TabletSyncService`：前台 Service（`foregroundServiceType="dataSync"`）承載 server
- [x] `AndroidManifest.xml`：`ACCESS_NETWORK_STATE`、`CHANGE_WIFI_MULTICAST_STATE`、
      Service 宣告、`FOREGROUND_SERVICE_DATA_SYNC`
- [x] 設定頁：開關、配對碼顯示、目前連線的桌面裝置

> **Android 15+ 限制**：`dataSync` 類型每 24 小時只有 **6 小時**上限，超時會
> `RemoteServiceException`，且**不允許從 `BOOT_COMPLETED` 啟動**。結論是平板只有
> 在 App 於前景或使用者明確啟動同步工作階段時才連得上。這對平板 app 沒問題，
> 但要設計成「使用者按『連線到電腦』」而不是看不見的背景輪詢。

驗收方式：兩台設備同 WiFi → 桌面自動出現平板卡片 → 點 Sync → 檢查
`updated / strokes / texts / files / skipped / orphansRemoved` 計數，第二次同步應全部
`skipped`（冪等性）；接著在平板刪掉一份文件，第三次同步應出現 `orphansRemoved = 1`；
在桌面畫一筆再同步，應出現 `已送出 1` 且平板出現該筆；平板先改、桌面後改同一文件再同步，
應出現 `提案衝突 1` 且桌面內容等於平板。

---

## 14. 事件驅動與增量拉取

輪詢是兜底，不是同步策略：平板畫完等桌面下一輪才發現，體感是幾十秒的延遲。
以下兩者把延遲降到秒級、把大文件的傳輸降到變更的頁。

### 14.1 內容變更廣播（UDP）

平板每次提交寫入 `strokes`／`points`／`text_annotations` 的事務，Room 的
`InvalidationTracker` 都會觸發，`DirtyAnnouncer` 把多次觸發合併成最多 2 秒一封
`content-changed` 廣播（只帶設備與世代，不帶內容——偽造它最多換來一次走認證連線
的 manifest 比對，偷不到資料）。

桌面收到後（5 秒去抖、同設備、世代對上才認）立即跑一輪同步；收不到（丟包、舊版
平板）就等下一輪詢，不丟資料，只是慢。

### 14.1b 桌面寫穿（write-through）

反方向的對稱機制：桌面每筆本地修改入隊（`ProposalQueue.record` 成功，
含 base 搬家但當筆仍入隊的 `STALE_DROPPED`）即觸發 `triggerEditSync`，
1.5 秒靜默去抖後跑一輪同步把提案送出；若當時已有同步在跑則保持 armed，
由該輪結束時補跑。桌面畫完到平板收到的延遲從「等下一輪詢」（最久 28 秒）
降到秒級；沒有平板在線時提案照常留隊，不丟資料，只是不送。

### 14.2 按頁增量拉取

版本不同時，桌面先拿 `page_counts`（兩條按頁 `GROUP BY` 計數，不是整份載入），
跟本地按頁筆數比，只拉變了的頁（`stroke_page`＋`text_page`，按頁整頁替換）。
文件本體變了走整份拉取——對著不同的 PDF 按頁替換會把註解放到錯頁。

兩條退路，缺一不可：

- 對端不懂 `page_counts`（回 unknown）→ 整份拉取。增量是優化，不是正確性前提。
- 版本不同但按頁全對上 → 整份拉取。按頁計數在此是盲的（同頁同數不同物件），
  猜「沒變」會把分叉凍結成永久；整份拉取貴，但罕見（要精確的筆數巧合）。

已知殘留：純交換物件（刪 A 加 B，同頁同數）且版本不變時不可見——與座標微調同屬
`docVersion` 只看筆數的既有取捨，下一次任何筆數變化即自癒。

## 13. 版本演進

| 版本 | 變更 |
|---|---|
| v1 | 行分隔 JSON（已廢棄：無法承載二進制） |
| v2 | 長度前綴幀、manifest diff、SHA-256 校驗、chunked 文件傳輸 |
| v2.0.1 | 修復 uri repoint bug（同步永不改寫 uri） |
| **v3** | **`instanceId` 世代偵測、`docVersion` 內容雜湊取代時間戳、刪除傳播（含寬限期）、PSK 認證、`strokes.docY`、兩端 schema 解耦、單執行緒 DB** |
| **v4** | **文字註解隨 `document_detail` 傳輸、`docVersion` 加入 `textCount`、`SyncResult.textsPulled`。⚠️ 兩端都必須升版：舊平板會把新增欄位當不存在、雜湊算在另一組欄位上，導致每份文件每輪都被判成有變更** |
| **v5** | **雙向提案：桌面 `sync_oplog` 按物件 id 記錄本地修改，`proposal_submit` 帶 `baseDocVersion` 送平板仲裁（接受／整筆駁回，不合併），`proposal_status` 可查詢；桌面 schema v4 新增 `sync_proposals`／`sync_oplog`；`SyncResult.proposalsAccepted/proposalConflicts`。⚠️ 兩端都必須升版，否則桌面只會排永遠沒人讀的提案** |
| **v6** | **合併取代駁回：per-object `version`＋`versionNonce`（Excalidraw 制）、逐 op 仲裁、衝突副本保留、tombstone 刪除。見 §15。⚠️ 兩端都必須升版：v5 平板把逐 op 回應當未知欄位忽略、v5 桌面送不出 `baseVersion`，兩邊都無法仲裁，只能整筆處理——不會半合併，但會退回舊語義** |

## 15. v6：合併（兩邊都不丟）

設計參考見 §15.6。核心只有一句：**版本比較的粒度從「整份文件」降到「單一物件」，
丟棄的粒度跟著降；同一個物件兩邊都動，才留副本，絕不靜默丟。**

### 15.1 per-object 版本（Excalidraw 制）

`strokes`／`text_annotations` 各加三欄（migration 只加不改舊、冪等）：

- `version INTEGER NOT NULL DEFAULT 1`：每次 save 該物件就 +1。計數器，不用時鐘
  （兩台機器時鐘不同步，lamport 在這裡等於本地計數器＋傳輸即同步）。
- `versionNonce INTEGER NOT NULL DEFAULT 0`：每次 save 重擲隨機數。version 打平時
  的 tiebreak（nonce 小者贏），保證兩端算出同一個贏家。
- `deletedAt INTEGER`：tombstone，見 §15.3。NULL＝活著。

舊資料全部視為 version=1、nonce=0——第一次 save 即長出版本，不需回填腳本。

為什麼不用 Yjs／Automerge 那套：我們的資料本來就是「一堆有全域唯一 id 的物件」，
不需要向量時鐘那種為「無 id 文本」設計的機制；`version`＋`nonce` 兩欄加一個
`incomingWins()` 純函數就是 Excalidraw 跑了五年的做法（`reconcile.ts`：id 對齊、
version 大者贏、打平比 nonce）。

#### 15.1.1 誰該前進版本：pull 不動，本地編輯才動

這是最容易寫反、而且寫反了症狀會是「同步看起來正常但資料慢慢變舊」的地方：

| 寫入來源 | 版本 | 理由 |
|---|---|---|
| **pull**（同步拉平板的資料） | **原樣照抄** | 平板是單調的權威。在這裡 +1，桌面就會自稱比平板新，下次推提案時把自己剛拉到的東西蓋回去。 |
| **本地編輯** | **+1，換新 nonce** | 不動的話兩端對「我改了」停在同一個數字，仲裁退化成擲硬幣。 |
| **新 id** | 從傳入值起步 | 沒有舊值可比。 |

桌面 `saveStroke`／`saveTextAnnotation` 不需要額外參數來區分：`incoming.version >=
現況` 即為 pull（平板的版本單調），否則是拿記憶體裡的舊值回寫的本地編輯。兩者都會
改到 nonce，所以 pull 必須連 nonce 一起照抄——只照抄 version 等於對內容動了手。

#### 15.1.2 text op 的 payload：附加的 `flowId`

`upsert_text` 的 `text` 欄是平板 `TextAnnotation` 的 JSON（欄位即 shared `Model.kt` 的 `TextAnnotation`）。桌面端（desktop schema v7）起在該 JSON 裡多帶一個**可選**欄位 `flowId`——文字流的群組 id，與平板 v32 的 `ai-<uuid>` 同一語義：同一次 AI 落頁產生的多個區塊共用一個 flowId，平板據此把它們當成一條可自動重排的文章，而不是一堆獨立的文字框。

平板解碼走 shared `TextAnnotation`，`flowId` 會被存下；不帶此欄位的舊桌面 payload 會解碼為 `null`，行為不變（每個註記視為獨立文字框）。此欄位為**純附加、舊端可忽略**，不影響 `incomingWins` 仲裁——仲裁只看 `version`／`versionNonce`，不看內容欄位。

### 15.2 逐 op 仲裁（取代整筆駁回）

`ProposalArbiter.decideOps` 的規則順序（`decide` 是無版本資訊時的 v5 相容入口）：

1. 世代不同 → `Reject`。版本字串跨安裝沒有可比性，連比都不用比。
2. **文件版本不同 → `ConflictStale`（全部）**。這條**不變**：文件雜湊涵蓋 PDF 本體與
   頁集合，逐物件版本描述不了它。放掉這條等於允許「PDF 被換掉但註解留在舊頁」。
3. 其餘 → 逐 op 決定：`(version, nonce)` 決定性排序，高者贏、打平 nonce 小者贏。
   平板沒有這筆物件 → 接受（桌面是唯一持有者）。

**決定性排序滿足交換律與結合律，所以兩端必然收斂到同一結果**——這是兩台機器能共存的
唯一前提。刻意不用牆鐘（兩台時鐘無從對齊，§6 連 `lastOpenedAt` 都捨棄了）。

回應沿用 `ProposalStatusPayload`：部分接受時一律回 `ACCEPTED` ＋ `conflictCopies`，
而不是 `conflict_stale`。因為對桌面的語義是「已送出」與「要丟掉」——回 stale 會讓桌面
丟掉那幾筆，正是本設計要避免的結果。

**base 從哪裡來**：upsert op 的 payload 自帶 `version`/`versionNonce`（實體有這兩欄），
delete op 沒有 payload，base 只能由桌面顯式填在 `ProposalOp.baseVersion`。任一 op 兩者
皆缺 → `opStates` 為空 → 退回 v5 整筆語義（保守，不可猜）。

### 15.3 衝突副本（同物件兩邊都動，兩條都留）

逐 op 仲裁後唯一還會「少一個」的 op：同一個 id 兩邊都改（例如兩邊各拖同一筆線）。
做法抄 Automerge 的 `conflicts` 物件與 Obsidian 的「衝突檔」，落地成手寫場景的形狀：

- 平板那份為主（平板是顯示真相來源，不動它的座標）。
- 桌面那份**另存成一筆新線**：新 id、`version=1`、新 nonce、座標與桌面送來的一致
  （視覺上疊在同一位置）。
- 副本從 `version=1` 起步而非沿用舊高版本號：它從未被仲裁過，帶著舊號會讓它第一次
  被別人改時就被判成「對方比較新」。
- 使用者看得到兩條，自己動手刪掉不想要的那條。
- `conflictCopies: List<String>` 回給桌面；桌面把它當**成功出隊**（`resolveSend` 的
  accepted 分支），不算衝突、不提示「未送出」。

刪除衝突（一邊刪一邊改）不產生副本——留一個空物件等於憑空造一筆使用者沒畫過的東西。

不同 id 的併發（不同頁、不同筆）本來就各自保留，不需要副本。

### 15.4 刪除是 tombstone

刪除不再物理消失，改寫 `deletedAt`（毫秒時間戳）：

- 刪除 vs 對方沒動過（`baseVersion >= 現況`）→ 刪除勝。刪除已是墓碑時重送亦接受（冪等）。
- 刪除 vs 對方改過（`baseVersion < 現況`）→ **修改勝**，刪除不執行。你刪掉的東西被
  別人改過，不該憑空消失。
- upsert 遇到墓碑 → 清掉 `deletedAt` 復活。
- 筆數雜湊改用「非墓碑」計數（`countLiveStrokes`），否則刪除後文件版本不會變。
- tombstone 保留 30 天才 GC（尚未實作）；語意取自 Yjs——刪除是 flag，不記 who/when。

### 15.5 提案涵蓋整個書庫（規劃中，尚未實作）

op 種類從四種（upsert/delete × stroke/text）擴到文件級：

- `create_document`（帶檔案本體走 `file_data` 分塊＋offset 續傳，中斷續傳，
  不再 300MB 重拉）、`delete_document`、`replace_file`、`rename`、`folder_ops`。
- 文件級 op 走同一個 `proposalId` 冪等鍵，重送不重建。
- 現在桌面建檔／刪檔／換 PDF 永遠到不了平板——這一步做完書庫才是真的雙向。

### 15.6 衝突要看得見（抄 Obsidian 的 Sync log，規劃中）

- 文件庫對有「未送出提案／衝突副本」的文件掛標記，點進去看得到兩邊各是什麼。
- 同步紀錄頁：什麼時候、哪個文件、合併了什麼、丟了什麼（v6 的丟棄只發生在
  tombstone GC 與使用者手刪，兩者都有紀錄）。
- 現在的衝突通知只活在記憶體裡，重開 App 就消失——v6 的通知進 `sync_notices`
  持久化，看過才算看過。

### 15.7 設計參考（出處）

- Excalidraw `reconcile.ts`：逐 element `version` 比較＋`versionNonce` tiebreak，
  不同 element 各自保留。我們 §15.1／15.2 的直接模板。
- Automerge conflicts 文件：同 key 併發寫只顯示一個贏家，但 loser 全進
  `getConflicts()`，下一次賦值才算解決。我們 §15.3 的語義模板。
- Yjs INTERNALS.md：刪除是 flag（state-based），不記 who/when；GC 另行處理。
  我們 §15.4 的模板。
- Obsidian Sync 官方文件：Markdown 用 diff-match-patch 合併、其餘檔用
  last-modified-wins、1.9.7 起可選「另存衝突檔」＋Sync log 頁。我們「絕不靜默丟」
  與 §15.6（衝突看得見）的政策模板。
- Obsidian bridge（N2O）做法：不重疊自動合併、重疊才彈窗三方（base/ours/theirs）
  手動選。我們文件級衝突 UI 的模板。

### 15.8 不做的（避免過度工程）

- 不引入 Yjs／Automerge 函式庫（Kotlin 成熟度不夠，且我們不需要向量時鐘）。
- 不做 Google Docs／Figma 式中央 OT 伺服器（兩台裝置對等，不需要 sequencer）。
- 不用牆鐘做仲裁（時鐘不同步；version 計數器＋nonce 已足夠決定性）。
| v6（已實作，見 §15） | per-object `version`＋`versionNonce`、逐 op 仲裁、衝突副本、tombstone、文件級提案 |
