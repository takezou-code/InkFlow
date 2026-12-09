import { describe, it, expect, beforeEach, afterEach } from 'vitest';
import { NativeBridge, isNativeBridgeAvailable, notifyNative } from '../src/bridge/nativeBridge';
import { NativeStrokeStore } from '../src/ink/nativeStrokeStore';
import type { InkStroke } from '../src/ink/inkMath';
import type { FlowDoc } from '../src/bridge/bridge';

function makeDoc(overrides: Partial<FlowDoc> = {}): FlowDoc {
  return { id: 'doc-1', title: '測試', markdown: '# hi', version: 1, updatedAt: 1000, ...overrides };
}

describe('isNativeBridgeAvailable', () => {
  afterEach(() => {
    delete (window as { flowBridge?: unknown }).flowBridge;
    delete (window as { cefQuery?: unknown }).cefQuery;
  });

  it('無 flowBridge 且無 cefQuery → false', () => {
    expect(isNativeBridgeAvailable(window)).toBe(false);
  });

  it('有 flowBridge → true', () => {
    (window as { flowBridge?: unknown }).flowBridge = { call: () => '{}' };
    expect(isNativeBridgeAvailable(window)).toBe(true);
  });

  it('有 cefQuery → true', () => {
    (window as { cefQuery?: unknown }).cefQuery = () => undefined;
    expect(isNativeBridgeAvailable(window)).toBe(true);
  });
});

describe('NativeBridge（Android flowBridge 通道，同步模擬）', () => {
  const calls: string[] = [];

  beforeEach(() => {
    calls.length = 0;
    (window as { flowBridge?: unknown }).flowBridge = {
      call: (payloadJson: string): string => {
        calls.push(payloadJson);
        const { method, args } = JSON.parse(payloadJson) as { method: string; args: unknown[] };
        switch (method) {
          case 'list':
            return JSON.stringify([makeDoc()]);
          case 'create':
            return JSON.stringify(makeDoc({ id: 'doc-2', title: String(args[0]) }));
          case 'load':
            return JSON.stringify(makeDoc({ id: String(args[0]) }));
          case 'save':
            return JSON.stringify(makeDoc({ id: String(args[0]), markdown: String(args[1]), version: 2 }));
          case 'remove':
            return JSON.stringify({ ok: true });
          default:
            return JSON.stringify({ error: `未知 method：${method}` });
        }
      },
    };
  });

  afterEach(() => {
    delete (window as { flowBridge?: unknown }).flowBridge;
  });

  it('list 回傳陣列', async () => {
    const bridge = new NativeBridge();
    const docs = await bridge.list();
    expect(docs).toHaveLength(1);
    expect(docs[0].id).toBe('doc-1');
    expect(JSON.parse(calls[0])).toEqual({ method: 'list', args: [] });
  });

  it('create 帶 title', async () => {
    const bridge = new NativeBridge();
    const doc = await bridge.create('微積分筆記');
    expect(doc.title).toBe('微積分筆記');
    expect(JSON.parse(calls[0])).toEqual({ method: 'create', args: ['微積分筆記'] });
  });

  it('save 回傳 version+1', async () => {
    const bridge = new NativeBridge();
    const doc = await bridge.save('doc-1', '# 新內容');
    expect(doc.version).toBe(2);
    expect(doc.markdown).toBe('# 新內容');
  });

  it('業務錯誤（{error}）→ throw，不回呼端吞掉', async () => {
    (window as { flowBridge?: unknown }).flowBridge = {
      call: () => JSON.stringify({ error: '文件超過 8MB 上限，此次未寫入。' }),
    };
    const bridge = new NativeBridge();
    await expect(bridge.save('doc-1', 'x')).rejects.toThrow('8MB');
  });

  it('原生端回非法 JSON → throw', async () => {
    (window as { flowBridge?: unknown }).flowBridge = { call: () => 'not-json' };
    const bridge = new NativeBridge();
    await expect(bridge.list()).rejects.toThrow('非法 JSON');
  });
});

