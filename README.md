# @snxstudio/capacitor-scanner

A full-screen barcode scanner for Capacitor apps (Android and iOS), tuned for warehouse and shipping labels.

The user lines up a code inside an aiming box. When the code is read, the phone beeps, vibrates and flashes the screen green, and the scanner closes or, in continuous mode, keeps going. If you pass a list of expected codes, anything not on the list gets a red flash, a low error tone and a double vibration instead.

- Android decodes with [zxing-cpp](https://github.com/zxing-cpp/zxing-cpp) at full camera resolution, reading only the aiming box. When the plain frame fails, it tries a copy smoothed along the bars, which rescues most real thermal and laser labels.
- iOS uses Apple's built-in barcode reader (`AVCaptureMetadataOutput`) at 4K, limited to the aiming box.
- A code is accepted after it reads the same way in 2 frames within 1.5 s. ITF, Codabar, Code 39 and values shorter than 6 characters need 5 frames, because single-frame misreads happen mostly on those.
- While the scanner is open, Android raises media volume to full and puts it back on close. iOS does not let apps change the volume, so the beep plays at the user's volume, and plays even with the silent switch on.

## Install

```
npm install @snxstudio/capacitor-scanner
npx cap sync
```

If the app lists plugins in `capacitor.config.ts` under `includePlugins`, add `'@snxstudio/capacitor-scanner'` there.

**iOS:** the app's `Info.plist` must have `NSCameraUsageDescription`. **Android:** the plugin adds the camera and vibrate permissions itself. Both platforms ask for camera access on the first scan.

Requirements: Capacitor 8, Android 8.0 (API 26) or later, iOS 15 or later.

## Usage

### Scan one code

```ts
import { Scanner } from '@snxstudio/capacitor-scanner';

try {
  const { code, format } = await Scanner.scan({ hint: 'Scan the carton label' });
  // code: 'PKG-2026-000418', format: 'CODE_128'
} catch (e: any) {
  if (e.code === 'cancelled') return; // user tapped Close or Back
  throw e;
}
```

### Check against expected codes (picking, loading)

```ts
const result = await Scanner.scan({
  hint: 'Scan item for order 1042',
  expected: ['PKG-2026-000418'],
});
if (!result.matched) {
  // the user already got red, error-tone feedback; show what was scanned instead
}
```

In single mode the scanner closes after the first code either way, and `matched` tells you whether it was on the list.

### Scan many codes (receiving, counting)

```ts
const handle = await Scanner.addListener('scan', (scan) => {
  // fires once per new code while the scanner is open
  console.log(scan.code, scan.matched);
});

const { scans } = await Scanner.scan({
  continuous: true,
  hint: 'Scan all cartons on the pallet',
  expected: ['PKG-2026-000418', 'PKG-2026-000415'],
});
await handle.remove();
// scans: every distinct code, in order, once each
```

The scanner stays open until the user taps Close, and it never rejects with `cancelled`. Closing without scanning gives `scans: []`. A code already scanned in this session is ignored, so holding a label in view does not count it twice. The hint changes to "3 scanned", and says when the last code was not expected.

### Limit barcode types

```ts
await Scanner.scan({ formats: ['CODE_128', 'QR_CODE'] });
```

Fewer types scan faster and give fewer wrong reads. Without `formats`, all types below are read.

## API

### `scan(options?)`

| Option | Type | Default | Meaning |
|---|---|---|---|
| `hint` | `string` | `'Point at a barcode'` | Text above the aiming box. |
| `formats` | `BarcodeFormat[]` | all | Barcode types to look for. |
| `expected` | `string[]` | none | Codes the user should scan. Codes not on the list get red feedback and `matched: false`. |
| `continuous` | `boolean` | `false` | Keep scanning until Close, and resolve with all codes. |

Resolves with:

- single mode: `ScanResult` = `{ code: string, format: BarcodeFormat, matched?: boolean }`
- continuous mode: `{ scans: ScanResult[] }`

`matched` is only present when `expected` was given.

Rejects with an error whose `code` is:

| `code` | When |
|---|---|
| `cancelled` | The user closed a single-mode scanner without a read. |
| `permission_denied` | The user refused camera access. |
| `invalid_format` | `formats` has a name not in the list below. |

### `addListener('scan', listener)`

Calls `listener(ScanResult)` for each accepted code during a continuous scan. Returns a handle; call `handle.remove()` when done, or `Scanner.removeAllListeners()`.

### `BarcodeFormat`

`CODE_128`, `CODE_39`, `CODABAR`, `DATA_MATRIX`, `EAN_8`, `EAN_13`, `UPC_A`, `UPC_E`, `ITF`, `PDF_417`, `QR_CODE`

Platform differences:

- iOS reports UPC-A codes as `EAN_13` with a leading `0`, so the same label can return `UPC_A` / `012345678905` on Android and `EAN_13` / `0012345678905` on iOS.
- Codabar needs iOS 15.4 or later.
- ITF-14 is reported as `ITF` on both platforms.

## Scanning tips for users

- Fit the whole barcode, with a little white space at each end, inside the box.
- Hold the phone 10–15 cm away. Closer than about 10 cm, most phones cannot focus. On iPhones with more than one rear camera, the scanner switches to the close-up lens by itself.
- Use Torch in dim aisles.

Labels with very long values (30 characters or more) and thin bars are hard for any phone camera. If a label type often fails, print its barcode wider (narrowest bar at least 0.25 mm) or encode a shorter ID.

## Development

```
npm install
npm run build          # TypeScript to dist/
cd android && ./gradlew assembleRelease   # builds the Android library on its own
```

iOS has no standalone build. Add the package to a Capacitor app with `npm install /path/to/capacitor-scanner`, run `npx cap sync`, and build the app in Xcode.

The Android code is Java, not Kotlin, on purpose. zxing-cpp is built with Kotlin 2.3, and apps on an older Kotlin (many Capacitor apps are on 2.1) could not compile a Kotlin plugin that calls it. Java code has no such limit.

Scanning settings (resolution, smoothing, confirmation rules) were tuned on real thermal and laser-printed labels. Test changes on printed labels with long values before changing them.

### Publish

Bump `version` in `package.json`, then `npm publish` (needs publish rights on the `@snxstudio` npm org).

## Licence

MIT
