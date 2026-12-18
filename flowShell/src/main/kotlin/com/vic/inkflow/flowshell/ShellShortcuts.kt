package com.vic.inkflow.flowshell

import java.awt.KeyboardFocusManager
import java.awt.event.KeyEvent

/**
 * 殼層層級的快捷鍵。
 *
 * 為什麼不用 Compose 的 `onPreviewKeyEvent`：JCEF 的 browser component 是
 * heavyweight，一旦它有焦點，Compose 收不到鍵盤事件。跟 [InkShortcuts] 一樣用
 * 全域 KeyEventDispatcher，才能在網頁畫布有焦點時仍然處理分頁快捷鍵。
 *
 * 只處理「不會跟文字編輯衝突」的組合（Ctrl+Tab/W/B/T）並回傳 true 吃掉事件；
 * Ctrl+Z/Y 仍由 [InkShortcuts] 處理、不 consume。
 */
object ShellShortcuts {

    private var handler: ((KeyEvent) -> Boolean)? = null
    private var dispatcherInstalled = false

    fun install(h: (KeyEvent) -> Boolean) {
        handler = h
        if (dispatcherInstalled) return
        dispatcherInstalled = true
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher { e ->
            if (e.id == KeyEvent.KEY_PRESSED) handler?.invoke(e) ?: false else false
        }
    }

    fun uninstall() {
        handler = null
    }
}
