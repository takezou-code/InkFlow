import 'katex/dist/katex.min.css';
import './aiStyles.css';
import { renderFlowDoc } from '../flow/renderFlowDoc';
import { applyForcedThemeAi } from './themeOverrideAi';
import { stripEditBlocks } from './editBlocks';
import { parseReasoning, toolIcon, type ActivityEntry } from './reasoning';

/** 原生 AI 面板送進來的訊息形狀（與 LocalAiPanel 的 JSON 一致）。 */
interface AiMessage {
  id: string;
  role: 'user' | 'assistant';
  content: string;
  reasoning?: string;
  streaming?: boolean;
  error?: string | null;
  kind?: 'chat' | 'edit' | 'summary';
  applied?: boolean;
}

declare global {
  interface Window {
    aiChat?: {
      setAll(json: string): void;
      upsert(json: string): void;
      setEmptyHint(text: string): void;
    };
    aiChatBridge?: {
      copy(text: string): void;
      action(id: string, action: string): void;
      ready(): void;
    };
  }
}

applyForcedThemeAi();

// 原生端把主題重點色帶進來（?accent=RRGGBB）：使用者氣泡與執行中指示跟著同一個變數。
const accentParam = new URLSearchParams(location.search).get('accent');
if (accentParam && /^[0-9a-fA-F]{6}$/.test(accentParam)) {
  const r = parseInt(accentParam.slice(0, 2), 16);
  const g = parseInt(accentParam.slice(2, 4), 16);
  const b = parseInt(accentParam.slice(4, 6), 16);
  const root = document.documentElement.style;
  root.setProperty('--ai-accent', `#${accentParam}`);
  root.setProperty('--ai-accent-soft', `rgba(${r}, ${g}, ${b}, 0.16)`);
  root.setProperty('--ai-accent-muted', `rgba(${r}, ${g}, ${b}, 0.28)`);
}

const CHROME = new URLSearchParams(location.search).get('chrome') === 'native';
if (CHROME) document.body.dataset.chrome = 'native';

const transcript = document.getElementById('transcript');
if (!transcript) throw new Error('ai.html 缺少 #transcript');

const store = new Map<string, AiMessage>();

// 訊息 ⋯ 的小浮層選單（貼著按鈕／長按位置，不跳全螢幕對話框）；同一時間只開一個。
// 用 position: fixed 掛在 body，靠 viewport 邊界夾住，靠右的使用者訊息也不會跑出螢幕。
let openPopMenu: HTMLElement | null = null;
function closePopMenu(): void {
  openPopMenu?.remove();
  openPopMenu = null;
}
document.addEventListener(
  'pointerdown',
  (ev) => {
    if (!openPopMenu) return;
    const t = ev.target as HTMLElement;
    if (openPopMenu.contains(t) || t.closest('.ai-more')) return;
    closePopMenu();
  },
  true
);
document.addEventListener('scroll', () => closePopMenu(), true);

function showToast(text: string): void {
  const old = document.querySelector('.ai-toast');
  old?.remove();
  const toast = document.createElement('div');
  toast.className = 'ai-toast';
  toast.textContent = text;
  document.body.appendChild(toast);
  window.setTimeout(() => {
    toast.classList.add('out');
    window.setTimeout(() => toast.remove(), 180);
  }, 1300);
}

function buildPopMenu(m: AiMessage): HTMLElement {
  const menu = document.createElement('div');
  menu.className = 'ai-popmenu';
  menu.dataset.forId = m.id;
  const items: Array<{ label: string; danger?: boolean; run: () => void }> = [];
  const bridge = (fn: () => void) => () => {
    try {
      fn();
    } catch {
      // 原生橋不存在時不做事（dev 瀏覽器）。
    }
  };
  if (m.content && m.kind !== 'summary') {
    items.push({
      label: '複製',
      run: bridge(() => {
        window.aiChatBridge?.copy(m.content);
        showToast('已複製');
      }),
    });
  }
  if (m.role === 'assistant' && m.kind !== 'edit' && (m.content || m.error)) {
    items.push({ label: '重新生成', run: bridge(() => window.aiChatBridge?.action(m.id, 'regen')) });
    if (m.content) {
      items.push({ label: '寫入 Flow', run: bridge(() => window.aiChatBridge?.action(m.id, 'append')) });
    }
  }
  items.push({
    label: '刪除這則訊息',
    danger: true,
    run: bridge(() => window.aiChatBridge?.action(m.id, 'delete')),
  });
  for (const item of items) {
    const b = document.createElement('button');
    b.type = 'button';
    b.className = 'ai-popitem' + (item.danger ? ' danger' : '');
    b.textContent = item.label;
    b.addEventListener('click', () => {
      closePopMenu();
      item.run();
    });
    menu.appendChild(b);
  }
  return menu;
}

