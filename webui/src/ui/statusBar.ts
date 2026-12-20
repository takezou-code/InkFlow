import { icon } from './icons';

export type SaveState = 'saved' | 'saving';

export interface StatusBar {
  el: HTMLElement;
  setSaveState(state: SaveState): void;
  /** 字數估算（CJK 字元＋非空白 ASCII 詞元）與無法渲染的公式數 */
  setStats(charCount: number, mathWarnings: number): void;
  /** M1 驗收用：顯示錯誤提示（如 localStorage 寫入被拒） */
  showError(msg: string): void;
  clearError(): void;
}

/**
 * 底部狀態行：已儲存 ●黑 / 儲存中 ●橙 / 估算字數 / N 條公式無法渲染 警示 / 錯誤提示。
 */
export function createStatusBar(parent: HTMLElement): StatusBar {
  const el = document.createElement('div');
  el.className = 'status-bar';

  const stateDot = document.createElement('span');
  stateDot.className = 'status-dot saved';

  const stateText = document.createElement('span');
  stateText.className = 'status-text';
  stateText.textContent = '已儲存';

  const stats = document.createElement('span');
  stats.className = 'status-stats';
  stats.textContent = '0 字';

  const warn = document.createElement('span');
  warn.className = 'status-warn';
  warn.hidden = true;

  const error = document.createElement('span');
  error.className = 'status-error';
  error.hidden = true;

  el.append(stateDot, stateText, stats, warn, error);
  parent.appendChild(el);

  return {
    el,
    setSaveState(state: SaveState) {
      stateDot.classList.toggle('saved', state === 'saved');
      stateDot.classList.toggle('saving', state === 'saving');
      stateText.textContent = state === 'saved' ? '已儲存' : '儲存中';
    },
    setStats(charCount: number, mathWarnings: number) {
      stats.textContent = `${charCount} 字`;
      if (mathWarnings > 0) {
        warn.innerHTML = `${icon('warn')} ${mathWarnings} 條公式無法渲染`;
        warn.hidden = false;
      } else {
        warn.hidden = true;
      }
    },
    showError(msg: string) {
      error.textContent = msg;
      error.hidden = false;
    },
    clearError() {
      error.hidden = true;
    },
  };
}
