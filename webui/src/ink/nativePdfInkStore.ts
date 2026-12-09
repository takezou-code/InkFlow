import type { PdfInkStore, PdfInkStroke } from '../pdfInk';

/** cefQuery 的結構（與 nativeBridge.ts 的全域宣告一致）。 */
interface Cef {
  (opts: {
    request: string;
    onSuccess: (response: string) => void;
    onFailure: (code: number, message: string) => void;
  }): void;
}

/** PDF 手寫筆跡的桌面储存：走同一條 JSON-RPC，低頻整體式（D8）。 */
export class NativePdfInkStore implements PdfInkStore {
  constructor(private readonly docUri: string) {}

  private call(method: string, args: unknown[]): Promise<unknown> {
    return new Promise((resolve, reject) => {
      const cef = window.cefQuery as Cef | undefined;
      if (!cef) {
        reject(new Error('cefQuery 不可用'));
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

  async load(): Promise<PdfInkStroke[]> {
    const raw = await this.call('listPdfStrokes', [this.docUri]);
    return Array.isArray(raw) ? (raw as PdfInkStroke[]) : [];
  }

  async save(_key: string, strokes: PdfInkStroke[]): Promise<void> {
    await this.call('savePdfStrokes', [this.docUri, strokes]);
  }
}
