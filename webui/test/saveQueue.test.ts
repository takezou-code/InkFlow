import { describe, expect, it } from 'vitest';
import { createSaveQueue, type StrokeSaver } from '../src/ink/saveQueue';
import type { InkStroke } from '../src/ink/inkMath';

function stroke(id: string): InkStroke {
  return {
    id,
    anchor: { key: 'tA', hint: '段落', left: 0, top: 0 },
    color: '#000',
    width: 2.5,
    points: [{ dx: 0, dy: 0, w: 1 }],
  };
}

const tick = () => new Promise<void>((r) => setTimeout(r, 0));

/** 每次 save 都停在 pending，測試手動 resolve／reject，才能驗證「序列」與「合併」。 */
function controllableSaver() {
  const calls: Array<{ docId: string; ids: string[] }> = [];
  // resolve/reject 必須成對排隊：分開兩條隊列會在「先 reject 一筆、再 resolve 下一筆」時錯位。
  const pendingCalls: Array<{ resolve: () => void; reject: (e: unknown) => void }> = [];
  const saver: StrokeSaver = {
    save: (docId, strokes) =>
      new Promise<void>((resolve, reject) => {
        calls.push({ docId, ids: strokes.map((s) => s.id) });
        pendingCalls.push({ resolve, reject });
      }),
  };
  return {
    calls,
    saver,
    resolveNext: () => pendingCalls.shift()?.resolve(),
    rejectNext: (e: unknown) => pendingCalls.shift()?.reject(e),
  };
}

describe('createSaveQueue', () => {
  it('同一時間只有一個 save 在飛，完成後才寫下一筆', async () => {
    const { calls, saver, resolveNext } = controllableSaver();
    const q = createSaveQueue(saver);
    q.schedule('d1', [stroke('a')]);
    q.schedule('d1', [stroke('b')]);
    expect(calls).toEqual([{ docId: 'd1', ids: ['a'] }]);
    resolveNext();
    await tick();
    expect(calls).toEqual([
      { docId: 'd1', ids: ['a'] },
      { docId: 'd1', ids: ['b'] },
    ]);
    resolveNext();
    await q.flush();
  });

  it('飛行中多次排隊 → 只留最新快照（合併）', async () => {
    const { calls, saver, resolveNext } = controllableSaver();
    const q = createSaveQueue(saver);
    q.schedule('d1', [stroke('a')]);
    q.schedule('d1', [stroke('b')]);
    q.schedule('d1', [stroke('c')]);
    resolveNext();
    await tick();
    expect(calls.map((c) => c.ids)).toEqual([['a'], ['c']]);
    resolveNext();
    await q.flush();
  });

  it('不同文件各自保留，切換文件不丟舊文件的快照', async () => {
    const { calls, saver, resolveNext } = controllableSaver();
    const q = createSaveQueue(saver);
    q.schedule('d1', [stroke('a')]);
    q.schedule('d2', [stroke('b')]);
    resolveNext();
    await tick();
    expect(calls).toEqual([
      { docId: 'd1', ids: ['a'] },
      { docId: 'd2', ids: ['b'] },
    ]);
    resolveNext();
    await q.flush();
  });

  it('flush 等全部寫完才回', async () => {
    const { saver, resolveNext } = controllableSaver();
    const q = createSaveQueue(saver);
    q.schedule('d1', [stroke('a')]);
    let done = false;
    const p = q.flush().then(() => {
      done = true;
    });
    await tick();
    expect(done).toBe(false);
    resolveNext();
    await p;
    expect(done).toBe(true);
  });

  it('一次 save 失敗不阻塞後續：錯誤回報後繼續寫下一筆', async () => {
    const { calls, saver, resolveNext, rejectNext } = controllableSaver();
    const errors: unknown[] = [];
    const q = createSaveQueue(saver, (e) => errors.push(e));
    q.schedule('d1', [stroke('a')]);
    q.schedule('d1', [stroke('b')]);
    rejectNext(new Error('boom'));
    await tick();
    expect(errors.length).toBe(1);
    expect(calls.map((c) => c.ids)).toEqual([['a'], ['b']]);
    resolveNext();
    await q.flush();
  });

  it('dispose 後不再接受新快照，但已排的照常寫完', async () => {
    const { calls, saver, resolveNext } = controllableSaver();
    const q = createSaveQueue(saver);
    q.schedule('d1', [stroke('a')]);
    q.schedule('d1', [stroke('b')]);
    const done = q.dispose();
    q.schedule('d1', [stroke('c')]);
    resolveNext();
    await tick();
    resolveNext();
    await done;
    expect(calls.map((c) => c.ids)).toEqual([['a'], ['b']]);
  });
});
