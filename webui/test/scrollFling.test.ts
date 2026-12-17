import { describe, expect, it } from 'vitest';
import {
  FlingVelocity,
  clampFlingVelocity,
  decayVelocity,
  flingStep,
  MAX_FLING_SPEED,
  MIN_FLING_SPEED,
} from '../src/touch/scrollFling';

describe('FlingVelocity（兩指放手的速度估計）', () => {
  it('樣本不足回 0', () => {
    const v = new FlingVelocity();
    expect(v.velocity(100)).toBe(0);
    v.push(100, 0);
    expect(v.velocity(100)).toBe(0);
  });

  it('用視窗內首末樣本估 scrollTop 速度', () => {
    const v = new FlingVelocity(90);
    // 0ms 位移 0 → 50ms 位移 100 → 速度 = 100/50 = 2 px/ms
    v.push(0, 0);
    v.push(50, 100);
    expect(v.velocity(50)).toBeCloseTo(2, 5);
  });

  it('只取時間窗內的樣本（舊樣本被丟掉）', () => {
    const v = new FlingVelocity(90);
    v.push(0, 0); // 會被 200ms 時的視窗丢掉
    v.push(150, 30);
    v.push(200, 80); // 視窗 [110,200]：首 150(30) 末 200(80) → 50/50 = 1
    expect(v.velocity(200)).toBeCloseTo(1, 5);
  });

  it('停住才放手（最後樣本過期）回 0，不噴慣性', () => {
    const v = new FlingVelocity(90);
    v.push(0, 0);
    v.push(100, 100);
    // 最後樣本在 100ms，現在 300ms（間隔 200ms > 60ms stale）→ 已停住
    expect(v.velocity(300)).toBe(0);
    // 但如果立刻放手（still fresh）就有速度
    expect(v.velocity(120)).toBeCloseTo(1, 5);
  });

  it('reset 清掉樣本', () => {
    const v = new FlingVelocity();
    v.push(0, 0);
    v.push(50, 100);
    v.reset();
    expect(v.velocity(50)).toBe(0);
  });
});

describe('decayVelocity（指數衰減）', () => {
  it('dt=0 不变', () => {
    expect(decayVelocity(2, 0)).toBe(2);
  });
  it('經過一個時間常數衰減到 1/e', () => {
    const v = decayVelocity(1, 325);
    expect(v).toBeCloseTo(Math.E ** -1, 5);
  });
  it('負方向也對稱衰減', () => {
    const v = decayVelocity(-2, 100);
    expect(v).toBeLessThan(0);
    expect(Math.abs(v)).toBeLessThan(2);
  });
});

describe('clampFlingVelocity（噴不噴、飛多遠）', () => {
  it('太慢不噴', () => {
    expect(clampFlingVelocity(MIN_FLING_SPEED - 0.001)).toBe(0);
    expect(clampFlingVelocity(0)).toBe(0);
  });
  it('鉗到上限', () => {
    expect(clampFlingVelocity(99)).toBe(MAX_FLING_SPEED);
    expect(clampFlingVelocity(-99)).toBe(-MAX_FLING_SPEED);
  });
  it('非數字回 0', () => {
    expect(clampFlingVelocity(NaN)).toBe(0);
    expect(clampFlingVelocity(Infinity)).toBe(0);
  });
});

describe('flingStep（慣性單步）', () => {
  it('往前滑且速度衰減', () => {
    const r = flingStep(100, 1000, 2, 16);
    expect(r.scrollTop).toBeGreaterThan(100);
    expect(Math.abs(r.velocity)).toBeLessThan(2);
    expect(r.done).toBe(false);
  });
  it('撞到底（scrollTop<=0）就停', () => {
    const r = flingStep(5, 1000, -2, 16); // 往上飛超過 0
    expect(r.scrollTop).toBe(0);
    expect(r.velocity).toBe(0);
    expect(r.done).toBe(true);
  });
  it('撞到頂（>=maxScroll）就停', () => {
    const r = flingStep(995, 1000, 2, 16);
    expect(r.scrollTop).toBe(1000);
    expect(r.done).toBe(true);
  });
  it('速度降到門檻以下就結束', () => {
    // 極小速度，一步就低於 MIN_FLING_SPEED
    const r = flingStep(500, 1000, MIN_FLING_SPEED + 0.0001, 16);
    expect(r.done).toBe(true);
  });
});