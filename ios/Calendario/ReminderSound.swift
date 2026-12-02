import UIKit
import AVFoundation
import UserNotifications
import UniformTypeIdentifiers

/// One melody setup: what to play, for how long, and how often to repeat it.
struct SoundCfg {
    var kind: String = "default"   // "default" (built-in beep) | "file" (audio file in Library/Sounds)
    var file: String = ""          // name of that file (a CAF made by this class)
    var dur: Int = 0               // 0 = the melody once; 1...29 = looped or cut to that many seconds
    var rep: Int = 1               // number of notifications in total
    var gap: Int = 5               // minutes between them
}

/// Reminder sound chosen in the settings (and, per reminder / plan / section, in its own menu). iOS plays notification
/// sounds itself, so the sound must be a file inside the app: the built-in beep, or an audio file the user picks,
/// converted to a short CAF (≤ 29 s) in Library/Sounds. A notification sound can last 30 s at most, so "play N seconds"
/// is limited to 29 s here; "repeat" is done with more notifications. The volume is the phone's ringer volume
/// (iOS does not let apps set it per notification).
final class ReminderSound: NSObject, UIDocumentPickerDelegate {
    static let shared = ReminderSound()

    private let defaults = UserDefaults.standard
    private var player: AVAudioPlayer?
    private var pickDone: (() -> Void)?
    private var itemDone: ((String?, String) -> Void)?     // (file name or nil, original name)

    private var kind: String { defaults.string(forKey: "snd_kind") ?? "default" }
    private var name: String { defaults.string(forKey: "snd_name") ?? "" }
    private var file: String { defaults.string(forKey: "snd_file") ?? "" }

    private var soundsDir: URL {
        let dir = FileManager.default.urls(for: .libraryDirectory, in: .userDomainMask)[0].appendingPathComponent("Sounds")
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    private func exists(_ fileName: String) -> Bool {
        !fileName.isEmpty && FileManager.default.fileExists(atPath: soundsDir.appendingPathComponent(fileName).path)
    }

    // MARK: - settings melody

    func globalCfg() -> SoundCfg {
        let dur = defaults.integer(forKey: "snd_dur")
        let rep = defaults.object(forKey: "snd_rep") as? Int ?? 1
        let gap = defaults.object(forKey: "snd_gap") as? Int ?? 5
        return SoundCfg(kind: kind, file: file, dur: min(max(dur, 0), 29), rep: min(max(rep, 1), 100), gap: min(max(gap, 1), 100))
    }

    func setTiming(dur: Int, rep: Int, gap: Int) {
        defaults.set(dur <= 0 ? 0 : min(dur, 29), forKey: "snd_dur")
        defaults.set(min(max(rep, 1), 100), forKey: "snd_rep")
        defaults.set(min(max(gap, 1), 100), forKey: "snd_gap")
    }

    func settingsJSON() -> String {
        let c = globalCfg()
        let obj: [String: Any] = ["kind": kind, "name": name, "volume": 100, "dur": c.dur, "rep": c.rep, "gap": c.gap]
        guard let data = try? JSONSerialization.data(withJSONObject: obj),
              let json = String(data: data, encoding: .utf8) else { return "{}" }
        return json
    }

    /// The page's melody object ({kind, uri: "ios:<file>", dur, rep, gap, ...}) -> setup
    func cfg(fromJSON json: String) -> SoundCfg? {
        guard let data = json.data(using: .utf8),
              let o = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return nil }
        let uri = o["uri"] as? String ?? ""
        let isFile = (o["kind"] as? String) == "file" && uri.hasPrefix("ios:")
        let dur = (o["dur"] as? NSNumber)?.intValue ?? 0
        let rep = (o["rep"] as? NSNumber)?.intValue ?? 1
        let gap = (o["gap"] as? NSNumber)?.intValue ?? 5
        return SoundCfg(kind: isFile ? "file" : "default", file: isFile ? String(uri.dropFirst(4)) : "",
                        dur: dur <= 0 ? 0 : min(dur, 29), rep: min(max(rep, 1), 100), gap: min(max(gap, 1), 100))
    }

