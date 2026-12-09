import { describe, it, expect, afterEach } from 'vitest';
import { forcedTheme, applyForcedTheme } from '../src/ui/themeOverride';

describe('forcedTheme', () => {
  it('?theme=dark → dark', () => expect(forcedTheme('?theme=dark')).toBe('dark'));
  it('?theme=light → light', () => expect(forcedTheme('?theme=light')).toBe('light'));
  it('?theme=banana → null（不認非法值）', () => expect(forcedTheme('?theme=banana')).toBeNull());
  it('無 theme 參數 → null', () => expect(forcedTheme('?docId=abc')).toBeNull());
  it('空字串 → null', () => expect(forcedTheme('')).toBeNull());
});

describe('applyForcedTheme', () => {
  afterEach(() => {
    delete document.documentElement.dataset.theme;
  });

  it('強制 dark → documentElement.dataset.theme = dark', () => {
    expect(applyForcedTheme('?theme=dark')).toBe('dark');
    expect(document.documentElement.dataset.theme).toBe('dark');
  });

  it('未強制 → 不寫 dataset.theme', () => {
    expect(applyForcedTheme('?docId=abc')).toBeNull();
    expect(document.documentElement.dataset.theme).toBeUndefined();
  });
});
