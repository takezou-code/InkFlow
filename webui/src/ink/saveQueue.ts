import type { InkStroke } from './inkMath';

/**
 * 落庫排程（純邏輯，無 DOM；vitest 直接覆蓋）。
 *
 * 為什麼要有它：`persist()` 原本是 fire-and-forget 的 `void store.save(...)`，
 * 抬筆快時兩次 save 會重疊。原生橋的完成順序不保證（Android 走後台執行緒派發、
 * JCEF 的 cefQuery 非同步），舊快照可能在新快照之後才落地 → 使用者的筆跡倒退消失。
 *
 * 兩條規則：
 * 1. 同一時間只有一個 save 在飛，完成才寫下一筆（順序＝呼叫順序）。
 * 2. 同一份文件排隊時只留**最新**快照：save 是整份覆寫，舊快照再寫一次只會時光倒流。
 *    不同文件各自保留（切換文件後舊快照仍會寫回原文件）。
 *
 * 刻意不做時間 debounce：那會新增「App 被殺前 N ms 未落庫」的丟失窗；
 * 這裡的合併只發生在 save 還在飛的時候。
 */

/** 與 StrokeStore.save 同形；測試換成可控的假實作。 */
export interface StrokeSaver {
  save(docId: string, strokes: InkStroke[]): Promise<void>;
}

export interface SaveQueue {
  /** 排入快照；同一份文件的舊快照被這份取代（合併）。 */
  schedule(docId: string, strokes: InkStroke[]): void;
  /** 等到目前排隊的都寫完（失敗也算完成，錯誤已交給 onError）。 */
  flush(): Promise<void>;
  /** 不再接受新快照，並把已排的寫完。 */
  dispose(): Promise<void>;
}

export function createSaveQueue(
  saver: StrokeSaver,
  onError: (err: unknown) => void = () => {}
): SaveQueue {
  const pending = new Map<string, InkStroke[]>();
  let inFlight: Promise<void> | null = null;
  let accepting = true;
  const waiters: Array<() => void> = [];

  function settleIfIdle(): void {
    if (inFlight || pending.size > 0) return;
    for (const resolve of waiters.splice(0)) resolve();
  }

  function pump(): void {
    if (inFlight) return;
    const next = pending.entries().next();
    if (next.done) {
      settleIfIdle();
      return;
    }
    const [docId, strokes] = next.value;
    pending.delete(docId);
    inFlight = saver
      .save(docId, strokes)
      .catch((err: unknown) => {
        onError(err);
      })
      .finally(() => {
        inFlight = null;
        pump();
      });
  }

  function flush(): Promise<void> {
    if (!inFlight && pending.size === 0) return Promise.resolve();
    return new Promise<void>((resolve) => {
      waiters.push(resolve);
    });
  }

  return {
    schedule(docId, strokes) {
      if (!accepting) return;
      pending.set(docId, strokes);
      pump();
    },
    flush,
    dispose() {
      accepting = false;
      return flush();
    },
  };
}