describe('NativeBridge（JCEF cefQuery 通道，非同步模擬）', () => {
  afterEach(() => {
    delete (window as { cefQuery?: unknown }).cefQuery;
  });

  it('cefQuery 以 request/onSuccess 通訊', async () => {
    (window as { cefQuery?: unknown }).cefQuery = (opts: {
      request: string;
      onSuccess: (r: string) => void;
    }) => {
      const { method } = JSON.parse(opts.request) as { method: string };
      if (method === 'list') opts.onSuccess(JSON.stringify([makeDoc({ id: 'cef-1' })]));
    };
    const bridge = new NativeBridge();
    const docs = await bridge.list();
    expect(docs[0].id).toBe('cef-1');
  });

  it('onFailure → reject', async () => {
    (window as { cefQuery?: unknown }).cefQuery = (opts: {
      onFailure: (code: number, msg: string) => void;
    }) => {
      opts.onFailure(1, 'boom');
    };
    const bridge = new NativeBridge();
    await expect(bridge.list()).rejects.toThrow('boom');
  });
});

describe('D10 筆跡橋接', () => {
  const sample: InkStroke = {
    id: 's1',
    anchor: { key: 'tA', hint: '牛頓法', left: 10, top: 100 },
    color: '#000',
    width: 2.5,
    points: [{ dx: 5, dy: 8, w: 1 }],
  };
  const calls: string[] = [];

  beforeEach(() => {
    calls.length = 0;
    (window as { flowBridge?: unknown }).flowBridge = {
      call: (payloadJson: string): string => {
        calls.push(payloadJson);
        const { method } = JSON.parse(payloadJson) as { method: string };
        if (method === 'listStrokes') return JSON.stringify([sample]);
        if (method === 'saveStrokes') return JSON.stringify({ ok: true });
        return JSON.stringify({ error: `未知 method：${method}` });
      },
    };
  });

  afterEach(() => {
    delete (window as { flowBridge?: unknown }).flowBridge;
  });

  it('listStrokes 走 listStrokes method 並驗證形狀', async () => {
    const bridge = new NativeBridge();
    const strokes = await bridge.listStrokes('doc-1');
    expect(strokes).toEqual([sample]);
    expect(JSON.parse(calls[0])).toEqual({ method: 'listStrokes', args: ['doc-1'] });
  });

  it('saveStrokes 一次整批送出', async () => {
    const bridge = new NativeBridge();
    await bridge.saveStrokes('doc-1', [sample]);
    const payload = JSON.parse(calls[0]);
    expect(payload.method).toBe('saveStrokes');
    expect(payload.args[0]).toBe('doc-1');
    expect(payload.args[1][0].anchor.key).toBe('tA');
  });

  it('NativeStrokeStore 把壞資料濾掉而不是整包拋', async () => {
    (window as { flowBridge?: unknown }).flowBridge = {
      call: () => JSON.stringify([sample, { id: 'broken' }]),
    };
    const store = new NativeStrokeStore(new NativeBridge());
    expect(await store.load('doc-1')).toEqual([sample]);
  });
});

describe('notifyNative（JS → 原生單向通知）', () => {
  afterEach(() => {
    delete (window as { flowBridge?: unknown }).flowBridge;
    delete (window as { cefQuery?: unknown }).cefQuery;
  });

  it('Android：走 flowBridge.call 送出 method/args', () => {
    const calls: string[] = [];
    (window as { flowBridge?: unknown }).flowBridge = {
      call: (payloadJson: string): string => {
        calls.push(payloadJson);
        return JSON.stringify({ ok: true });
      },
    };
    notifyNative('appendResult', ['req-1', true, 42]);
    expect(calls).toHaveLength(1);
    expect(JSON.parse(calls[0])).toEqual({
      method: 'appendResult',
      args: ['req-1', true, 42],
    });
  });

  it('JCEF：走 cefQuery，onFailure 不拋', () => {
    const requests: string[] = [];
    (window as { cefQuery?: unknown }).cefQuery = (opts: {
      request: string;
      onSuccess: (r: string) => void;
      onFailure: (code: number, msg: string) => void;
    }) => {
      requests.push(opts.request);
      opts.onFailure(1, 'not handled');
    };
    expect(() => notifyNative('appendResult', ['req-2', false, 'boom'])).not.toThrow();
    expect(requests).toHaveLength(1);
    expect(JSON.parse(requests[0]).method).toBe('appendResult');
  });

  it('沒有橋 → 靜默 no-op', () => {
    expect(() => notifyNative('appendResult', ['x', true, 1])).not.toThrow();
  });

  it('橋自己 throw 也不外洩（通知不該弄壞存檔流程）', () => {
    (window as { flowBridge?: unknown }).flowBridge = {
      call: () => {
        throw new Error('bridge dead');
      },
    };
    expect(() => notifyNative('appendResult', ['x', true, 1])).not.toThrow();
  });
});
