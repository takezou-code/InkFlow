/**
 * 兩指垂直捲動的純邏輯（無 DOM，vitest 直接覆蓋）。
 *
 * 為什麼不用瀏覽器原生 pan：
 * - 自由輸入模式（手指也能落墨）的 canvas 必須 `touch-action: none`，否則單指畫到一半
 *   就會被瀏覽器搶去捲動。第二指出現時，改由 JS 明確接手，捲動量才可控。
 * - 僅觸控筆模式（`?input=stylus`）仍交給瀏覽器原生 `pan-y`，不會經過這裡，
 *   避免原生與 JS 同時捲動造成雙倍位移。
 *
 * 手勢規則：
 * - 第一指可能正在畫；第二指落下才開始 pan（呼叫端負責丟掉未提交的筆）。
 * - 只回傳「兩指平均 Y」的位移；第三指加入／離開時重新取基準，不產生跳動。
 * - 少於兩指就結束手勢；之後剩下的那一指不會自己變成新的筆。
 */
export class TwoFingerPan {
  private readonly points = new Map<number, { x: number; y: number }>();
  private panning = false;
  private lastAverageY = 0;

  /** 目前是否處於兩指以上的捲動手勢。 */
  get active(): boolean {
    return this.panning;
  }

  /** 目前追蹤的觸控點數量（含尚未形成手勢的第一指）。 */
  get touchCount(): number {
    return this.points.size;
  }

  /**
   * 登記一個 touch 按下。
   *
   * @returns 第二指（含）以上按下時回傳 `true`，表示呼叫端應開始／維持捲動；
   *          第一指回傳 `false`，讓呼叫端照常決定要不要落墨。
   */
  down(id: number, x: number, y: number): boolean {
    this.points.set(id, { x, y });
    if (this.points.size < 2) {
      this.panning = false;
      return false;
    }
    if (!this.panning) {
      this.panning = true;
      this.lastAverageY = this.averageY();
    } else {
      // 第三指加入：重取基準，下一幀不把新指與舊指的距離算成位移。
      this.lastAverageY = this.averageY();
    }
    return true;
  }

  /**
   * 更新一個 touch 的位置。
   *
   * @returns 自上一個事件以來「兩指平均 Y」的位移（CSS px）。正值＝手指往下滑，
   *          呼叫端應把 `scrollTop` 減去這個值。未在捲動中或不足兩指回傳 0。
   */
  move(id: number, x: number, y: number): number {
    const point = this.points.get(id);
    if (!point) return 0;
    point.x = x;
    point.y = y;
    if (!this.panning || this.points.size < 2) return 0;
    const average = this.averageY();
    const dy = average - this.lastAverageY;
    this.lastAverageY = average;
    return dy;
  }

  /** 抬起一指；不足兩指就結束手勢，剩下的手指不會接續捲動。 */
  up(id: number): void {
    if (!this.points.delete(id)) return;
    if (this.points.size < 2) {
      this.panning = false;
      this.lastAverageY = 0;
      return;
    }
    // 三指變兩指：平均值瞬間改變不是手勢位移，重取基準。
    this.lastAverageY = this.averageY();
  }

  clear(): void {
    this.points.clear();
    this.panning = false;
    this.lastAverageY = 0;
  }

  private averageY(): number {
    let sum = 0;
    for (const p of this.points.values()) sum += p.y;
    return sum / this.points.size;
  }
}
