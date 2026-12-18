import { describe, expect, it } from 'vitest';
import {
  INK_WIDTH,
  sensitivityFromVelocityWidth,
  smoothWidth,
  widthFor,
} from '../src/ink/inkWidth';

/**
 * 與 `shared/src/commonTest/.../InkWidthModelTest.kt` 同一組向量。
 * 兩邊各自釘住同一個數字：任一端偷改常數，那一端的測試就會紅。
 */
describe('inkWidth (mirror of InkWidthModel)', () => {
  it('pins the tablet numbers exactly', () => {
    // maxW = 4 * 1.7 = 6.8, minW = 4 * 0.25 = 1.0
    // vMapped = 0 -> target = maxW = 6.8
    // smoothOld = 0.95 - 0.45 * 0.33 = 0.8015
    // 4 * 0.8015 + 6.8 * 0.1985 = 4.5558
    const w = widthFor(0, 16, 4, 4, false, INK_WIDTH.sensitivity, INK_WIDTH.responsiveness);
    expect(w).toBeCloseTo(4.5558, 4);
  });

  it('a slow stroke is thicker than a fast one and stays in range', () => {
    const base = 4;
    const slow = widthFor(1, 100, base, base, false);
    const fast = widthFor(120, 8, base, base, false);
    expect(slow).toBeGreaterThan(fast);
    expect(slow).toBeLessThanOrEqual(base * 1.7);
    expect(fast).toBeGreaterThanOrEqual(base * 0.25);
  });

  it('a highlighter never thins', () => {
    expect(widthFor(0, 16, 1, 4, true)).toBe(4);
    expect(widthFor(400, 8, 1, 4, true)).toBe(4);
  });

  it('dt=0 cannot divide by zero', () => {
    expect(Number.isFinite(widthFor(10, 0, 1, 1, false))).toBe(true);
  });

  it('eases instead of stepping', () => {
    const first = widthFor(0, 16, 1, 1, false);
    const sudden = widthFor(400, 8, first, 1, false);
    expect(sudden).toBeGreaterThan(0.25);
    expect(sudden).toBeLessThan(first);
  });

  it('smoothing moves towards the target without jumping', () => {
    const eased = smoothWidth(1, 10, 0.33);
    expect(eased).toBeGreaterThan(1);
    expect(eased).toBeLessThan(10);
  });

  it('maps the shell velocityWidth back to sensitivity', () => {
    // FlowEditorParams: 0.5..2.0 -> 0..100
    expect(sensitivityFromVelocityWidth(0)).toBeCloseTo(0.5, 6);
    expect(sensitivityFromVelocityWidth(100)).toBeCloseTo(2.0, 6);
    expect(sensitivityFromVelocityWidth(33.3333)).toBeCloseTo(1.0, 3);
    expect(sensitivityFromVelocityWidth(Number.NaN)).toBeCloseTo(0.5, 6);
  });
});