/** 打開錨定在按鈕（anchor）或長按點（point）旁邊的小浮層。 */
function openPopMenuFor(
  m: AiMessage,
  anchor?: { rect: DOMRect },
  point?: { x: number; y: number }
): void {
  closePopMenu();
  document.querySelectorAll('.ai-more.open').forEach((b) => b.classList.remove('open'));
  const menu = buildPopMenu(m);
  document.body.appendChild(menu);
  const mw = menu.offsetWidth;
  const mh = menu.offsetHeight;
  let left: number;
  let top: number;
  if (anchor) {
    left = anchor.rect.right - mw;
    top = anchor.rect.bottom + 6;
  } else {
    const x = point?.x ?? window.innerWidth / 2;
    const y = point?.y ?? window.innerHeight / 2;
    left = x - mw / 2;
    top = y + (y > window.innerHeight * 0.65 ? -mh - 10 : 10);
  }
  const margin = 8;
  left = Math.max(margin, Math.min(left, window.innerWidth - mw - margin));
  top = Math.max(margin, Math.min(top, window.innerHeight - mh - margin));
  menu.style.left = `${Math.round(left)}px`;
  menu.style.top = `${Math.round(top)}px`;
  openPopMenu = menu;
}
let emptyHint = '問 AI 任何問題；回覆可以寫入這份 Flow 文件。';

// ── 逐字稿渲染 ──────────────────────────────────────────────────────────
// 訊息元素只建立一次，之後原地更新（upsert 不再整塊 replaceWith）：
// 整塊換掉會讓 CSS 動畫（思考 shimmer、工具轉圈）每次更新都重啟，看起來像卡住；
// 原地更新也省掉每個 token 重建整棵 DOM 的成本。

const ICONS: Record<string, string> = {
  sparkle:
    '<svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.4" stroke-linejoin="round" aria-hidden="true"><path d="M8 1.9 9.35 6.1 13.6 7.45 9.35 8.8 8 13 6.65 8.8 2.4 7.45 6.65 6.1Z"/><path d="M12.6 10.8l.45 1.25 1.25.45-1.25.45-.45 1.25-.45-1.25-1.25-.45 1.25-.45Z"/></svg>',
  tool:
    '<svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M2.8 4.4 6 8l-3.2 3.6"/><path d="M8.4 11.6h4.8"/></svg>',
  search:
    '<svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" aria-hidden="true"><circle cx="7" cy="7" r="4.2"/><path d="m10.2 10.2 3 3"/></svg>',
  read:
    '<svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.4" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M4 1.8h5.2L12.2 5v9.2H4z"/><path d="M9.2 1.8V5h3"/><path d="M6 8h4.4M6 10.6h4.4"/></svg>',
  list:
    '<svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" aria-hidden="true"><path d="M6 4h7M6 8h7M6 12h7"/><circle cx="3.2" cy="4" r=".9" fill="currentColor" stroke="none"/><circle cx="3.2" cy="8" r=".9" fill="currentColor" stroke="none"/><circle cx="3.2" cy="12" r=".9" fill="currentColor" stroke="none"/></svg>',
  edit:
    '<svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.4" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M11.2 2.2 13.8 4.8 5.4 13.2 2.2 13.8l.6-3.2z"/></svg>',
  create:
    '<svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" aria-hidden="true"><path d="M8 3.2v9.6M3.2 8h9.6"/></svg>',
  check:
    '<svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m3.2 8.4 3 3 6.6-6.8"/></svg>',
  x:
    '<svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" aria-hidden="true"><path d="m4 4 8 8M12 4l-8 8"/></svg>',
  warn:
    '<svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.4" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M8 2.2 14 13H2z"/><path d="M8 6.4v3.2"/><path d="M8 11.6h.01"/></svg>',
  chevron:
    '<svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m4.4 6.2 3.6 3.6 3.6-3.6"/></svg>',
};

