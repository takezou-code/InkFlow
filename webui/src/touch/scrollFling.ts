/**
 * 兩指捲動「放手後的慣性（動量）」純邏輯——無 DOM，vitest 直接覆蓋。
 *
 * 為什麼需要：TwoFingerPan 只回傳逐事件的位移，呼叫端直接改 scrollTop，
 * 手指一離開就立刻停，手感是「頓」的。真正絲滑的捲動在放手後還要依當下速度
 * 往前滑一段並遞減（慣性）。這裡只算「速度」與「衰減」，rAF 與 scrollTop
 * 由呼叫端（inkLayer）驅動，方便单元测试。
 *
 * 符號約定：velocity 是「scrollTop 的速度」（px/ms，正＝scrollTop 變大＝內容往下）。
 * 慣性每一步：scrollTop += velocity * dt，同時 velocity 依時間常數遞減。
 */

/** 速度衰減時間常數（ms）：越小停得越快；325ms 大致對應Android 原生 fling 的體感。 */
export const FLING_TAU_MS = 325;
/** 低於此速度（px/ms）不噴慣性——慢吞吞地放開不該滑。 */
export const MIN_FLING_SPEED = 0.06;
/** 上限（px/ms）：避免一次飛太遠。 */
export const MAX_FLING_SPEED = 3.5;
/** 最後一次移動距今超過此毫秒數 → 視為已停住，放手時不給慣性。 */
export const STALE_MS = 60;

/**
 * 捲動速度追蹤器：用一條滑動時間視窗內的 (時間, 捲動位移) 樣本估速度。
 * 用「視窗平均」而非相鄰兩事件差，避免單幀抖動讓 fling 方向亂跳。
 */
export class FlingVelocity {
  private samples: { t: number; y: number }[] = [];

  constructor(
    private readonly windowMs = 90,
    private readonly maxSamples = 16
  ) {}

  /**
   * 登記一個樣本。`y` 請傳「累計捲動位移」（＝scrollTop 相對手勢開始的變化量），
   * 这样 velocity() 回傳的就是 scrollTop 速度，慣性可直接用。
   */
  push(t: number, y: number): void {
    this.samples.push({ t, y });
    while (this.samples.length > 2 && t - this.samples[0].t > this.windowMs) {
      this.samples.shift();
    }
    if (this.samples.length > this.maxSamples) {
      this.samples.splice(0, this.samples.length - this.maxSamples);
    }
  }

  /**
   * `now` 時刻的 scrollTop 速度（px/ms）。樣本不足、時間窗退化、或最後一次移動
   * 已超過 `staleAfterMs`（用戶停住才放手）都回 0。
   */
  velocity(now: number, staleAfterMs = STALE_MS): number {
    if (this.samples.length < 2) return 0;
    const last = this.samples[this.samples.length - 1];
    if (now - last.t > staleAfterMs) return 0;
    const first = this.samples[0];
    const dt = last.t - first.t;
    if (dt <= 0) return 0;
    return (last.y - first.y) / dt;
  }

  reset(): void {
    this.samples = [];
  }
}

/** 依時間衰減速度：`v * e^(-dt/tau)`。dt 建議先鉗在單幀上限，避免分頁切换後暴衝。 */
export function decayVelocity(v: number, dt: number, tau = FLING_TAU_MS): number {
  if (dt <= 0) return v;
  return v * Math.exp(-dt / tau);
}

/**
 * 慣性單步：回傳新的 scrollTop 速度與是否該結束。
 * 碰到捲動邊界（<=0 或 >=maxScroll）就停——不做回彈，維持文件編輯的穩定感。
 */
export function flingStep(
  scrollTop: number,
  maxScroll: number,
  velocity: number,
  dt: number
): { scrollTop: number; velocity: number; done: boolean } {
  let next = scrollTop + velocity * dt;
  let v = decayVelocity(velocity, dt);
  if (next <= 0) {
    next = 0;
    v = 0;
  } else if (next >= maxScroll) {
    next = maxScroll;
    v = 0;
  }
  const done = v === 0 || Math.abs(v) < MIN_FLING_SPEED;
  return { scrollTop: next, velocity: v, done };
}

/** 把手勢結束時的速度鉗到可噴範圍；不够快回 0（不噴）。 */
export function clampFlingVelocity(v: number): number {
  if (!Number.isFinite(v)) return 0;
  if (Math.abs(v) < MIN_FLING_SPEED) return 0;
  return Math.max(-MAX_FLING_SPEED, Math.min(MAX_FLING_SPEED, v));
}