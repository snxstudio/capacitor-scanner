import { WebPlugin } from '@capacitor/core';
import type { ScannerPlugin } from './definitions';

export class ScannerWeb extends WebPlugin implements Pick<ScannerPlugin, 'scan'> {
  async scan(): Promise<never> {
    throw this.unavailable('Scanner is only available on Android and iOS');
  }
}
