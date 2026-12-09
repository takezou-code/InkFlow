import { describe, expect, it } from 'vitest';
import { TwoFingerPan } from '../src/touch/twoFingerPan';

describe('TwoFingerPan（兩指垂直捲動）', () => {
  it('第一指不啟動，第二指才開始', () => {
    const pan = new TwoFingerPan();
    expect(pan.down(1, 10, 100)).toBe(false);
    expect(pan.active).toBe(false);
    expect(pan.down(2, 10, 200)).toBe(true);
    expect(pan.active).toBe(true);
    expect(pan.touchCount).toBe(2);
  });

  it('回傳兩指平均 Y 的位移', () => {
    const pan = new TwoFingerPan();
    pan.down(1, 10, 100);
    pan.down(2, 10, 200); // 平均 150
    // 第一指 +10 → 平均 155，位移 +5
    expect(pan.move(1, 10, 110)).toBeCloseTo(5, 5);
    // 第二指 +20 → 平均 165，位移 +10
    expect(pan.move(2, 10, 220)).toBeCloseTo(10, 5);
  });

  it('第三指加入不產生跳動', () => {
    const pan = new TwoFingerPan();
    pan.down(1, 0, 100);
    pan.down(2, 0, 200);
    pan.move(1, 0, 110); // 平均 155
    pan.down(3, 0, 1000); // 平均值大幅改變，但不該算成位移
    expect(pan.move(3, 0, 1000)).toBe(0);
    // 三指各 +10 → 平均 +10
    expect(pan.move(1, 0, 120)).toBeCloseTo(10 / 3, 5);
    expect(pan.move(2, 0, 210)).toBeCloseTo(10 / 3, 5);
    expect(pan.move(3, 0, 1010)).toBeCloseTo(10 / 3, 5);
  });

  it('三指抬起一指後不跳動，剩兩指可繼續', () => {
    const pan = new TwoFingerPan();
    pan.down(1, 0, 100);
    pan.down(2, 0, 200);
    pan.down(3, 0, 300);
    pan.up(3);
    expect(pan.active).toBe(true);
    expect(pan.move(1, 0, 100)).toBe(0);
    expect(pan.move(1, 0, 110)).toBeCloseTo(5, 5);
  });

  it('少於兩指就結束，剩下的手指不會接續捲動', () => {
    const pan = new TwoFingerPan();
    pan.down(1, 0, 100);
    pan.down(2, 0, 200);
    pan.up(2);
    expect(pan.active).toBe(false);
    expect(pan.move(1, 0, 160)).toBe(0);
  });

  it('clear 清掉所有狀態', () => {
    const pan = new TwoFingerPan();
    pan.down(1, 0, 100);
    pan.down(2, 0, 200);
    pan.clear();
    expect(pan.active).toBe(false);
    expect(pan.touchCount).toBe(0);
    expect(pan.move(1, 0, 300)).toBe(0);
  });
});