function ico(name: string): HTMLElement {
  const span = document.createElement('span');
  span.className = 'ai-ico';
  span.innerHTML = ICONS[name] ?? ICONS.tool;
  return span;
}

function setText(el: HTMLElement, text: string): void {
  if (el.textContent !== text) el.textContent = text;
}

// 氣泡內固定順序：活動卡 → 前情提要 → 正文 → 錯誤。用 data-part 定位，
// 新增區塊時插在正確位置，不動到既有節點（動畫才不會重啟）。
const PART_ORDER = ['activity', 'summary', 'body', 'error'] as const;
type PartName = (typeof PART_ORDER)[number];

function partOf(bubble: HTMLElement, name: PartName): HTMLElement | null {
  return bubble.querySelector(`:scope > [data-part="${name}"]`);
}

function insertPart(bubble: HTMLElement, el: HTMLElement, name: PartName): void {
  el.dataset.part = name;
  const idx = PART_ORDER.indexOf(name);
  let before: Element | null = null;
  for (const later of PART_ORDER.slice(idx + 1)) {
    const found = bubble.querySelector(`:scope > [data-part="${later}"]`);
    if (found) {
      before = found;
      break;
    }
  }
  bubble.insertBefore(el, before);
}

/**
 * 「思考／工具」活動卡：一個 `<details>`，內容是依原文順序排的
 * 思考段落＋工具時間軸。元素原地更新，所以執行中的 shimmer／轉圈不會被打斷。
 */
function createActivity(): HTMLDetailsElement {
  const d = document.createElement('details');
  d.className = 'ai-activity in';
  d.innerHTML =
    '<summary class="ai-activity-head">' +
    '<span class="ai-activity-ico"></span>' +
    '<span class="ai-activity-title"></span>' +
    '<span class="ai-activity-meta"></span>' +
    '<span class="ai-activity-elapsed"></span>' +
    '<span class="ai-activity-dots"><i></i><i></i><i></i></span>' +
    `<span class="ai-activity-chev">${ICONS.chevron}</span>` +
    '</summary>' +
    '<div class="ai-activity-body"></div>';
  return d;
}

/** 程式化開合：記下我設定的狀態，之後 open 與它不同就代表是使用者自己動的。 */
function setActivityOpen(d: HTMLDetailsElement, open: boolean): void {
  d.dataset.autoOpen = open ? '1' : '0';
  if (d.open !== open) d.open = open;
}

