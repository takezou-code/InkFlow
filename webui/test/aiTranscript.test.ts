import { beforeEach, describe, expect, it, vi } from 'vitest';

/**
 * AI 逐字稿的 UI 模擬：把真的 aiMain（WebView 裡跑的那份）
 * 掛進 jsdom，餵訊息 JSON，檢查畫面結構與「原地更新」。
 *
 * 不需要平板、不需要模型：原生端送什麼 JSON，這裡就送什麼。
 */

interface RawMessage {
  id: string;
  role: 'user' | 'assistant';
  content?: string;
  reasoning?: string;
  streaming?: boolean;
  error?: string | null;
  kind?: 'chat' | 'edit' | 'summary';
  applied?: boolean;
}

type AiChat = {
  setAll(json: string): void;
  upsert(json: string): void;
  setEmptyHint(text: string): void;
};

function installShims(): void {
  const g = globalThis as unknown as { CSS?: { escape?: (s: string) => string } };
  if (!g.CSS) g.CSS = {};
  if (typeof g.CSS.escape !== 'function') {
    g.CSS.escape = (s: string) => s.replace(/["\\]/g, '\\$&');
  }
  if (typeof window.requestAnimationFrame !== 'function') {
    window.requestAnimationFrame = ((cb: FrameRequestCallback) =>
      window.setTimeout(() => cb(performance.now()), 0)) as typeof window.requestAnimationFrame;
  }
}

/** 每次都重新載入 aiMain（它會註冊 window.aiChat 並抓 #transcript）。 */
async function mount(): Promise<AiChat> {
  vi.resetModules();
  document.body.innerHTML = '<div id="transcript"></div>';
  await import('../src/ai/aiMain');
  const chat = (window as unknown as { aiChat?: AiChat }).aiChat;
  if (!chat) throw new Error('aiMain 沒有註冊 window.aiChat');
  return chat;
}

const json = (m: RawMessage): string => JSON.stringify(m);

describe('AI 逐字稿 UI 模擬', () => {
  beforeEach(installShims);

  it('工具步驟排成時間軸：節點、結果、步數與等待列', async () => {
    const chat = await mount();
    chat.setAll(
      JSON.stringify([
        {
          id: 'm1',
          role: 'assistant',
          content: '',
          reasoning: '▸ 搜尋「電容」\n✓ 找到 3 段',
          streaming: true,
        } satisfies RawMessage,
      ])
    );

    const activity = document.querySelector('.ai-activity') as HTMLDetailsElement;
    expect(activity).toBeTruthy();
    expect(activity.open).toBe(true);
    expect(activity.classList.contains('live')).toBe(true);
    expect(activity.querySelector('.ai-activity-title')?.textContent).toBe('執行工具');
    expect(activity.querySelector('.ai-activity-meta')?.textContent).toBe('1 步');

    const tool = activity.querySelector('.ai-tool') as HTMLElement;
    expect(tool.classList.contains('done')).toBe(true);
    expect(tool.querySelector('.ai-tool-label')?.textContent).toContain('搜尋「電容」');
    expect(tool.querySelector('.ai-tool-out')?.textContent).toContain('找到 3 段');

    // 工具都跑完、模型還在 compose：要有一列呼吸中的等待。
    expect(activity.querySelector('.ai-pending')).toBeTruthy();
  });

  it('串流更新是原地更新：同一個活動卡／步驟節點不被換掉', async () => {
    const chat = await mount();
    const first: RawMessage = {
      id: 'm2',
      role: 'assistant',
      content: '',
      reasoning: '▸ 搜尋「電容」\n✓ 找到 3 段',
      streaming: true,
    };
    chat.setAll(JSON.stringify([first]));
    const activityBefore = document.querySelector('.ai-activity');
    const toolBefore = document.querySelector('.ai-tool');

    chat.upsert(
      json({
        ...first,
        reasoning: '▸ 搜尋「電容」\n✓ 找到 3 段\n▸ 讀取來源 #1（第 0 段起）',
      })
    );

    expect(document.querySelector('.ai-activity')).toBe(activityBefore);
    expect(document.querySelector('.ai-tool')).toBe(toolBefore);
    const tools = document.querySelectorAll('.ai-tool');
    expect(tools).toHaveLength(2);
    const running = tools[1] as HTMLElement;
    expect(running.classList.contains('running')).toBe(true);
    expect(running.querySelector('.ai-spin')).toBeTruthy();
    expect(document.querySelector('.ai-pending')).toBeNull();
    expect(document.querySelector('.ai-activity-meta')?.textContent).toBe('2 步');
  });

  it('純思考跑完自動收合，節點仍是同一個', async () => {
    const chat = await mount();
    const msg: RawMessage = {
      id: 'm3',
      role: 'assistant',
      content: '',
      reasoning: '先讀文件再回答。',
      streaming: true,
    };
    chat.setAll(JSON.stringify([msg]));
    const activity = document.querySelector('.ai-activity') as HTMLDetailsElement;
    expect(activity.open).toBe(true);
    expect(activity.querySelector('.ai-activity-title')?.textContent).toBe('思考中');
    expect(activity.querySelector('.ai-thought')?.textContent).toContain('先讀文件');

    chat.upsert(json({ ...msg, content: '答案', streaming: false }));

    expect(document.querySelector('.ai-activity')).toBe(activity);
    expect(activity.open).toBe(false);
    expect(activity.classList.contains('live')).toBe(false);
  });

  it('空白串流顯示工作骨架，內容到達後換成 Markdown', async () => {
    const chat = await mount();
    const msg: RawMessage = { id: 'm4', role: 'assistant', content: '', streaming: true };
    chat.setAll(JSON.stringify([msg]));
    expect(document.querySelector('.ai-working')).toBeTruthy();

    chat.upsert(json({ ...msg, content: 'Hello **world**', streaming: false }));
    expect(document.querySelector('.ai-working')).toBeNull();
    const body = document.querySelector('.ai-body') as HTMLElement;
    expect(body.textContent).toContain('Hello');
    expect(body.querySelector('strong')?.textContent).toBe('world');
  });

  it('失敗訊息帶重試鈕，停止後不再顯示骨架', async () => {
    const chat = await mount();
    const msg: RawMessage = {
      id: 'm5',
      role: 'assistant',
      content: '',
      streaming: true,
    };
    chat.setAll(JSON.stringify([msg]));
    chat.upsert(json({ ...msg, streaming: false, error: '已停止' }));

    expect(document.querySelector('.ai-working')).toBeNull();
    const err = document.querySelector('.ai-error') as HTMLElement;
    expect(err.textContent).toContain('已停止');
    expect(err.querySelector('.ai-retry')).toBeTruthy();
  });
});
