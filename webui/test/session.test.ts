import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import {
  SessionController,
  appendBlockText,
  type SessionDoc,
  type SessionHost,
} from '../src/core/session';

function makeDoc(overrides: Partial<SessionDoc> = {}): SessionDoc {
  return { id: 'doc-1', title: '測試', markdown: 'hello', version: 1, updatedAt: 1, ...overrides };
}

function makeHost() {
  const saves: { id: string; markdown: string }[] = [];
  let version = 1;
  const load = vi.fn(async (id: string) => makeDoc({ id }));
  const save = vi.fn(async (id: string, markdown: string) => {
    saves.push({ id, markdown });
    version += 1;
    return makeDoc({ id, markdown, version });
  });
  return { host: { load, save } as SessionHost, load, save, saves };
}

async function opened(host: SessionHost, debounceMs = 800): Promise<SessionController> {
  const session = new SessionController({ host, debounceMs });
  await session.open(() => host.load('doc-1'));
  return session;
}

beforeEach(() => {
  vi.useFakeTimers();
});

afterEach(() => {
  vi.useRealTimers();
});

describe('appendBlockText', () => {
  it('空字串或純空白 → 原內容不變', () => {
    expect(appendBlockText('a', '')).toBe('a');
    expect(appendBlockText('a', '   ')).toBe('a');
  });

  it('段落之間補一個空行', () => {
    expect(appendBlockText('第一段', '第二段')).toBe('第一段\n\n第二段');
  });

  it('結尾已有空白不重複堆空行', () => {
    expect(appendBlockText('第一段\n\n', '第二段')).toBe('第一段\n\n第二段');
  });

  it('空文件直接接上內容，不留前導空行', () => {
    expect(appendBlockText('', '$E=mc^2$')).toBe('$E=mc^2$');
  });
});

describe('SessionController 載入', () => {
  it('open 成功 → ready，doc 就位', async () => {
    const { host } = makeHost();
    const session = await opened(host);
    expect(session.getState().phase).toBe('ready');
    expect(session.getDoc()?.id).toBe('doc-1');
    expect(session.isDirty()).toBe(false);
  });

  it('open 失敗 → error，並把原因帶出來', async () => {
    const { host } = makeHost();
    host.load = vi.fn(async () => {
      throw new Error('找不到文件');
    });
    const session = new SessionController({ host });
    await expect(session.open(() => host.load('x'))).rejects.toThrow('找不到文件');
    expect(session.getState().phase).toBe('error');
    expect(session.getState().error).toContain('找不到文件');
  });
});

describe('SessionController 存檔', () => {
  it('edit → dirty；debounce 到才存，存完變 saved 並更新版本', async () => {
    const { host, save } = makeHost();
    const session = await opened(host);

    session.edit('hello world');
    expect(session.getState().phase).toBe('dirty');

    await vi.advanceTimersByTimeAsync(799);
    expect(save).not.toHaveBeenCalled();

    await vi.advanceTimersByTimeAsync(1);
    expect(save).toHaveBeenCalledTimes(1);
    expect(save).toHaveBeenCalledWith('doc-1', 'hello world');
    expect(session.getState().phase).toBe('saved');
    expect(session.getDoc()?.version).toBe(2);
    expect(session.isDirty()).toBe(false);
  });

  it('debounce 內多次編輯只存最後一次', async () => {
    const { host, save } = makeHost();
    const session = await opened(host);

    session.edit('a');
    session.edit('ab');
    session.edit('abc');
    await vi.advanceTimersByTimeAsync(800);

    expect(save).toHaveBeenCalledTimes(1);
    expect(save).toHaveBeenCalledWith('doc-1', 'abc');
  });

  it('與已存內容相同的 edit 不算 dirty（setDoc 初始化不會誤存）', async () => {
    const { host, save } = makeHost();
    const session = await opened(host);

    session.edit('hello');
    expect(session.getState().phase).toBe('ready');
    await vi.advanceTimersByTimeAsync(800);
    expect(save).not.toHaveBeenCalled();
  });

  it('flush 立即存、取消 debounce，之後不會再存第二次', async () => {
    const { host, save } = makeHost();
    const session = await opened(host);

    session.edit('x');
    await session.flush();
    expect(save).toHaveBeenCalledTimes(1);
    expect(save).toHaveBeenCalledWith('doc-1', 'x');

    await vi.advanceTimersByTimeAsync(800);
    expect(save).toHaveBeenCalledTimes(1);
  });

  it('存檔失敗 → error、保留 pending；再 flush 會重試成功', async () => {
    const { host, save } = makeHost();
    save.mockRejectedValueOnce(new Error('磁碟滿了'));
    const session = await opened(host);

    session.edit('x');
    await expect(session.flush()).rejects.toThrow('磁碟滿了');
    expect(session.getState().phase).toBe('error');
    expect(session.isDirty()).toBe(true);

    const saved = await session.flush();
    expect(saved.markdown).toBe('x');
    expect(session.getState().phase).toBe('saved');
    expect(session.isDirty()).toBe(false);
  });

  it('存檔期間的新編輯不合併丟失：存完保持 dirty 並補存', async () => {
    const { host, save } = makeHost();
    let release: (() => void) | null = null;
    save.mockImplementationOnce(
      (id: string, markdown: string) =>
        new Promise<SessionDoc>((resolve) => {
          release = () => resolve(makeDoc({ id, markdown, version: 2 }));
        })
    );
    const session = await opened(host);

    session.edit('a');
    const pending = session.flush();
    session.edit('ab');
    release!();
    await pending;

    expect(session.getState().phase).toBe('dirty');
    await vi.advanceTimersByTimeAsync(800);
    expect(save).toHaveBeenLastCalledWith('doc-1', 'ab');
  });
});

describe('SessionController.applyAppend（AI 寫入）', () => {
  it('文件尚未載入 → 回 null（不得覆寫）', () => {
    const { host } = makeHost();
    const session = new SessionController({ host });
    expect(session.applyAppend('AI 回覆')).toBeNull();
  });

  it('已載入 → 接在後面並排入存檔', async () => {
    const { host, save } = makeHost();
    const session = await opened(host);

    const next = session.applyAppend('AI 回覆');
    expect(next).toBe('hello\n\nAI 回覆');
    expect(session.getState().phase).toBe('dirty');

    await vi.advanceTimersByTimeAsync(800);
    expect(save).toHaveBeenCalledWith('doc-1', 'hello\n\nAI 回覆');
  });

  it('空白內容 → 回 null，不排存檔', async () => {
    const { host, save } = makeHost();
    const session = await opened(host);
    expect(session.applyAppend('   ')).toBeNull();
    await vi.advanceTimersByTimeAsync(800);
    expect(save).not.toHaveBeenCalled();
  });
});
