/**
 * 筆寬／速度曲線的 Web 對等：`InkWidthModel` 的逐行移植。
 *
 * 唯一真相在平板：`shared/src/commonMain/kotlin/com/vic/inkflow/util/InkWidthModel.kt`
 * （它的 KDoc 就是在警告「兩邊手抄常數一定會漂移」）。網頁端不能 import Kotlin，
 * 所以這裡保留第二份實作，但**同樣的常數、同樣的公式、同樣的測試向量**：
 * `InkWidthModelTest.kt` 與 `webui/test/inkWidth.test.kt` 兩邊釘住同一個數字
 * （4.5558），任何一邊偷改常數都會在那一邊的測試紅掉。
 *
 * 改這裡之前先讀 Kotlin 檔；改完把兩邊測試一起跑。
 */

export const INK_WIDTH = {
  /** 最粗／最細相對基準寬的倍數（平板 1.7 / 0.25）。 */
  maxMult: 1.7,
  minMult: 0.25,
  /** 速度門檻 = 0.7 / sensitivity（平板 `VELOCITY_BASE`）。 */
  velocityBase: 0.7,
  /** 平板預設「粗細跟手速度」。 */
  sensitivity: 0.8,
  /** 平板預設「提筆變細強度」。 */
  responsiveness: 0.33,
} as const;

/**
 * 從殼層傳進來的 `velocityWidth`（0..100）反推 sensitivity。
 *
 * 正映射在 `app/.../ui/FlowEditorParams.kt`：
 * `velocityWidth = ((sensitivity - 0.5) / 1.5) * 100`，所以這裡是它的反函數。
 */
export function sensitivityFromVelocityWidth(percent0to100: number): number {
  const p = Number.isFinite(percent0to100) ? Math.max(0, Math.min(100, percent0to100)) : 0;
  return 0.5 + 1.5 * (p / 100);
}

/**
 * 把寬度從上一個樣本緩動到目標值（與平板同一個函式）。
 *
 * 壓感在取樣之間會跳動，直接用目標值會讓粗細逐點跳（「竹節」）。
 * responsiveness 0 = 遲鈍，1 = 靈敏。
 */
export function smoothWidth(
  previousWidth: number,
  targetWidth: number,
  responsiveness: number = INK_WIDTH.responsiveness,
): number {
  const r = Math.max(0, Math.min(1, responsiveness));
  const smoothOld = 0.95 - 0.45 * r;
  return previousWidth * smoothOld + targetWidth * (1 - smoothOld);
}

/**
 * 段末樣本的寬度（絕對單位，與 [baseWidth] 同單位）。
 *
 * @param distPx 自上一個樣本移動的距離（px）。
 * @param dtMs 自上一個樣本經過的毫秒；夾到 >= 1，避免 dt=0 時速度無限大、寬度 NaN。
 * @param isHighlighter 螢光筆不隨速度變細（半透明筆一細就變成「斷字」）。
 */
export function widthFor(
  distPx: number,
  dtMs: number,
  previousWidth: number,
  baseWidth: number,
  isHighlighter: boolean,
  sensitivity: number = INK_WIDTH.sensitivity,
  responsiveness: number = INK_WIDTH.responsiveness,
): number {
  if (isHighlighter) return baseWidth;

  const dt = Math.max(1, dtMs);
  const velocity = distPx / dt;
  const sens = Math.max(0.1, sensitivity);

  const maxW = baseWidth * INK_WIDTH.maxMult;
  const minW = baseWidth * INK_WIDTH.minMult;

  const velocityThreshold = INK_WIDTH.velocityBase / sens;
  const vMapped = Math.max(0, Math.min(1, velocity / velocityThreshold));
  const velocityTarget = minW + (maxW - minW) * (1 - vMapped);

  return smoothWidth(previousWidth, velocityTarget, responsiveness);
}
