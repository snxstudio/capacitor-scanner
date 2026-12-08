import AVFoundation
import AudioToolbox
import UIKit

class ScannerViewController: UIViewController, AVCaptureMetadataOutputObjectsDelegate {
    static let all_formats: [String: [AVMetadataObject.ObjectType]] = {
        // iOS reads UPC-A as EAN-13 with a leading 0, so those codes come back as EAN_13
        var all: [String: [AVMetadataObject.ObjectType]] = [
            "CODE_128": [.code128], "CODE_39": [.code39], "DATA_MATRIX": [.dataMatrix], "EAN_8": [.ean8],
            "EAN_13": [.ean13], "UPC_A": [.ean13], "UPC_E": [.upce], "ITF": [.interleaved2of5, .itf14],
            "PDF_417": [.pdf417], "QR_CODE": [.qr]
        ]
        if #available(iOS 15.4, *) {
            all["CODABAR"] = [.codabar]
        }
        return all
    }()

    var hint = ""
    var wanted: [String] = []
    var expected: Set<String>?
    var continuous = false
    var on_scan: (([String: Any]) -> Void)?
    var on_done: (([[String: Any]]) -> Void)?
    var scans: [[String: Any]] = []
    var accepted = Set<String>()

    let session = AVCaptureSession()
    let metadata = AVCaptureMetadataOutput()
    let preview = AVCaptureVideoPreviewLayer()
    let dim = CAShapeLayer()
    let brackets = CAShapeLayer()
    let hint_label = UILabel()
    let flash = UIView()
    let close_button = UIButton(type: .system)
    let torch_button = UIButton(type: .system)
    var device: AVCaptureDevice?
    var beep: AVAudioPlayer?
    var error_tone: AVAudioPlayer?
    var category_before = AVAudioSession.sharedInstance().category
    var seen: [String: [TimeInterval]] = [:]
    var done = false
    var formats: [AVMetadataObject.ObjectType: String] = [:]

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .black
        for name in wanted.isEmpty ? Array(ScannerViewController.all_formats.keys) : wanted {
            for type in ScannerViewController.all_formats[name] ?? [] {
                formats[type] = name == "UPC_A" ? "EAN_13" : name
            }
        }

        preview.session = session
        preview.videoGravity = .resizeAspectFill
        view.layer.addSublayer(preview)
        dim.fillRule = .evenOdd
        dim.fillColor = UIColor(white: 0, alpha: 0.45).cgColor
        view.layer.addSublayer(dim)
        brackets.strokeColor = UIColor.white.cgColor
        brackets.fillColor = nil
        brackets.lineWidth = 5
        brackets.lineCap = .round
        view.layer.addSublayer(brackets)
        hint_label.text = hint
        hint_label.textColor = .white
        hint_label.textAlignment = .center
        hint_label.font = .systemFont(ofSize: 17, weight: .medium)
        view.addSubview(hint_label)
        flash.alpha = 0
        flash.isUserInteractionEnabled = false
        view.addSubview(flash)
        close_button.setTitle("Close", for: .normal)
        torch_button.setTitle("Torch", for: .normal)
        for button in [close_button, torch_button] {
            button.tintColor = .white
            button.titleLabel?.font = .systemFont(ofSize: 18, weight: .semibold)
            view.addSubview(button)
        }
        close_button.addTarget(self, action: #selector(close_tapped), for: .touchUpInside)
        torch_button.addTarget(self, action: #selector(torch_tapped), for: .touchUpInside)

        // a short high beep for a good scan and a long low tone for an error, built here so the plugin ships no sound files
        for (hz, ms) in [(2700.0, 150), (400.0, 400)] {
            let rate = 44100
            let count = rate * ms / 1000
            var wav = Data("RIFF".utf8)
            withUnsafeBytes(of: UInt32(36 + count * 2).littleEndian) { wav.append(contentsOf: $0) }
            wav.append(contentsOf: Data("WAVEfmt ".utf8))
            for value in [UInt32(16), UInt32(1 | 1 << 16), UInt32(rate), UInt32(rate * 2), UInt32(2 | 16 << 16)] {
                withUnsafeBytes(of: value.littleEndian) { wav.append(contentsOf: $0) }
            }
            wav.append(contentsOf: Data("data".utf8))
            withUnsafeBytes(of: UInt32(count * 2).littleEndian) { wav.append(contentsOf: $0) }
            for i in 0..<count {
                let fade = min(1.0, Double(min(i, count - i)) / 400)
                let sample = Int16(sin(2 * Double.pi * hz * Double(i) / Double(rate)) * 30000 * fade)
                withUnsafeBytes(of: sample.littleEndian) { wav.append(contentsOf: $0) }
            }
            let player = try? AVAudioPlayer(data: wav)
            player?.prepareToPlay()
            if ms == 150 {
                beep = player
            } else {
                error_tone = player
            }
        }
        // warehouses are loud: play the beep even when the silent switch is on
        try? AVAudioSession.sharedInstance().setCategory(.playback, options: .mixWithOthers)

        // virtual multi-camera devices switch to the ultra wide lens on their own when a label is too close to focus
        device = AVCaptureDevice.DiscoverySession(
            deviceTypes: [.builtInTripleCamera, .builtInDualWideCamera, .builtInDualCamera, .builtInWideAngleCamera],
            mediaType: .video,
            position: .back
        ).devices.first
        guard let device = device, let input = try? AVCaptureDeviceInput(device: device),
              session.canAddInput(input), session.canAddOutput(metadata) else {
            hint_label.text = "Camera unavailable"
            return
        }
        // long warehouse codes have about 350 bars, which need more than 1080p to stay readable
        session.sessionPreset = session.canSetSessionPreset(.hd4K3840x2160) ? .hd4K3840x2160 : .hd1920x1080
        session.addInput(input)
        session.addOutput(metadata)
        metadata.setMetadataObjectsDelegate(self, queue: .main)
        metadata.metadataObjectTypes = formats.keys.filter { metadata.availableMetadataObjectTypes.contains($0) }
        if (try? device.lockForConfiguration()) != nil {
            if device.isFocusModeSupported(.continuousAutoFocus) {
                device.focusMode = .continuousAutoFocus
            }
            if device.isAutoFocusRangeRestrictionSupported {
                device.autoFocusRangeRestriction = .near
            }
            device.unlockForConfiguration()
        }
        DispatchQueue.global(qos: .userInitiated).async {
            self.session.startRunning()
            DispatchQueue.main.async { self.view.setNeedsLayout() }
        }
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        let w = view.bounds.width
        let h = view.bounds.height
        let box = CGRect(x: w * 0.08, y: h * 0.36, width: w * 0.84, height: h * 0.20)
        preview.frame = view.bounds
        flash.frame = view.bounds
        let outside = UIBezierPath(rect: view.bounds)
        outside.append(UIBezierPath(roundedRect: box, cornerRadius: 14))
        dim.path = outside.cgPath
        let corners = UIBezierPath()
        let corner_list: [(CGFloat, CGFloat, CGFloat, CGFloat)] = [
            (box.minX, box.minY, 1, 1), (box.maxX, box.minY, -1, 1), (box.minX, box.maxY, 1, -1), (box.maxX, box.maxY, -1, -1)
        ]
        for (x, y, dx, dy) in corner_list {
            corners.move(to: CGPoint(x: x + dx * 32, y: y))
            corners.addLine(to: CGPoint(x: x, y: y))
            corners.addLine(to: CGPoint(x: x, y: y + dy * 32))
        }
        brackets.path = corners.cgPath
        hint_label.frame = CGRect(x: 0, y: box.minY - 44, width: w, height: 28)
        close_button.frame = CGRect(x: 16, y: view.safeAreaInsets.top + 8, width: 80, height: 44)
        torch_button.frame = CGRect(x: w - 96, y: view.safeAreaInsets.top + 8, width: 80, height: 44)
        if session.isRunning {
            metadata.rectOfInterest = preview.metadataOutputRectConverted(fromLayerRect: box)
        }
    }

    func metadataOutput(_ output: AVCaptureMetadataOutput, didOutput objects: [AVMetadataObject], from connection: AVCaptureConnection) {
        if done { return }
        let now = ProcessInfo.processInfo.systemUptime
        for object in objects {
            guard let readable = object as? AVMetadataMachineReadableCodeObject, let code = readable.stringValue, !code.isEmpty else { continue }
            let format = formats[readable.type] ?? readable.type.rawValue
            let times = (seen[code] ?? []).filter { now - $0 <= 1.5 } + [now]
            seen[code] = times
            // wrong values show up in single frames, mostly on formats without a check digit and on short values
            let weak = format.hasPrefix("ITF") || format == "CODABAR" || format == "CODE_39" || code.count < 6
            if times.count < (weak ? 5 : 2) || !accepted.insert(code).inserted { continue }
            let matched = expected?.contains(code) ?? true
            var scan: [String: Any] = ["code": code, "format": format]
            if expected != nil {
                scan["matched"] = matched
            }
            scans.append(scan)
            let colour = matched
                ? UIColor(red: 46 / 255, green: 204 / 255, blue: 113 / 255, alpha: 1)
                : UIColor(red: 231 / 255, green: 76 / 255, blue: 60 / 255, alpha: 1)
            if matched {
                beep?.play()
                AudioServicesPlaySystemSound(kSystemSoundID_Vibrate)
            } else {
                error_tone?.play()
                AudioServicesPlaySystemSound(kSystemSoundID_Vibrate)
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.4) { AudioServicesPlaySystemSound(kSystemSoundID_Vibrate) }
            }
            brackets.strokeColor = colour.cgColor
            flash.backgroundColor = colour.withAlphaComponent(0.43)
            flash.alpha = 1
            UIView.animate(withDuration: 0.35, animations: { self.flash.alpha = 0 }) { _ in
                self.brackets.strokeColor = UIColor.white.cgColor
            }
            if continuous {
                hint_label.text = "\(scans.count) scanned" + (matched ? "" : " - last one not expected: \(code)")
                on_scan?(scan)
            } else {
                done = true
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) { self.finish() }
                return
            }
        }
    }

    @objc func close_tapped() {
        finish()
    }

    @objc func torch_tapped() {
        guard let device = device, device.hasTorch, (try? device.lockForConfiguration()) != nil else { return }
        device.torchMode = device.torchMode == .on ? .off : .on
        device.unlockForConfiguration()
    }

    func finish() {
        session.stopRunning()
        try? AVAudioSession.sharedInstance().setCategory(category_before)
        dismiss(animated: true) { self.on_done?(self.scans) }
    }
}
