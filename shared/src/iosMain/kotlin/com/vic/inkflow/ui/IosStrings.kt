package com.vic.inkflow.ui

/**
 * iOS shell strings. The Android app is Traditional Chinese, so the iOS UI
 * speaks the same language (AGENTS: one product voice across platforms).
 *
 * Kept in one place so a later i18n pass can swap the object.
 */
object IosStrings {
    // Library
    const val library = "文件庫"
    const val docCount = "份文件"
    const val search = "搜尋文件名稱"
    const val grid = "格狀"
    const val list = "清單"
    const val newNote = "新筆記"
    const val importLabel = "匯入"
    const val sync = "同步"
    const val ai = "AI"
    const val refresh = "重新整理"
    const val emptyTitle = "還沒有文件"
    const val emptyHint = "按「新筆記」建立一份，或「匯入」PDF。"
    const val emptySearch = "找不到符合的名稱"
    const val emptySearchHint = "試著用更短的關鍵字"
    const val rename = "重新命名"
    const val renameSave = "儲存"
    const val renameCancel = "取消"
    const val delete = "刪除"
    const val deleteTitle = "刪除「%s」？"
    const val deleteHint = "此操作無法復原。"
    const val sizeKb = "KB"
    const val sizeMb = "MB"
    const val sizeB = "B"
    const val note = "筆記"
    const val pdf = "PDF"

    // Editor
    const val back = "文件庫"
    const val pen = "原子筆"
    const val highlight = "螢光筆"
    const val eraser = "橡皮擦"
    const val undo = "復原"
    const val redo = "重做"
    const val export = "匯出 PDF"
    const val addPage = "新增頁面"
    const val pageLabel = "第 %d / %d 頁"
    const val exported = "已匯出：%s"

    // Sync
    const val host = "主機"
    const val port = "連接埠"
    const val pairingCode = "配對碼"
    const val noteUri = "要同步的文件 URI"
    const val connect = "連線並列出"
    const val push = "推送"
    const val pull = "下載檔案"
    const val pullInk = "下載筆跡"
    const val working = "處理中…"
    const val notConnected = "未連線"
    const val handshakeFailed = "配對失敗（配對碼錯誤或無法連線）"
    const val manifestReceived = "已取得清單"
    const val manifestFailed = "取得清單失敗"
    const val syncTitle = "同步"

    // AI
    const val aiTitle = "AI 助理"
    const val endpoint = "端點"
    const val apiKey = "API 金鑰"
    const val model = "模型"
    const val question = "問題"
    const val ask = "詢問"
    const val useAgent = "使用共用 AgentLoop"
    const val needKey = "需要 API 金鑰與問題"
    const val asking = "思考中…"
    const val aiDone = "完成"
    const val aiFailed = "請求失敗"

    fun deleteTitleFor(name: String): String = deleteTitle.replace("%s", name)
    fun exportedFor(name: String): String = exported.replace("%s", name)
    // Settings
    const val settings = "設定"
    const val aiSection = "AI"
    const val appearanceSection = "外觀"
    const val accentColor = "重點色"
    const val accentHint = "套用共用配色預設"
    const val aboutSection = "關於"
    const val aboutBody = "手寫筆記與 PDF 閱讀器"
    const val saved = "已儲存"
    const val strokeWidth = "線寬"

    fun pageOf(index: Int, total: Int): String = "$index / $total"
}
