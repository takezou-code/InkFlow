import type { Bridge, FlowDoc } from './bridge';
import type { InkStroke } from '../ink/inkMath';
import { isStroke } from '../ink/strokeStore';

/**
 * 原生橋接（M2 Android / M3 JCEF 殼）：同一份 JS 走同一條 JSON-RPC `call`。
 *
 * 雙通道：
 * - Android：`window.flowBridge.call(json)`（addJavascriptInterface，同步字串回傳）
 * - JCEF：`window.cefQuery({request, onSuccess, onFailure})`（CefMessageRouter，非同步）
 *
 * 分級（D8）：低頻整體式；hot path（指針/捲動/渲染）一律不過橋。
 * Kotlin/Java 端契約：`call(payloadJson: string): string`，輸入
 * `{"method": string, "args": unknown[]}`，輸出 FlowDoc JSON、FlowDoc 陣列 JSON、
 * `{"ok": true}`，或 `{"error": string}`（業務錯誤，例如 8MB 上限）。
 */

declare global {
  interface Window {
    flowBridge?: { call(payloadJson: string): string };
    cefQuery?: (opts: {
      request: string;
      persistent?: boolean;
      onSuccess: (response: string) => void;
      onFailure: (errorCode: number, errorMessage: string) => void;
    }) => void;
  }
}

type JsonRpcResponse = unknown;

export function isNativeBridgeAvailable(win: Window | undefined = typeof window !== 'undefined' ? window : undefined): boolean {
  return !!win && (typeof win.flowBridge?.call === 'function' || typeof win.cefQuery === 'function');
}

function isFlowDoc(x: unknown): x is FlowDoc {
  return (
    typeof x === 'object' && x !== null &&
    typeof (x as FlowDoc).id === 'string' &&
    typeof (x as FlowDoc).title === 'string' &&
    typeof (x as FlowDoc).markdown === 'string' &&
    typeof (x as FlowDoc).version === 'number' &&
    typeof (x as FlowDoc).updatedAt === 'number'
  );
}

function hasError(x: unknown): x is { error: string } {
  return typeof x === 'object' && x !== null && typeof (x as { error?: unknown }).error === 'string';
}

async function rawCall(payload: string): Promise<string> {
  if (typeof window.flowBridge?.call === 'function') {
    // Android 路徑：同步回傳，包成 Promise 統一上層介面
    return window.flowBridge.call(payload);
  }
  if (typeof window.cefQuery === 'function') {
    return new Promise<string>((resolve, reject) => {
      window.cefQuery!({
        request: payload,
        persistent: false,
        onSuccess: resolve,
        onFailure: (_code, message) => reject(new Error(message || '原生橋呼叫失敗')),
      });
    });
  }
  throw new Error('原生橋不可用（window.flowBridge / window.cefQuery 皆不存在）');
}

async function rpc(method: string, args: unknown[] = []): Promise<JsonRpcResponse> {
  const raw = await rawCall(JSON.stringify({ method, args }));
  let parsed: unknown;
  try {
    parsed = JSON.parse(raw);
  } catch {
    throw new Error(`原生橋回傳非法 JSON：${raw.slice(0, 120)}`);
  }
  if (hasError(parsed)) throw new Error(parsed.error);
  return parsed as JsonRpcResponse;
}

/**
 * JS → 原生的「單向通知」：沒有回傳值，也不等待。
 *
 * 用在「結果稍後才會知道」的回報（例如 AI 寫入是否真的落庫）：webui 無法用
 * `evaluateJavascript` 的同步回傳告知非同步結果，改由原生橋把結果送回去。
 * 橋不存在或已卸載時靜默失敗——通知不該影響存檔本身。
 */
export function notifyNative(method: string, args: unknown[] = []): void {
  const payload = JSON.stringify({ method, args });
  try {
    if (typeof window.flowBridge?.call === 'function') {
      window.flowBridge.call(payload);
      return;
    }
    if (typeof window.cefQuery === 'function') {
      window.cefQuery({
        request: payload,
        persistent: false,
        onSuccess: () => undefined,
        // 通知失敗不影響存檔，但也不該靜默：殼層缺這個 method 時要留下線索。
        onFailure: (_code, message) => console.warn(`[bridge] ${method} 未處理：${message}`),
      });
    }
  } catch {
    // 忽略：通知失敗不改變存檔結果。
  }
}

export class NativeBridge implements Bridge {
  async list(): Promise<FlowDoc[]> {
    const res = await rpc('list');
    // 原生端排序保證：updated_at DESC（DAO 層）
    if (!Array.isArray(res)) throw new Error('原生橋回傳格式錯誤（list 應為陣列）');
    return res.filter(isFlowDoc);
  }

  async create(title: string): Promise<FlowDoc> {
    const res = await rpc('create', [title]);
    if (!isFlowDoc(res)) throw new Error('原生橋回傳格式錯誤（create 應為 FlowDoc）');
    return res;
  }

  async load(id: string): Promise<FlowDoc> {
    const res = await rpc('load', [id]);
    if (!isFlowDoc(res)) throw new Error('原生橋回傳格式錯誤（load 應為 FlowDoc）');
    return res;
  }

  async save(id: string, markdown: string): Promise<FlowDoc> {
    const res = await rpc('save', [id, markdown]);
    if (!isFlowDoc(res)) throw new Error('原生橋回傳格式錯誤（save 應為 FlowDoc）');
    return res;
  }

  async remove(id: string): Promise<void> {
    await rpc('remove', [id]);
  }

  // D10 筆跡：低頻整體式，一整份文件的筆在一次呼叫裡讀寫（D8）。
  async listStrokes(docId: string): Promise<InkStroke[]> {
    const res = await rpc('listStrokes', [docId]);
    if (!Array.isArray(res)) throw new Error('原生橋回傳格式錯誤（listStrokes 應為陣列）');
    return res.filter(isStroke);
  }

  async saveStrokes(docId: string, strokes: InkStroke[]): Promise<void> {
    await rpc('saveStrokes', [docId, strokes]);
  }

  // D11 增量落庫：只送變更／刪除的筆；殼端保留既有列的 rowid 與 created_at。
  async applyStrokesDelta(docId: string, upserts: InkStroke[], deletes: string[]): Promise<void> {
    await rpc('applyStrokesDelta', [docId, upserts, deletes]);
  }
}
