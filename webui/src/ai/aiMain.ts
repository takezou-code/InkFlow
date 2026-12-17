import 'katex/dist/katex.min.css';
import './aiStyles.css';
import { renderFlowDoc } from '../flow/renderFlowDoc';
import { applyForcedThemeAi } from './themeOverrideAi';
import { stripEditBlocks } from './editBlocks';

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

function messageElement(m: AiMessage, animateEnter = false): HTMLElement {
  const el = document.createElement('div');
  el.className = `ai-msg ${m.role}${m.kind === 'edit' ? ' edit' : ''}${m.kind === 'summary' ? ' summary' : ''}` +
    (animateEnter ? ' enter' : '');
  el.dataset.id = m.id;

  const bubble = document.createElement('div');
  bubble.className = 'ai-bubble';

  if (m.role === 'assistant' && m.reasoning) {
    const details = document.createElement('details');
    details.className = 'ai-reasoning' + (m.streaming && !m.content ? ' live' : '');
    // 工具步驟常駐可見（像 OpenCode）：有步驟列就預設展開，跑完也看得到每一步做了什麼。
    const stepCount = m.reasoning.split('\n').filter((l) => l.startsWith('▸')).length;
    const hasSteps = stepCount > 0;
    if ((m.streaming && !m.content) || hasSteps) details.open = true;
    const summary = document.createElement('summary');
    summary.textContent = hasSteps
      ? m.streaming && !m.content
        ? `執行中…（${stepCount} 步）`
        : `工具步驟（${stepCount}）`
      : m.streaming && !m.content
        ? '思考中…'
        : '思考過程';
    const reasoning = document.createElement('div');
    reasoning.className = 'ai-reasoning-body';
    // 逐行渲染：▸ 呼叫、✓/✗ 結果、⚠ 警告各自成行（原生 agentStepLabel 的前綴契約）。
    for (const line of m.reasoning.split('\n')) {
      if (!line.trim()) continue;
      const row = document.createElement('div');
      if (line.startsWith('▸')) row.className = 'ai-step';
      else if (line.startsWith('✓')) row.className = 'ai-step-result';
      else if (line.startsWith('✗')) row.className = 'ai-step-result fail';
      else if (line.startsWith('⚠')) row.className = 'ai-step-warn';
      row.textContent = line;
      reasoning.appendChild(row);
    }
    details.append(summary, reasoning);
    bubble.appendChild(details);
  }

  if (m.kind === 'summary') {
    // 前情提要：摺疊的系統性筆記，不可刪、不可撤回，也不進歷史（原生端另外送模型）。
    const details = document.createElement('details');
    details.className = 'ai-reasoning ai-summary';
    const label = document.createElement('summary');
    label.textContent = '前情提要（已自動整理）';
    const body = document.createElement('div');
    body.className = 'ai-reasoning-body';
    body.textContent = m.content;
    details.append(label, body);
    bubble.appendChild(details);
    return el;
  }

  if (m.role === 'user') {
    const body = document.createElement('div');
    body.className = 'ai-body ai-plain';
    body.textContent = m.content;
    bubble.appendChild(body);
  } else if (m.kind === 'edit') {
    const note = document.createElement('div');
    note.className = 'ai-edit-note';
    note.textContent = m.applied
      ? '編輯提案（已套用）— 長按可撤回'
      : '編輯提案 — 已攤在文件上（紅刪綠增），可逐段採用';
    bubble.appendChild(note);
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
      bubble.appendChild(preview);
    }
    // 對話模式可能「說明＋區塊」混著回；區塊由提案卡呈現，這裡只留說明。
    const prose = stripEditBlocks(m.content);
    if (prose) {
      const details = document.createElement('details');
      details.className = 'ai-reasoning';
      const summary = document.createElement('summary');
      summary.textContent = 'AI 說明';
      const body = document.createElement('div');
      body.className = 'ai-body md';
      body.innerHTML = renderFlowDoc(prose).html;
      details.append(summary, body);
      bubble.appendChild(details);
    }
  } else {
    const body = document.createElement('div');
    body.className = 'ai-body md' + (m.streaming && m.content ? ' ai-streaming' : '');
    if (m.content) {
      body.innerHTML = renderFlowDoc(m.content).html;
    } else if (m.streaming) {
      body.textContent = '';
      body.classList.add('ai-typing');
    }
    bubble.appendChild(body);
  }

  if (m.error) {
    const err = document.createElement('div');
    err.className = 'ai-error';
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
      const icon = document.createElement('span');
      icon.className = 'ai-retry-icon';
      icon.setAttribute('aria-hidden', 'true');
      icon.textContent = '↻';
      const label = document.createElement('span');
      label.textContent = '重試';
      retry.append(icon, label);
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
    bubble.appendChild(err);
  }

  el.appendChild(bubble);

  if (m.role === 'assistant' && m.kind !== 'edit' && m.content && !m.streaming) {
    // 動作不常駐佔版面：右側一顆小圓鈕（三點），點了開貼著按鈕的小浮層選單，
    // 不經過原生全螢幕對話框；選項做完照走原本的橋（copy／regen／append／delete）。
    const more = document.createElement('button');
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
      if (openPopMenu?.dataset.forId === m.id) {
        closePopMenu();
        more.classList.remove('open');
        return;
      }
      openPopMenuFor(m, { rect: more.getBoundingClientRect() });
      more.classList.add('open');
    });
    el.appendChild(more);
  }

  // 前情提要已在上方提前 return，走到這裡的都是真正的訊息（可長按叫選單）。
  attachMessageMenu(el, m);
  return el;
}

/**
 * 長按（或滑鼠右鍵）直接在訊息旁開同一套錨定小浮層（不再叫原生全螢幕對話框）。
 *
 * Android WebView 對純文字的長按通常只會進入選取模式、不一定送 `contextmenu`，
 * 所以另外用 pointer 計時器偵測；兩條路徑用時間戳去重，避免同一個長按跳兩次選單。
 */
function attachMessageMenu(el: HTMLElement, m: AiMessage): void {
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
    const existing = transcript!.querySelector(`[data-id="${CSS.escape(m.id)}"]`);
    // 貼底判斷要在換内容前量：換完內容變高，距離就被拉大，會被誤判成「使用者在往上讀」。
    const nearBottom =
      transcript!.scrollHeight - transcript!.scrollTop - transcript!.clientHeight < 80;
    const next = messageElement(m, !existing);
    if (existing) {
      existing.replaceWith(next);
      // 串流時保持貼底，但不要把使用者正在往回讀的畫面硬拉下來。
      if (nearBottom) stickToBottom();
    } else {
      transcript!.querySelector('.ai-empty')?.remove();
      transcript!.appendChild(next);
      stickToBottom();
    }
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