function syncActivity(bubble: HTMLElement, m: AiMessage): void {
  const parsed = parseReasoning(m.reasoning ?? '');
  // 還在串流且（還沒有正文或工具還在跑）就算進行中：
  // 工具跑完、模型正在 compose 回答的那段空白，也要看起來「還在動」。
  const live = !!m.streaming && (!m.content || parsed.running);

  let d = partOf(bubble, 'activity') as HTMLDetailsElement | null;
  if (!d) {
    d = createActivity();
    insertPart(bubble, d, 'activity');
    // 從歷史載入的完成訊息：只有工具步驟才預設展開，純思考收起來。
    setActivityOpen(d, live || parsed.toolCount > 0);
  }

  // 使用者自己收合／展開過就尊重他，之後不再自動開合。
  const auto = d.dataset.autoOpen;
  if (auto !== undefined && (d.open ? '1' : '0') !== auto) d.dataset.userToggled = '1';
  const toggled = d.dataset.userToggled === '1';

  const wasLive = d.dataset.live === '1';
  if (live && !wasLive && !toggled) setActivityOpen(d, true);
  // 跑完的純思考收起來，逐字稿才不會被長長的思考塞爆；有工具步驟則留著當紀錄。
  if (!live && wasLive && !toggled && parsed.toolCount === 0) setActivityOpen(d, false);
  d.dataset.live = live ? '1' : '0';
  if (live) {
    if (!d.dataset.start) d.dataset.start = String(Date.now());
  } else {
    delete d.dataset.start;
  }

  d.classList.toggle('live', live);
  d.classList.toggle('has-steps', parsed.toolCount > 0);

  const iconSlot = d.querySelector('.ai-activity-ico') as HTMLElement;
  const iconName = parsed.toolCount > 0 ? 'tool' : 'sparkle';
  if (iconSlot.dataset.icon !== iconName) {
    iconSlot.dataset.icon = iconName;
    iconSlot.innerHTML = ICONS[iconName];
  }
  setText(
    d.querySelector('.ai-activity-title') as HTMLElement,
    parsed.toolCount > 0 ? (live ? '執行工具' : '工具步驟') : live ? '思考中' : '思考過程'
  );
  setText(
    d.querySelector('.ai-activity-meta') as HTMLElement,
    parsed.toolCount > 0 ? `${parsed.toolCount} 步` : ''
  );

  syncActivityBody(
    d.querySelector('.ai-activity-body') as HTMLElement,
    parsed.entries,
    live,
    parsed.running
  );
}

function syncActivityBody(
  body: HTMLElement,
  entries: ActivityEntry[],
  live: boolean,
  running: boolean
): void {
  for (let i = 0; i < entries.length; i++) {
    const e = entries[i];
    // 步驟用標籤當 key：結果到達時標籤不變 → 同一個節點原地補結果，轉圈不會重啟。
    const sig = e.kind === 'tool' ? `tool:${e.label}` : e.kind;
    let row = body.children[i] as HTMLElement | undefined;
    if (!row || row.dataset.sig !== sig) {
      const fresh = createActivityRow(e);
      fresh.dataset.sig = sig;
      if (row) row.replaceWith(fresh);
      else body.appendChild(fresh);
    } else {
      updateActivityRow(row, e);
    }
  }
  // 工具都跑完、模型還在想下一步／寫答案：補一列會呼吸的「等待模型」，
  // 否則卡片在幾十秒的空白裡看起來像死掉了。
  const wantsPending = live && !running && entries.length > 0;
  if (wantsPending) {
    const row = body.children[entries.length] as HTMLElement | undefined;
    if (!row || !row.classList.contains('ai-pending')) {
      row?.remove();
      body.appendChild(createPendingRow());
    }
  }
  const total = entries.length + (wantsPending ? 1 : 0);
  while (body.children.length > total) body.lastElementChild!.remove();
  // 執行中內容只會往後長：貼底讓最新一步永遠可見。
  if (live) body.scrollTop = body.scrollHeight;
}

function createPendingRow(): HTMLElement {
  const row = document.createElement('div');
  row.className = 'ai-pending';
  row.innerHTML =
    '<span class="ai-pending-dots"><i></i><i></i><i></i></span>' +
    '<span>等待模型回覆…</span>';
  return row;
}

function createActivityRow(e: ActivityEntry): HTMLElement {
  if (e.kind === 'thought') {
    const p = document.createElement('div');
    p.className = 'ai-thought';
    p.textContent = e.text;
    return p;
  }
  if (e.kind === 'warn') {
    const w = document.createElement('div');
    w.className = 'ai-warn';
    w.append(ico('warn'));
    const t = document.createElement('span');
    t.className = 'ai-warn-text';
    t.textContent = e.text;
    w.appendChild(t);
    return w;
  }
  const row = document.createElement('div');
  row.className = 'ai-tool in';
  row.innerHTML =
    '<span class="ai-tool-node"></span>' +
    '<div class="ai-tool-main"><div class="ai-tool-label"></div></div>';
  updateActivityRow(row, e);
  return row;
}