    func notificationSound() -> UNNotificationSound { sound(for: globalCfg()) }

    func sound(for cfg: SoundCfg) -> UNNotificationSound {
        UNNotificationSound(named: UNNotificationSoundName(soundFileName(for: cfg)))
    }

    /// File name of the sound a notification must use for this setup (made on first use when it has to be looped or cut).
    func soundFileName(for cfg: SoundCfg) -> String {
        let srcName = (cfg.kind == "file" && exists(cfg.file)) ? cfg.file : "reminder_beep.wav"
        guard cfg.dur > 0 else { return srcName }
        let secs = min(cfg.dur, 29)
        let out = "L\(secs)_" + (srcName as NSString).deletingPathExtension + ".caf"
        if exists(out) { return out }
        let srcURL: URL? = srcName == "reminder_beep.wav"
            ? Bundle.main.url(forResource: "reminder_beep", withExtension: "wav")
            : soundsDir.appendingPathComponent(srcName)
        if let u = srcURL, loop(u, seconds: secs, to: soundsDir.appendingPathComponent(out)) { return out }
        return srcName
    }

    func useDefault() {
        defaults.set("default", forKey: "snd_kind")
        defaults.set("", forKey: "snd_name")
    }

    // MARK: - choose an audio file (settings melody)

    func pickFile(from controller: UIViewController, done: @escaping () -> Void) {
        pickDone = done
        itemDone = nil
        present(from: controller)
    }

    /// Own melody of a reminder / plan / section: answers with the file name made in Library/Sounds
    func pickItemFile(from controller: UIViewController, done: @escaping (String?, String) -> Void) {
        itemDone = done
        pickDone = nil
        present(from: controller)
    }

    private func present(from controller: UIViewController) {
        let picker = UIDocumentPickerViewController(forOpeningContentTypes: [.audio], asCopy: true)
        picker.delegate = self
        picker.allowsMultipleSelection = false
        controller.present(picker, animated: true)
    }

