/**
 * PDF 頁手寫的觸控規則（與 src/touch/touchContract.ts 同邏輯，刻意各自一份）。
 *
 * 為什麼重複：多入口 + viteSingleFile 時，若兩個 entry 共用同一個 module，
 * rollup 會拆出 shared chunk，而 viteSingleFile 在多入口下沒有把它 inline 進 html，
 * 導致 file:// 載入時引用到不存在的 .js → 真正的殼整頁空白（dev server 即時編譯
 * 不會發生，所以只測 browser 會漏掉）。兩入口各自一份就沒有 shared chunk。
 */

export const MAX_FRAME_DELTA_PX = 96;
export const LOCK_TIMEOUT_MS = 10_000;

export function capFrameDelta(
  dx: number,
  dy: number,
  max = MAX_FRAME_DELTA_PX
): { dx: number; dy: number } {
  const len = Math.hypot(dx, dy);
  if (len <= max || len === 0) return { dx, dy };
  const ratio = max / len;
  return { dx: dx * ratio, dy: dy * ratio };
}

class GestureLock {
  private owner: string | null = null;
  private expiresAt = 0;
  constructor(private readonly timeoutMs: number = LOCK_TIMEOUT_MS) {}
  private expireNow(now: number): void {
    if (this.owner !== null && now >= this.expiresAt) this.owner = null;
  }
  acquire(owner: string, now = Date.now()): boolean {
    this.expireNow(now);
    if (this.owner !== null && this.owner !== owner) return false;
    this.owner = owner;
    this.expiresAt = now + this.timeoutMs;
    return true;
  }
  release(owner: string): void {
    if (this.owner === owner) this.owner = null;
  }
  isOwner(owner: string, now = Date.now()): boolean {
    this.expireNow(now);
    return this.owner === owner;
  }
}

export class PointerArbiter {
  private readonly lock = new GestureLock();
  private winner: number | null = null;
  tryAcquire(pointerId: number): boolean {
    if (this.winner !== null && !this.lock.isOwner(String(this.winner))) this.winner = null;
    if (this.winner !== null && this.winner !== pointerId) return false;
    if (!this.lock.acquire(String(pointerId))) return false;
    this.winner = pointerId;
    return true;
  }
  isWinner(pointerId: number): boolean {
    return this.winner === pointerId && this.lock.isOwner(String(pointerId));
  }
  release(pointerId: number): void {
    if (this.winner === pointerId) {
      this.lock.release(String(pointerId));
      this.winner = null;
    }
  }
}