function updateActivityRow(row: HTMLElement, e: ActivityEntry): void {
  if (e.kind === 'thought') {
    setText(row, e.text);
    return;
  }
  if (e.kind === 'warn') {
    const t = row.querySelector('.ai-warn-text');
    if (t) setText(t as HTMLElement, e.text);
    return;
  }

  const outcome = e.outcome;
  row.classList.toggle('running', !outcome);
  row.classList.toggle('done', !!outcome?.ok);
  row.classList.toggle('fail', !!outcome && !outcome.ok);

  const node = row.querySelector('.ai-tool-node') as HTMLElement;
  const nodeSig = outcome ? (outcome.ok ? 'ok' : 'fail') : 'run';
  if (node.dataset.sig !== nodeSig) {
    node.dataset.sig = nodeSig;
    node.replaceChildren();
    if (outcome) {
      node.appendChild(ico(outcome.ok ? 'check' : 'x'));
    } else {
      const spin = document.createElement('span');
      spin.className = 'ai-spin';
      node.appendChild(spin);
    }
  }

  const label = row.querySelector('.ai-tool-label') as HTMLElement;
  label.hidden = !e.label;
  if (e.label && label.dataset.text !== e.label) {
    label.dataset.text = e.label;
    label.replaceChildren(ico(toolIcon(e.label)), document.createTextNode(e.label));
  }

  let out = row.querySelector('.ai-tool-out') as HTMLElement | null;
  if (!outcome) {
    out?.remove();
    return;
  }
  if (!out) {
    out = document.createElement('div');
    out.className = 'ai-tool-out';
    (row.querySelector('.ai-tool-main') as HTMLElement).appendChild(out);
  }
  out.classList.toggle('fail', !outcome.ok);
  const outSig = `${outcome.ok}:${outcome.text}`;
  if (out.dataset.sig !== outSig) {
    out.dataset.sig = outSig;
    out.replaceChildren(
      ico(outcome.ok ? 'check' : 'x'),
      document.createTextNode(outcome.text)
    );
  }
}

function syncSummary(bubble: HTMLElement, m: AiMessage): void {
  let d = partOf(bubble, 'summary') as HTMLDetailsElement | null;
  if (!d) {
    d = document.createElement('details');
    d.className = 'ai-note ai-summary';
    d.innerHTML = '<summary>前情提要（已自動整理）</summary><div class="ai-note-body"></div>';
    insertPart(bubble, d, 'summary');
  }
  setText(d.querySelector('.ai-note-body') as HTMLElement, m.content);
}

function syncBody(bubble: HTMLElement, m: AiMessage): void {
  let body = partOf(bubble, 'body');
  if (!body) {
    body = document.createElement('div');
    insertPart(bubble, body, 'body');
  }

  if (m.role === 'user') {
    body.className = 'ai-body ai-plain';
    setText(body, m.content);
    return;
  }

  if (m.kind === 'edit') {
    const sig = `edit:${m.applied}:${m.content}`;
    if (body.dataset.sig === sig) return;
    body.dataset.sig = sig;
    body.className = 'ai-body ai-edit';
    body.replaceChildren();
    const note = document.createElement('div');
    note.className = 'ai-edit-note';
    note.textContent = m.applied
      ? '編輯提案（已套用）— 長按可撤回'
      : '編輯提案 — 已攤在文件上（紅刪綠增），可逐段採用';
    body.appendChild(note);
    if (!m.applied) {
      // 預覽被放棄／離開過預覽：從逐字稿一鍵回到文件上的 inline diff。
      const preview = document.createElement('button');
      preview.type = 'button';
      preview.className = 'ai-retry';
      preview.textContent = '預覽編輯';
      preview.addEventListener('click', (ev) => {
        ev.stopPropagation();
        try {
          window.aiChatBridge?.action(m.id, 'preview');
        } catch {
          // dev 瀏覽器沒有原生橋。
        }
      });
      body.appendChild(preview);
    }
    // 對話模式可能「說明＋區塊」混著回；區塊由提案卡呈現，這裡只留說明。
    const prose = stripEditBlocks(m.content);
    if (prose) {
      const details = document.createElement('details');
      details.className = 'ai-note';
      const summary = document.createElement('summary');
      summary.textContent = 'AI 說明';
      const proseBody = document.createElement('div');
      proseBody.className = 'ai-body md ai-note-body';
      proseBody.innerHTML = renderFlowDoc(prose).html;
      details.append(summary, proseBody);
      body.appendChild(details);
    }
    return;
  }

  // 已有過程（活動卡）時不再顯示骨架，避免同時兩個「進行中」區塊。
  const working = !m.content && !!m.streaming && !(m.reasoning ?? '').trim();
  body.className =
    'ai-body md' +
    (m.streaming && m.content ? ' ai-streaming' : '') +
    (working ? ' ai-working' : '');
  // Markdown 只在內容真的變了才重算（過程更新不該重跑整份 renderFlowDoc）。
  // working 也放進 key：停止後（streaming=false、沒有內容）要能從骨架換回空白。
  const mdSig = `${m.content}|${working ? 'w' : ''}`;
  if (body.dataset.md !== mdSig) {
    body.dataset.md = mdSig;
    if (m.content) {
      body.innerHTML = renderFlowDoc(m.content).html;
    } else if (working) {
      body.innerHTML =
        '<span class="ai-working-orb"></span>' +
        '<span class="ai-working-text">正在思考…</span>' +
        '<span class="ai-working-bars"><i></i><i></i><i></i></span>';
    } else {
      body.textContent = '';
    }
  }
}

