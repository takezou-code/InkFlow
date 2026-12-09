import { describe, expect, it } from 'vitest';
import {
  capFrameDelta,
  GestureLock,
  isForeignPointerMove,
  MAX_FRAME_DELTA_PX,
  PointerArbiter,
} from '../src/touch/touchContract';

describe('capFrameDelta（單幀 96px 封頂，不記欠款）', () => {
  it('小位移原樣通過', () => {
    expect(capFrameDelta(30, 40)).toEqual({ dx: 30, dy: 40 });
  });

  it('超過上限依比例縮到 96px，方向不變', () => {
    const out = capFrameDelta(300, 400);
    expect(Math.hypot(out.dx, out.dy)).toBeCloseTo(MAX_FRAME_DELTA_PX, 5);
    expect(out.dx / out.dy).toBeCloseTo(300 / 400, 5);
  });

  it('不追償：下一幀從新座標算，不會補回被砍的量', () => {
    // 這正是 touch.md §19 刻意的行為；純函式只負責夾，不保存狀態。
    expect(capFrameDelta(500, 0).dx).toBe(96);
    expect(capFrameDelta(10, 0).dx).toBe(10);
  });
});

describe('isForeignPointerMove（撞號／懸浮不得接進正在畫的一筆）', () => {
  it('沒有進行中的筆 → 全部放行', () => {
    expect(isForeignPointerMove('mouse', 0, null)).toBe(false);
    expect(isForeignPointerMove('touch', 0, null)).toBe(false);
  });

  it('同一支筆的移動放行', () => {
    expect(isForeignPointerMove('pen', 1, 'pen')).toBe(false);
    expect(isForeignPointerMove('touch', 1, 'touch')).toBe(false);
  });

  it('不同輸入裝置（Android pointerId 都從 0 起算）→ 擋掉', () => {
    // 觸控筆在畫，觸控板／手掌送來 mouse/touch 的移動：這正是「點一下卻多一條長線」。
    expect(isForeignPointerMove('mouse', 1, 'pen')).toBe(true);
    expect(isForeignPointerMove('touch', 1, 'pen')).toBe(true);
    expect(isForeignPointerMove('pen', 1, 'touch')).toBe(true);
  });

  it('滑鼠沒按鍵只是懸浮 → 擋掉；按住左鍵才算落筆', () => {
    expect(isForeignPointerMove('mouse', 0, 'mouse')).toBe(true);
    expect(isForeignPointerMove('mouse', 1, 'mouse')).toBe(false);
  });
});

describe('GestureLock（上鎖配超時自清）', () => {
  it('第二個 owner 被擋，直到 timeout 自動清鎖', () => {
    const lock = new GestureLock(1000);
    expect(lock.acquire('a', 0)).toBe(true);
    expect(lock.acquire('b', 100)).toBe(false);
    expect(lock.acquire('b', 1001)).toBe(true);
  });

  it('release 後立即放行', () => {
    const lock = new GestureLock(1000);
    lock.acquire('a', 0);
    lock.release('a');
    expect(lock.acquire('b', 1)).toBe(true);
  });
});

describe('PointerArbiter（贏家全拿）', () => {
  it('第一指拿下後第二指被忽略，放開後才可接手', () => {
    const a = new PointerArbiter();
    expect(a.tryAcquire(1)).toBe(true);
    expect(a.tryAcquire(2)).toBe(false);
    expect(a.isWinner(2)).toBe(false);
    a.release(1);
    expect(a.tryAcquire(2)).toBe(true);
  });
});