    func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
        if let done = itemDone {
            itemDone = nil
            guard let url = urls.first else { DispatchQueue.main.async { done(nil, "") }; return }
            let outName = "item_\(Int(Date().timeIntervalSince1970)).caf"
            let ok = convert(url, to: soundsDir.appendingPathComponent(outName))
            let original = url.lastPathComponent
            DispatchQueue.main.async { done(ok ? outName : nil, original) }
            return
        }
        guard let url = urls.first else { finishPick(); return }
        let outName = "custom_\(Int(Date().timeIntervalSince1970)).caf"
        let outURL = soundsDir.appendingPathComponent(outName)
        if convert(url, to: outURL) {
            defaults.set("file", forKey: "snd_kind")
            defaults.set(url.lastPathComponent, forKey: "snd_name")
            defaults.set(outName, forKey: "snd_file")
        }
        finishPick()
    }

    func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) {
        if let done = itemDone {
            itemDone = nil
            DispatchQueue.main.async { done(nil, "") }
            return
        }
        finishPick()
    }

    private func finishPick() {
        let done = pickDone
        pickDone = nil
        DispatchQueue.main.async { done?() }
    }

    private func pcmSettings(_ format: AVAudioFormat) -> [String: Any] {
        [
            AVFormatIDKey: kAudioFormatLinearPCM,
            AVSampleRateKey: format.sampleRate,
            AVNumberOfChannelsKey: format.channelCount,
            AVLinearPCMBitDepthKey: 16,
            AVLinearPCMIsFloatKey: false,
            AVLinearPCMIsBigEndianKey: false
        ]
    }

    /// Any audio iOS can read (mp3, m4a, wav…) -> 16-bit PCM CAF, at most 29 s (notification sound limit is 30 s)
    private func convert(_ input: URL, to output: URL) -> Bool {
        do {
            let inFile = try AVAudioFile(forReading: input)
            let format = inFile.processingFormat
            let maxFrames = AVAudioFrameCount(min(Double(inFile.length), format.sampleRate * 29))
            guard maxFrames > 0, let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: maxFrames) else { return false }
            try inFile.read(into: buffer, frameCount: maxFrames)
            let outFile = try AVAudioFile(forWriting: output, settings: pcmSettings(format),
                                          commonFormat: format.commonFormat, interleaved: format.isInterleaved)
            try outFile.write(from: buffer)
            return true
        } catch {
            try? FileManager.default.removeItem(at: output)
            return false
        }
    }

    /// The melody repeated (or cut) to exactly [seconds] seconds, as a CAF
    private func loop(_ input: URL, seconds: Int, to output: URL) -> Bool {
        do {
            let inFile = try AVAudioFile(forReading: input)
            let format = inFile.processingFormat
            let srcFrames = AVAudioFrameCount(min(Double(inFile.length), format.sampleRate * 29))
            guard srcFrames > 0, let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: srcFrames),
                  let src = buffer.floatChannelData else { return false }
            try inFile.read(into: buffer, frameCount: srcFrames)
            let target = AVAudioFrameCount(format.sampleRate * Double(seconds))
            let outFile = try AVAudioFile(forWriting: output, settings: pcmSettings(format),
                                          commonFormat: format.commonFormat, interleaved: format.isInterleaved)
            var written: AVAudioFrameCount = 0
            while written < target {
                let n = min(buffer.frameLength, target - written)
                if n == buffer.frameLength {
                    try outFile.write(from: buffer)
                } else {
                    guard let part = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: n),
                          let dst = part.floatChannelData else { return false }
                    part.frameLength = n
                    for ch in 0..<Int(format.channelCount) {
                        memcpy(dst[ch], src[ch], Int(n) * MemoryLayout<Float>.size)
                    }
                    try outFile.write(from: part)
                }
                written += n
            }
            return true
        } catch {
            try? FileManager.default.removeItem(at: output)
            return false
        }
    }

    // MARK: - clean up

    /// Deletes melody copies nobody uses (picked and not saved, replaced, removed); files younger than a day stay.
    func purge(keeping used: Set<String>) {
        let all = used.union([file])
        guard let files = try? FileManager.default.contentsOfDirectory(at: soundsDir, includingPropertiesForKeys: [.contentModificationDateKey]) else { return }
        for f in files {
            let n = f.lastPathComponent
            guard n.hasPrefix("custom_") || n.hasPrefix("item_") || (n.hasPrefix("L") && n.contains("_")) else { continue }
            let date = (try? f.resourceValues(forKeys: [.contentModificationDateKey]))?.contentModificationDate ?? Date()
            if Date().timeIntervalSince(date) < 24 * 3600 { continue }
            var source = n
            if n.hasPrefix("L"), let i = n.firstIndex(of: "_"), Int(n[n.index(after: n.startIndex)..<i]) != nil {
                source = String(n[n.index(after: i)...])                 // "L8_item_123.caf" -> "item_123.caf"; the beep has no file
                if source == "reminder_beep.caf" { continue }
            }
            if !all.contains(source) { try? FileManager.default.removeItem(at: f) }
        }
    }

    // MARK: - "Test sound" button

    func preview() { previewCfg(globalCfg()) }

    func previewCfg(_ cfg: SoundCfg) {
        let url: URL?
        if cfg.kind == "file", exists(cfg.file) { url = soundsDir.appendingPathComponent(cfg.file) }
        else { url = Bundle.main.url(forResource: "reminder_beep", withExtension: "wav") }
        guard let soundURL = url else { return }
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .default)
        try? AVAudioSession.sharedInstance().setActive(true)
        player?.stop()
        player = try? AVAudioPlayer(contentsOf: soundURL)
        player?.numberOfLoops = cfg.dur > 0 ? -1 : 0
        player?.play()
        if cfg.dur > 0 {
            let p = player
            DispatchQueue.main.asyncAfter(deadline: .now() + Double(min(cfg.dur, 10))) { p?.stop() }
        }
    }
}