function syncError(bubble: HTMLElement, m: AiMessage): void {
  let err = partOf(bubble, 'error');
  if (!m.error) {
    err?.remove();
    return;
  }
  if (!err) {
    err = document.createElement('div');
    err.className = 'ai-error';
    insertPart(bubble, err, 'error');
  }
  const sig = `${m.role}:${m.error}`;
  if (err.dataset.sig === sig) return;
  err.dataset.sig = sig;
  err.replaceChildren();
  const text = document.createElement('div');
  text.className = 'ai-error-text';
  text.textContent = `錯誤：${m.error}`;
  err.appendChild(text);
  if (m.role === 'assistant') {
    // 生成失敗（502、逾時、空回覆…）時最顯眼的操作就是重試：
    // 一顆大的主色按鈕直接接回原生的 regen（重新送上一則使用者訊息）。
    const retry = document.createElement('button');
    retry.type = 'button';
    retry.className = 'ai-retry';
    retry.dataset.action = 'retry';
    retry.setAttribute('aria-label', '重試');
    const iconEl = document.createElement('span');
    iconEl.className = 'ai-retry-icon';
    iconEl.setAttribute('aria-hidden', 'true');
    iconEl.textContent = '↻';
    const label = document.createElement('span');
    label.textContent = '重試';
    retry.append(iconEl, label);
    retry.addEventListener('click', (ev) => {
      ev.stopPropagation();
      if (retry.disabled) return;
      retry.disabled = true;
      retry.classList.add('busy');
      label.textContent = '重試中…';
      try {
        window.aiChatBridge?.action(m.id, 'regen');
      } catch {
        // dev 瀏覽器沒有原生橋。
      }
      // 原生端若沒接走（例如當下還在送別則），按鈕要能再按，不能卡死。
      window.setTimeout(() => {
        if (!retry.isConnected) return;
        retry.disabled = false;
        retry.classList.remove('busy');
        label.textContent = '重試';
      }, 1200);
    });
    err.appendChild(retry);
  }
}

function syncMore(el: HTMLElement, m: AiMessage): void {
  const want = m.role === 'assistant' && m.kind !== 'edit' && !!m.content && !m.streaming;
  let more = el.querySelector(':scope > .ai-more') as HTMLButtonElement | null;
  if (!want) {
    more?.remove();
    return;
  }
  if (more) return;
  more = document.createElement('button');
  more.type = 'button';
  more.className = 'ai-more';
  more.setAttribute('aria-label', '更多操作');
  for (let i = 0; i < 3; i++) {
    const dot = document.createElement('span');
    dot.className = 'dot';
    more.appendChild(dot);
  }
  more.addEventListener('click', (ev) => {
    ev.stopPropagation();
    // 訊息內容會原地更新：每次點擊都從 store 拿最新版本，不用建立時的舊快照。
    const cur = store.get(el.dataset.id ?? '');
    if (!cur) return;
    if (openPopMenu?.dataset.forId === cur.id) {
      closePopMenu();
      more!.classList.remove('open');
      return;
    }
    openPopMenuFor(cur, { rect: more!.getBoundingClientRect() });
    more!.classList.add('open');
  });
  el.appendChild(more);
}

