/** PDF 檢視器共用的 JSON-RPC（JCEF cefQuery；dev 模式可直接丟出錯）。 */
export function cefCall(method: string, args: unknown[] = []): Promise<unknown> {
  return new Promise((resolve, reject) => {
    const cef = window.cefQuery;
    if (!cef) {
      reject(new Error('cefQuery 不可用（PDF 需在本機殼執行）'));
      return;
    }
    cef({
      request: JSON.stringify({ method, args }),
      onSuccess: (response) => {
        try {
          resolve(JSON.parse(response) as unknown);
        } catch (err) {
          reject(err);
        }
      },
      onFailure: (_code, message) => reject(new Error(message || '橋呼叫失敗')),
    });
  });
}

/** 方便從 JSON 取值（RPC 回傳可能是 error 物件）。 */
export function rpcObject(value: unknown): Record<string, unknown> {
  return value && typeof value === 'object' ? (value as Record<string, unknown>) : {};
}
