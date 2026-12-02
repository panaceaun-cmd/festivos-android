import Foundation

/// Copy of the page's localStorage (settings, own reminders) in a file of the app.
/// The page writes through window.localStorage as usual; every change is also sent here,
/// and at start the saved values are put back before the page runs.
final class WebStorage {
    static let shared = WebStorage()

    private var items: [String: String] = [:]
    private var pending: DispatchWorkItem?
    private let fileURL: URL = {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appendingPathComponent("webstorage.json")
    }()

    private init() {
        if let data = try? Data(contentsOf: fileURL),
           let saved = try? JSONSerialization.jsonObject(with: data) as? [String: String] {
            items = saved
        }
    }

    /// The saved values as a JavaScript object literal
    func jsonLiteral() -> String {
        guard let data = try? JSONSerialization.data(withJSONObject: items),
              var json = String(data: data, encoding: .utf8) else { return "{}" }
        // line/paragraph separators are not allowed raw inside older JavaScript string literals
        json = json.replacingOccurrences(of: "\u{2028}", with: "\\u2028").replacingOccurrences(of: "\u{2029}", with: "\\u2029")
        return json
    }

    func set(_ key: String, _ value: String) { items[key] = value; saveSoon() }
    func remove(_ key: String) { items.removeValue(forKey: key); saveSoon() }
    func clear() { items.removeAll(); saveSoon() }

    private func saveSoon() {
        pending?.cancel()
        let work = DispatchWorkItem { [weak self] in self?.saveNow() }
        pending = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.5, execute: work)
    }

    func saveNow() {
        pending?.cancel()
        pending = nil
        if let data = try? JSONSerialization.data(withJSONObject: items) {
            try? data.write(to: fileURL, options: .atomic)
        }
    }
}