/** 把一個訊息模型同步進既有的 DOM（可重複呼叫、idempotent）。 */
function patchMessage(el: HTMLElement, m: AiMessage): void {
  const entering = el.classList.contains('enter');
  el.className =
    `ai-msg ${m.role}` +
    (m.kind === 'edit' ? ' edit' : '') +
    (m.kind === 'summary' ? ' summary' : '') +
    (entering ? ' enter' : '');
  const bubble = el.querySelector(':scope > .ai-bubble') as HTMLElement;

  if (m.role === 'assistant' && m.reasoning) {
    syncActivity(bubble, m);
  } else {
    partOf(bubble, 'activity')?.remove();
  }

  if (m.kind === 'summary') {
    syncSummary(bubble, m);
    partOf(bubble, 'body')?.remove();
    partOf(bubble, 'error')?.remove();
    el.querySelector(':scope > .ai-more')?.remove();
    return;
  }
  partOf(bubble, 'summary')?.remove();
  syncBody(bubble, m);
  syncError(bubble, m);
  syncMore(el, m);
}

function messageElement(m: AiMessage, animateEnter = false): HTMLElement {
  const el = document.createElement('div');
  el.dataset.id = m.id;
  if (animateEnter) {
    el.classList.add('enter');
    // 進場動畫只播一次；之後的原地更新不再帶這個 class。
    window.setTimeout(() => el.classList.remove('enter'), 260);
  }
  const bubble = document.createElement('div');
  bubble.className = 'ai-bubble';
  el.appendChild(bubble);
  if (m.kind !== 'summary') attachMessageMenu(el);
  patchMessage(el, m);
  return el;
}

/**
 * 長按（或滑鼠右鍵）直接在訊息旁開同一套錨定小浮層（不再叫原生全螢幕對話框）。
 *
 * Android WebView 對純文字的長按通常只會進入選取模式、不一定送 `contextmenu`，
 * 所以另外用 pointer 計時器偵測；兩條路徑用時間戳去重，避免同一個長按跳兩次選單。
 * 訊息會原地更新，所以選單開啟時才從 store 取最新內容。
 */
function attachMessageMenu(el: HTMLElement): void {
  let timer: number | undefined;
  let startX = 0;
  let startY = 0;
  let lastMenuAt = 0;

  const cancel = () => {
    if (timer !== undefined) {
      window.clearTimeout(timer);
      timer = undefined;
    }
  };

  const openMenu = (px: number, py: number) => {
    cancel();
    const now = Date.now();
    if (now - lastMenuAt < 800) return;
    lastMenuAt = now;
    const m = store.get(el.dataset.id ?? '');
    if (!m) return;
    openPopMenuFor(m, undefined, { x: px, y: py });
  };

  const isInteractive = (target: EventTarget | null): boolean =>
    target instanceof HTMLElement && target.closest('button, summary, a, input, textarea') !== null;

  el.addEventListener('pointerdown', (e) => {
    if (isInteractive(e.target)) return;
    if (e.pointerType === 'mouse' && e.button !== 0) return;
    startX = e.clientX;
    startY = e.clientY;
    cancel();
    timer = window.setTimeout(() => openMenu(startX, startY), 480);
  });
  el.addEventListener('pointermove', (e) => {
    if (timer === undefined) return;
    if (Math.hypot(e.clientX - startX, e.clientY - startY) > 14) cancel();
  });
  el.addEventListener('pointerup', cancel);
  el.addEventListener('pointercancel', cancel);
  el.addEventListener('pointerleave', cancel);
  el.addEventListener('contextmenu', (e) => {
    if (isInteractive(e.target)) return;
    e.preventDefault();
    openMenu(e.clientX, e.clientY);
  });
}

