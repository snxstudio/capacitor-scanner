import { registerPlugin } from '@capacitor/core';
import type { ScannerPlugin } from './definitions';

export * from './definitions';

export const Scanner = registerPlugin<ScannerPlugin>('Scanner', {
  web: () => import('./web').then((m) => new m.ScannerWeb()),
});
