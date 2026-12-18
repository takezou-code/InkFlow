package com.vic.inkflow.flowshell

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** 分頁列：書庫固定在最前，文件分頁可關。 */
@Composable
fun TabStrip(
    tabs: List<WorkspaceTab>,
    activeId: String,
    onActivate: (String) -> Unit,
    onClose: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(40.dp)
            .background(MaterialTheme.colorScheme.surface)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        for (tab in tabs) {
            TabChip(
                tab = tab,
                selected = tab.id == activeId,
                onActivate = { onActivate(tab.id) },
                onClose = { onClose(tab.id) }
            )
            Spacer(Modifier.width(4.dp))
        }
    }
}

@Composable
private fun TabChip(
    tab: WorkspaceTab,
    selected: Boolean,
    onActivate: () -> Unit,
    onClose: () -> Unit
) {
    val bg by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent,
        label = "tab-bg"
    )
    Row(
        modifier = Modifier
            .height(30.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .clickable(onClick = onActivate)
            .padding(start = 10.dp, end = if (tab.closable) 2.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = tabIcon(tab.kind),
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = if (selected) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.width(6.dp))
        if (tab.dirty) {
            Box(
                Modifier
                    .size(6.dp)
                    .background(MaterialTheme.colorScheme.primary, CircleShape)
            )
            Spacer(Modifier.width(5.dp))
        }
        Text(
            text = tab.title,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 180.dp)
        )
        if (tab.closable) {
            IconButton(onClick = onClose, modifier = Modifier.size(22.dp)) {
                Icon(
                    Icons.Filled.Close, contentDescription = "關閉分頁",
                    modifier = Modifier.size(12.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** 側欄：導航＋開啟中的文件＋主題／版本。 */
@Composable
fun ShellSidebar(
    visible: Boolean,
    tabs: List<WorkspaceTab>,
    activeId: String,
    dark: Boolean,
    onActivate: (String) -> Unit,
    onClose: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenAi: () -> Unit,
    onToggleTheme: () -> Unit,
    /** 書庫內頁導航（home／folders／favorites／trash），由網頁執行。 */
    onLibraryNav: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val width by animateDpAsState(if (visible) 216.dp else 0.dp, label = "sidebar-width")
    Box(modifier.width(width).fillMaxHeight().clipToBounds()) {
        if (width > 1.dp) {
            Column(
                Modifier
                    .width(216.dp)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 10.dp, vertical = 12.dp)
            ) {
                Text(
                    "InkFlow Flow",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
                Spacer(Modifier.height(8.dp))
                NavItem(Icons.Filled.Home, "首頁", activeId == WorkspaceState.LIBRARY_TAB_ID) {
                    onActivate(WorkspaceState.LIBRARY_TAB_ID)
                    onLibraryNav("home")
                }
                NavItem(Icons.Filled.Folder, "資料夾", false) {
                    onActivate(WorkspaceState.LIBRARY_TAB_ID)
                    onLibraryNav("folders")
                }
                NavItem(Icons.Filled.Star, "收藏", false) {
                    onActivate(WorkspaceState.LIBRARY_TAB_ID)
                    onLibraryNav("favorites")
                }
                NavItem(Icons.Filled.Delete, "垃圾桶", false) {
                    onActivate(WorkspaceState.LIBRARY_TAB_ID)
                    onLibraryNav("trash")
                }
                Spacer(Modifier.height(6.dp))
                NavItem(Icons.Filled.SmartToy, "AI", false, onOpenAi)
                NavItem(Icons.Filled.Settings, "設定", false, onOpenSettings)

                Spacer(Modifier.height(14.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                Spacer(Modifier.height(10.dp))
                Text(
                    "開啟的文件",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp)
                )
                Spacer(Modifier.height(4.dp))
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    for (tab in tabs.filter { it.closable }) {
                        OpenDocRow(tab, tab.id == activeId, { onActivate(tab.id) }, { onClose(tab.id) })
                    }
                    if (tabs.none { it.closable }) {
                        Text(
                            "尚未開啟文件",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                Spacer(Modifier.height(6.dp))
                NavItem(if (dark) Icons.Filled.LightMode else Icons.Filled.DarkMode,
                    if (dark) "淺色主題" else "深色主題", false, onToggleTheme)
                Text(
                    "InkFlow Flow 1.0.0",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
        }
    }
}

@Composable
private fun NavItem(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    val bg by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent,
        label = "nav-bg"
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(34.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            icon, contentDescription = null, modifier = Modifier.size(16.dp),
            tint = if (selected) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.width(10.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = if (selected) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun OpenDocRow(
    tab: WorkspaceTab,
    selected: Boolean,
    onActivate: () -> Unit,
    onClose: () -> Unit
) {
    val bg by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent,
        label = "doc-bg"
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(30.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(bg)
            .clickable(onClick = onActivate)
            .padding(start = 8.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            tabIcon(tab.kind), contentDescription = null, modifier = Modifier.size(13.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.width(8.dp))
        if (tab.dirty) {
            Box(
                Modifier
                    .size(6.dp)
                    .background(MaterialTheme.colorScheme.primary, CircleShape)
            )
            Spacer(Modifier.width(5.dp))
        }
        Text(
            tab.title,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        IconButton(onClick = onClose, modifier = Modifier.size(20.dp)) {
            Icon(
                Icons.Filled.Close, contentDescription = "關閉",
                modifier = Modifier.size(11.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** 底部狀態列：誠實顯示現在知道的狀態，不假造「已存檔」。 */
@Composable
fun StatusBar(
    active: WorkspaceTab?,
    tabCount: Int,
    dark: Boolean,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(24.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            active?.let { "${it.title} · ${kindLabel(it.kind)}" } ?: "書庫",
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            "$tabCount 個分頁 · ${if (dark) "深色" else "淺色"} · InkFlow Flow",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

// ───────────────────────── 選單列 ─────────────────────────

data class ShellMenuItem(val label: String, val onClick: () -> Unit)

/** null＝分隔線。 */
data class ShellMenu(val title: String, val items: List<ShellMenuItem?>)

/**
 * 自製選單列。
 *
 * 為什麼不用 Compose Desktop 的 `MenuBar`：它底層是 AWT 原生選單，
 * 在 Windows 永遠是系統淺色（實測 #FFFFFF），與深色殼完全不搭，也無法換色。
 * 這裡用 Material3 DropdownMenu，顏色自然跟隨 MaterialTheme。
 */
@Composable
fun ShellMenuBar(menus: List<ShellMenu>, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf<String?>(null) }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(30.dp)
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        for (menu in menus) {
            Box {
                Text(
                    menu.title,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { open = if (open == menu.title) null else menu.title }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
                DropdownMenu(
                    expanded = open == menu.title,
                    onDismissRequest = { open = null }
                ) {
                    for (item in menu.items) {
                        if (item == null) {
                            HorizontalDivider()
                        } else {
                            DropdownMenuItem(
                                text = {
                                    Text(item.label, style = MaterialTheme.typography.bodyMedium)
                                },
                                onClick = {
                                    open = null
                                    item.onClick()
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun tabIcon(kind: TabKind): ImageVector = when (kind) {
    TabKind.LIBRARY -> Icons.Filled.Home
    TabKind.FLOW -> Icons.AutoMirrored.Filled.Article
    TabKind.PDF -> Icons.Filled.PictureAsPdf
}

private fun kindLabel(kind: TabKind): String = when (kind) {
    TabKind.LIBRARY -> "書庫"
    TabKind.FLOW -> "Flow"
    TabKind.PDF -> "PDF"
}
