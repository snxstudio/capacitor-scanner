import type { PluginListenerHandle } from '@capacitor/core';

export type BarcodeFormat =
  | 'CODE_128'
  | 'CODE_39'
  | 'CODABAR'
  | 'DATA_MATRIX'
  | 'EAN_8'
  | 'EAN_13'
  | 'UPC_A'
  | 'UPC_E'
  | 'ITF'
  | 'PDF_417'
  | 'QR_CODE';

export interface ScanOptions {
  /** Text shown above the aiming box. Default: "Point at a barcode". */
  hint?: string;
  /** Barcode types to look for. Fewer types scan faster. Default: all of BarcodeFormat. */
  formats?: BarcodeFormat[];
  /** Codes the user is meant to scan. Anything else gets red, error feedback and matched: false. */
  expected?: string[];
  /** Keep the scanner open and collect codes until the user taps Close. */
  continuous?: boolean;
}

export interface ScanResult {
  code: string;
  format: BarcodeFormat;
  /** Only present when expected was given: whether code is in that list. */
  matched?: boolean;
}

export interface ScanManyResult {
  /** Every distinct code accepted, in scan order. Empty if the user closed without scanning. */
  scans: ScanResult[];
}

export interface ScannerPlugin {
  /**
   * Opens the full-screen scanner.
   * Single mode resolves with the first accepted code; continuous mode resolves when the user taps Close.
   * Rejects with code 'cancelled' (single mode only), 'permission_denied' or 'invalid_format'.
   */
  scan(options?: ScanOptions & { continuous?: false }): Promise<ScanResult>;
  scan(options: ScanOptions & { continuous: true }): Promise<ScanManyResult>;

  /** Fires for every accepted code while a continuous scan is open. */
  addListener(event: 'scan', listener: (result: ScanResult) => void): Promise<PluginListenerHandle>;

  removeAllListeners(): Promise<void>;
}