/** 貼到最底；KaTeX／字體／圖片是非同步排版，高度會晚一步才確定，所以補幾個時間點再貼一次。 */
function stickToBottom(): void {
  const jump = () => {
    if (transcript) transcript.scrollTop = transcript.scrollHeight;
  };
  requestAnimationFrame(() => {
    jump();
    requestAnimationFrame(jump);
  });
  window.setTimeout(jump, 120);
  window.setTimeout(jump, 400);
}

function renderAll(): void {
  transcript!.innerHTML = '';
  if (store.size === 0) {
    const hint = document.createElement('div');
    hint.className = 'ai-empty';
    hint.textContent = emptyHint;
    transcript!.appendChild(hint);
    return;
  }
  for (const m of store.values()) transcript!.appendChild(messageElement(m, false));
  // 面板展開＝重送 setAll：一律回到對話最下方，不保留上次讀到一半的位置。
  stickToBottom();
}

function parseMessage(json: string): AiMessage | null {
  try {
    const raw = JSON.parse(json);
    if (!raw || typeof raw !== 'object') return null;
    const id = String(raw.id ?? '');
    if (!id) return null;
    return {
      id,
      role: raw.role === 'user' ? 'user' : 'assistant',
      content: String(raw.content ?? ''),
      reasoning: String(raw.reasoning ?? ''),
      streaming: !!raw.streaming,
      error: raw.error ? String(raw.error) : null,
      kind:
        raw.kind === 'edit' ? 'edit' : raw.kind === 'summary' ? 'summary' : 'chat',
      applied: !!raw.applied,
    };
  } catch {
    return null;
  }
}

// 活動卡計時：每秒只改文字節點。活動卡原地更新，所以計時不會被 upsert 重置。
window.setInterval(() => {
  document.querySelectorAll<HTMLElement>('.ai-activity.live').forEach((d) => {
    const start = Number(d.dataset.start ?? 0);
    const label = d.querySelector('.ai-activity-elapsed');
    if (!start || !label) return;
    const sec = Math.max(0, Math.floor((Date.now() - start) / 1000));
    const text = sec >= 60 ? `${Math.floor(sec / 60)}m ${sec % 60}s` : `${sec}s`;
    if (label.textContent !== text) label.textContent = text;
  });
}, 1000);

window.aiChat = {
  setAll(json: string): void {
    store.clear();
    try {
      const list = JSON.parse(json);
      if (Array.isArray(list)) {
        for (const raw of list) {
          const id = String(raw?.id ?? '');
          if (!id) continue;
          store.set(id, {
            id,
            role: raw.role === 'user' ? 'user' : 'assistant',
            content: String(raw.content ?? ''),
            reasoning: String(raw.reasoning ?? ''),
            streaming: !!raw.streaming,
            error: raw.error ? String(raw.error) : null,
            kind:
              raw.kind === 'edit' ? 'edit' : raw.kind === 'summary' ? 'summary' : 'chat',
            applied: !!raw.applied,
          });
        }
      }
    } catch {
      // 壞資料當成空對話，不讓整個 WebView 白掉。
    }
    renderAll();
  },
  upsert(json: string): void {
    const m = parseMessage(json);
    if (!m) return;
    store.set(m.id, m);
    const existing = transcript!.querySelector(
      `[data-id="${CSS.escape(m.id)}"]`
    ) as HTMLElement | null;
    if (!existing) {
      transcript!.querySelector('.ai-empty')?.remove();
      transcript!.appendChild(messageElement(m, true));
      stickToBottom();
      return;
    }
    // 貼底判斷要在更新前量：更新後內容變高，距離會被誤判成「使用者在往上讀」。
    const nearBottom =
      transcript!.scrollHeight - transcript!.scrollTop - transcript!.clientHeight < 80;
    patchMessage(existing, m);
    if (nearBottom) stickToBottom();
  },
  setEmptyHint(text: string): void {
    emptyHint = text;
    if (store.size === 0) renderAll();
  },
};

// 原生端會排隊送 setAll；ready 之後才補送，避免 WebView 還沒載入就 evaluate。
try {
  window.aiChatBridge?.ready();
} catch {
  // dev 瀏覽器沒有原生橋。
}
