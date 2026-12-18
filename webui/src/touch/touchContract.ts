/**
 * TOUCH_CONTRACT 的 Web 對等（docs/specs/touch.md §19/§20/§21）。
 * 只取與 JS 手寫相關的三條硬規則；Compose 特有的 hub/pan/fling 不搬（那是原生層的事）。
 */

export const MAX_FRAME_DELTA_PX = 96;
// 第二份常數，因為 JS 不能 import Kotlin：必須等於
// shared-core/.../util/GestureStateMachine.kt 的 MAX_FRAME_DELTA_PX。
// touchContract.test.ts 釘住這個數字；改平板的值時這裡也要改。
export const LOCK_TIMEOUT_MS = 10_000;

/**
 * 單幀封頂：超過 MAX_FRAME_DELTA_PX 的部分**直接丟掉，不記欠款**。
 * 追償會在下一幀補一大段，反而像跳一下——刻意不追（touch.md §19）。
 */
export function capFrameDelta(dx: number, dy: number, max = MAX_FRAME_DELTA_PX): { dx: number; dy: number } {
  const len = Math.hypot(dx, dy);
  if (len <= max || len === 0) return { dx, dy };
  const ratio = max / len;
  return { dx: dx * ratio, dy: dy * ratio };
}

/**
 * 這一則 pointermove 是否「不屬於正在畫的那一筆」。
 *
 * 為什麼只比 pointerId 不夠：Android 每個輸入裝置（觸控筆、手指、觸控板／滑鼠）
 * 的 pointerId 都從 0 起算。寫字時手掌掃到鍵盤保護套的觸控板，就會用同一個 id
 * 送來滑鼠移動；那一點會被接進正在畫的筆，畫面變成「只點一下卻拉出一條長線」，
 * 線的終點固定在游標停留的位置（常見是畫面右下角）。
 *
 * - 輸入類型不同（pen vs touch/mouse）→ 不是同一筆
 * - 滑鼠在沒有按鍵時只是懸浮 → 不是落筆
 *
 * @param activeType 目前這一筆落筆時的 pointerType；null 表示沒有進行中的筆
 */
export function isForeignPointerMove(
  pointerType: string,
  buttons: number,
  activeType: string | null
): boolean {
  if (activeType === null) return false;
  if (pointerType !== activeType) return true;
  return pointerType === 'mouse' && buttons === 0;
}

/** 上鎖必配超時自清；沒有超時的鎖視為 bug（touch.md §20/§21）。 */
export class GestureLock {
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

  get locked(): boolean {
    this.expireNow(Date.now());
    return this.owner !== null;
  }
}

/** 贏家全拿：同一時間只有一個 pointerId 能寫；其他手指只旁觀。 */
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
