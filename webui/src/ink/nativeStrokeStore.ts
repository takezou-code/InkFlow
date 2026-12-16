import type { InkStroke } from './inkMath';
import { isStroke, type StrokeStore } from './strokeStore';

/** NativeBridge  structural 滿足即可；不直接依賴 bridge.ts 避免循環引用。 */
export interface StrokeRpc {
  listStrokes(docId: string): Promise<unknown>;
  saveStrokes(docId: string, strokes: InkStroke[]): Promise<unknown>;
  applyStrokesDelta(docId: string, upserts: InkStroke[], deletes: string[]): Promise<unknown>;
}

/** 走 Android flowBridge / JCEF cefQuery 的筆跡儲存（低頻整體式，D8）。 */
export class NativeStrokeStore implements StrokeStore {
  constructor(private readonly rpc: StrokeRpc) {}

  async load(docId: string): Promise<InkStroke[]> {
    const raw = await this.rpc.listStrokes(docId);
    if (!Array.isArray(raw)) throw new Error('原生橋回傳格式錯誤（listStrokes 應為陣列）');
    return raw.filter(isStroke);
  }

  async save(docId: string, strokes: InkStroke[]): Promise<void> {
    await this.rpc.saveStrokes(docId, strokes);
  }

  /** 增量落庫：只送變更／刪除的筆，殼端只動這幾列（不重打包整份文件）。 */
  async applyDelta(docId: string, upserts: InkStroke[], deletes: string[]): Promise<void> {
    await this.rpc.applyStrokesDelta(docId, upserts, deletes);
  }
}
