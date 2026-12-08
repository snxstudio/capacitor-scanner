import AVFoundation
import Capacitor

@objc(ScannerPlugin)
public class ScannerPlugin: CAPPlugin, CAPBridgedPlugin {
    public let identifier = "ScannerPlugin"
    public let jsName = "Scanner"
    public let pluginMethods: [CAPPluginMethod] = [
        CAPPluginMethod(name: "scan", returnType: CAPPluginReturnPromise)
    ]

    @objc func scan(_ call: CAPPluginCall) {
        let formats = call.getArray("formats", String.self) ?? []
        if let unknown = formats.first(where: { ScannerViewController.all_formats[$0] == nil }) {
            call.reject("Unknown barcode format: \(unknown)", "invalid_format")
            return
        }
        let expected = call.getArray("expected", String.self)
        let continuous = call.getBool("continuous") ?? false
        AVCaptureDevice.requestAccess(for: .video) { granted in
            DispatchQueue.main.async {
                if !granted {
                    call.reject("Camera permission denied", "permission_denied")
                    return
                }
                let scanner = ScannerViewController()
                scanner.hint = call.getString("hint") ?? "Point at a barcode"
                scanner.wanted = formats
                scanner.expected = expected.map { Set($0) }
                scanner.continuous = continuous
                scanner.on_scan = { scan in self.notifyListeners("scan", data: scan) }
                scanner.on_done = { scans in
                    if continuous {
                        call.resolve(["scans": scans])
                    } else if let first = scans.first {
                        call.resolve(first)
                    } else {
                        call.reject("User cancelled", "cancelled")
                    }
                }
                scanner.modalPresentationStyle = .fullScreen
                self.bridge?.viewController?.present(scanner, animated: true)
            }
        }
    }
}
