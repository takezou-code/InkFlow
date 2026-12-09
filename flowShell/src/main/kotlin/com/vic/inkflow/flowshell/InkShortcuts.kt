package com.vic.inkflow.flowshell

import org.cef.browser.CefBrowser
import java.awt.Component
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.KeyboardFocusManager
import java.util.Collections

/**
 * JCEF 的 browser component 是 heavyweight（不是 JComponent），沒有 Swing Key Bindings；
 * Compose 又會先吃到 Ctrl+Z/Y。所以用全域 KeyEventDispatcher，只在焦點位於我們註冊過的
 * browser component 上時，额外呼叫 webui 暴露的 window.inkUndo / inkRedo。
 * 不 consume 事件——CodeMirror 的文字 undo 仍照常運作。
 */
object InkShortcuts {
    private data class Binding(val component: Component, val browser: CefBrowser, val url: String)
    private val bindings = Collections.synchronizedList(mutableListOf<Binding>())
    private var dispatcherInstalled = false

    fun install(browser: CefBrowser, url: String) {
        val c = browser.getUIComponent()
        bindings.add(Binding(c, browser, url))
        if (!dispatcherInstalled) {
            dispatcherInstalled = true
            KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher { e ->
                if (e.id == KeyEvent.KEY_PRESSED &&
                    (e.modifiersEx and InputEvent.CTRL_DOWN_MASK) != 0
                ) {
                    val owner = e.source as? Component
                    val binding = bindings.lastOrNull { b ->
                        owner != null && (b.component === owner || isAncestor(b.component, owner))
                    }
                    if (binding != null) {
                        val shift = (e.modifiersEx and InputEvent.SHIFT_DOWN_MASK) != 0
                        when (e.keyCode) {
                            KeyEvent.VK_Z -> {
                                if (shift) binding.browser.executeJavaScript(
                                    "window.inkRedo&&window.inkRedo()", binding.url, 0
                                ) else binding.browser.executeJavaScript(
                                    "window.inkUndo&&window.inkUndo()", binding.url, 0
                                )
                            }
                            KeyEvent.VK_Y -> binding.browser.executeJavaScript(
                                "window.inkRedo&&window.inkRedo()", binding.url, 0
                            )
                        }
                    }
                }
                false
            }
        }
        DebugLog.w("InkShortcuts", "installed on ${c.javaClass.simpleName} url=$url")
    }

    fun uninstall(browser: CefBrowser) {
        bindings.removeAll { it.browser === browser }
    }

    private fun isAncestor(ancestor: Component, child: Component): Boolean {
        var p: Component? = child
        while (p != null) {
            if (p === ancestor) return true
            p = p.parent
        }
        return false
    }
}
