import UIKit
import WebKit

/// Shows the app page (index.html, the same file as in the Android app) and answers its calls to
/// window.AndroidBridge with the iPhone equivalents: notifications, contacts, voice input, reminder sound.
final class WebViewController: UIViewController, WKScriptMessageHandler, WKUIDelegate, WKNavigationDelegate {
    private var webView: WKWebView!
    private var pageReady = false
    private var pendingOpen: [String: String]?
    private static let syncPrompt = "__festivos_bridge__"

    override var preferredStatusBarStyle: UIStatusBarStyle { .lightContent }

    override func viewDidLoad() {
        super.viewDidLoad()
        // red strip under the status bar, like the page header
        view.backgroundColor = UIColor(red: 198 / 255, green: 11 / 255, blue: 30 / 255, alpha: 1)

        let contentController = WKUserContentController()
        contentController.add(WeakHandler(self), name: "bridge")
        contentController.addUserScript(WKUserScript(source: Self.bridgeScript(),
                                                     injectionTime: .atDocumentStart, forMainFrameOnly: true))
        let config = WKWebViewConfiguration()
        config.userContentController = contentController
        config.allowsInlineMediaPlayback = true

        webView = WKWebView(frame: .zero, configuration: config)
        webView.uiDelegate = self
        webView.navigationDelegate = self
        webView.allowsBackForwardNavigationGestures = false
        webView.isOpaque = false
        webView.backgroundColor = .clear
        webView.scrollView.contentInsetAdjustmentBehavior = .never
        webView.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(webView)
        NSLayoutConstraint.activate([
            webView.topAnchor.constraint(equalTo: view.safeAreaLayoutGuide.topAnchor),
            webView.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            webView.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            webView.bottomAnchor.constraint(equalTo: view.bottomAnchor)
        ])

        if let url = Bundle.main.url(forResource: "index", withExtension: "html") {
            webView.loadFileURL(url, allowingReadAccessTo: url.deletingLastPathComponent())
        }
        ContactsBirthdays.askOnceAtStart { [weak self] granted in
            self?.callPage("if(window.onContactsPermissionResult) window.onContactsPermissionResult(\(granted))")
        }
    }

    // MARK: - JavaScript side of the bridge

    /// Defines window.AndroidBridge (the name the page already uses) and keeps localStorage in a native file,
    /// so reminders and settings survive even if WebKit clears website data.
    private static func bridgeScript() -> String {
        let saved = WebStorage.shared.jsonLiteral()
        return """
        (function(){
          var post = function(m, a){ window.webkit.messageHandlers.bridge.postMessage({m: m, a: a || []}); };
          var sync = function(m, a){ return prompt('\(syncPrompt)', JSON.stringify({m: m, a: a || []})); };
          var args = function(x){ return Array.prototype.slice.call(x); };
          window.AndroidBridge = {
            hasNativeBridge: function(){ return true; },
            scheduleReminder: function(){ post('scheduleReminder', args(arguments)); },
            cancelReminder: function(){ post('cancelReminder', args(arguments)); },
            scheduleCustomReminder: function(){ post('scheduleCustomReminder', args(arguments)); },
            cancelCustomReminder: function(){ post('cancelCustomReminder', args(arguments)); },
            hasContactsPermission: function(){ return sync('hasContactsPermission') === '1'; },
            requestContactsPermission: function(){ post('requestContactsPermission'); },
            getFriendsBirthdays: function(){ return sync('getFriendsBirthdays') || '[]'; },
            startVoiceInput: function(){ post('startVoiceInputLang', ['es-ES', '', '']); },
            startVoiceInputLang: function(){ post('startVoiceInputLang', args(arguments)); },
            getSoundSettings: function(){ return sync('getSoundSettings') || '{}'; },
            useDefaultSound: function(){ post('useDefaultSound'); },
            pickSoundFile: function(){ post('pickSoundFile'); },
            httpGet: function(u, tok){ post('httpGet', [u, tok]); },
            previewSound: function(){ post('previewSound'); },
            setSoundTiming: function(){ post('setSoundTiming', args(arguments)); },
            setItemSound: function(){ post('setItemSound', args(arguments)); },
            pickItemSound: function(){ post('pickItemSound', args(arguments)); },
            previewItemSound: function(){ post('previewItemSound', args(arguments)); }
          };
          window.__festivosPlatform = 'ios';
          var saved = \(saved);
          try { Object.keys(saved).forEach(function(k){ localStorage.setItem(k, saved[k]); }); } catch(e) {}
          var S = Storage.prototype, set = S.setItem, rem = S.removeItem, clr = S.clear;
          S.setItem = function(k, v){ set.call(this, k, v); if(this === window.localStorage) post('storageSet', [String(k), String(v)]); };
          S.removeItem = function(k){ rem.call(this, k); if(this === window.localStorage) post('storageRemove', [String(k)]); };
          S.clear = function(){ clr.call(this); if(this === window.localStorage) post('storageClear'); };
        })();
        """
    }

    /// Calls that do not return anything (posted in order by the page)
    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
        guard let body = message.body as? [String: Any], let method = body["m"] as? String else { return }
        let a = body["a"] as? [Any] ?? []
        func s(_ i: Int) -> String { i < a.count ? "\(a[i])" : "" }
        func n(_ i: Int) -> Int { i < a.count ? ((a[i] as? NSNumber)?.intValue ?? Int("\(a[i])") ?? 0) : 0 }

        switch method {
        case "scheduleCustomReminder":
            // (id, title, note, dateISO, time, recurrence, advanceDays)
            Reminders.shared.schedule(id: s(0), title: s(1), note: s(2), anchor: s(3), time: s(4),
                                      recurrence: s(5), advance: n(6), openId: s(0))
        case "cancelCustomReminder":
            Reminders.shared.cancel(id: s(0))
        case "scheduleReminder":
            // (holidayId, name, dateISO, daysBefore): holiday alarm at 09:00
            Reminders.shared.schedule(id: "hol|\(s(0))|\(n(3))", title: s(1), note: "", anchor: s(2), time: "09:00",
                                      recurrence: "none", advance: n(3), openId: "")
        case "cancelReminder":
            Reminders.shared.cancel(id: "hol|\(s(0))|\(n(1))")
        case "requestContactsPermission":
            ContactsBirthdays.request { [weak self] granted in
                self?.callPage("if(window.onContactsPermissionResult) window.onContactsPermissionResult(\(granted))")
            }
        case "startVoiceInputLang":
            let voice = VoiceInputController(languageTag: s(0).isEmpty ? "es-ES" : s(0), prompt: s(1), noService: s(2)) { [weak self] text in
                self?.callPage("window.onVoiceResult(\(Self.jsString(text)))")
            }
            voice.modalPresentationStyle = .overFullScreen
            voice.modalTransitionStyle = .crossDissolve
            present(voice, animated: true)
        case "useDefaultSound":
            ReminderSound.shared.useDefault()
            soundChanged()
        case "httpGet":
            // weather forecast: native request with an identifying User-Agent; the answer goes back as base64
            let urlStr = s(0), tok = s(1)
            guard urlStr.hasPrefix("https://api.met.no/") || urlStr.hasPrefix("https://nominatim.openstreetmap.org/") || urlStr.hasPrefix("https://www.ncei.noaa.gov/") || urlStr.hasPrefix("https://coastwatch.pfeg.noaa.gov/") || urlStr.hasPrefix("https://thredds.aos.wisc.edu/") || urlStr.hasPrefix("https://thredds.ucar.edu/"),
                  let url = URL(string: urlStr) else { break }
            var req = URLRequest(url: url, timeoutInterval: 25)
            req.setValue("CalendarioEspanol/1.0 (panaceaun@gmail.com)", forHTTPHeaderField: "User-Agent")
            URLSession.shared.dataTask(with: req) { [weak self] data, resp, _ in
                let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
                let b64 = (data != nil && data!.count < 3_000_000) ? data!.base64EncodedString() : ""
                DispatchQueue.main.async {
                    self?.webView.evaluateJavaScript("if(window.onNativeHttp) window.onNativeHttp('\(tok)', \(code), '\(b64)')", completionHandler: nil)
                }
            }.resume()
        case "pickSoundFile":
            ReminderSound.shared.pickFile(from: self) { [weak self] in self?.soundChanged() }
        case "previewSound":
            ReminderSound.shared.preview()
        case "setSoundTiming":
            // (seconds to play 0 = once, repeats, minutes between them)
            ReminderSound.shared.setTiming(dur: n(0), rep: n(1), gap: n(2))
            Reminders.shared.replanSoon()
        case "setItemSound":
            // (alarm id prefix, melody json or "")
            Reminders.shared.setItemSound(prefix: s(0), json: s(1))
        case "pickItemSound":
            // (token, kind, title): only audio files on the iPhone; the answer goes to window.onItemSoundPicked(token, ...)
            let token = s(0)
            ReminderSound.shared.pickItemFile(from: self) { [weak self] file, original in
                var obj = "null"
                if let file = file,
                   let data = try? JSONSerialization.data(withJSONObject: ["kind": "file", "uri": "ios:" + file, "name": original]),
                   let json = String(data: data, encoding: .utf8) { obj = json }
                self?.callPage("if(window.onItemSoundPicked) window.onItemSoundPicked(\(Self.jsString(token)), \(obj))")
            }
        case "previewItemSound":
            if let cfg = ReminderSound.shared.cfg(fromJSON: s(0)) { ReminderSound.shared.previewCfg(cfg) }
        case "storageSet":
            WebStorage.shared.set(s(0), s(1))
        case "storageRemove":
            WebStorage.shared.remove(s(0))
        case "storageClear":
            WebStorage.shared.clear()
        default:
            break
        }
    }

    /// Calls that return a value: the page uses prompt(), which waits for this answer
    func webView(_ webView: WKWebView, runJavaScriptTextInputPanelWithPrompt prompt: String, defaultText: String?,
                 initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping (String?) -> Void) {
        guard prompt == Self.syncPrompt else {
            let alert = UIAlertController(title: nil, message: prompt, preferredStyle: .alert)
            alert.addTextField { $0.text = defaultText }
            alert.addAction(UIAlertAction(title: "OK", style: .default) { _ in completionHandler(alert.textFields?.first?.text) })
            alert.addAction(UIAlertAction(title: "✕", style: .cancel) { _ in completionHandler(nil) })
            present(alert, animated: true)
            return
        }
        var method = ""
        if let data = defaultText?.data(using: .utf8),
           let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
            method = obj["m"] as? String ?? ""
        }
        switch method {
        case "hasContactsPermission": completionHandler(ContactsBirthdays.hasPermission() ? "1" : "0")
        case "getFriendsBirthdays": completionHandler(ContactsBirthdays.birthdaysJSON())
        case "getSoundSettings": completionHandler(ReminderSound.shared.settingsJSON())
        default: completionHandler(nil)
        }
    }

    func webView(_ webView: WKWebView, runJavaScriptAlertPanelWithMessage message: String,
                 initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping () -> Void) {
        let alert = UIAlertController(title: nil, message: message, preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: "OK", style: .default) { _ in completionHandler() })
        present(alert, animated: true)
    }

    func webView(_ webView: WKWebView, runJavaScriptConfirmPanelWithMessage message: String,
                 initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping (Bool) -> Void) {
        let alert = UIAlertController(title: nil, message: message, preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: "OK", style: .default) { _ in completionHandler(true) })
        alert.addAction(UIAlertAction(title: "✕", style: .cancel) { _ in completionHandler(false) })
        present(alert, animated: true)
    }

    // MARK: - Navigation: only the app page loads inside; web links (Wikipedia…) open in Safari

    func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction,
                 decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        guard let url = navigationAction.request.url else { decisionHandler(.cancel); return }
        if url.isFileURL || url.scheme == "about" {
            decisionHandler(.allow)
            return
        }
        if ["http", "https", "mailto", "tel"].contains(url.scheme?.lowercased() ?? "") {
            UIApplication.shared.open(url)
        }
        decisionHandler(.cancel)
    }

    // links with target="_blank"
    func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration,
                 for navigationAction: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? {
        if let url = navigationAction.request.url, ["http", "https"].contains(url.scheme?.lowercased() ?? "") {
            UIApplication.shared.open(url)
        }
        return nil
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        pageReady = true
        deliverOpen()
    }

    // MARK: - Calls from the app side

    func appDidResume() {
        callPage("if(window.onAppResume) window.onAppResume()")
    }

    func openFromNotification(_ payload: [String: String]) {
        pendingOpen = payload
        deliverOpen()
    }

    private func deliverOpen() {
        guard pageReady, let payload = pendingOpen,
              let data = try? JSONSerialization.data(withJSONObject: payload),
              let json = String(data: data, encoding: .utf8) else { return }
        pendingOpen = nil
        callPage("if(window.openFromNotification) window.openFromNotification(\(json))")
    }

    private func soundChanged() {
        callPage("if(window.onSoundChanged) window.onSoundChanged(\(ReminderSound.shared.settingsJSON()))")
        Reminders.shared.replanSoon()
    }

    private func callPage(_ js: String) {
        DispatchQueue.main.async { [weak self] in
            guard let self = self, self.webView != nil else { return }
            self.webView.evaluateJavaScript(js, completionHandler: nil)
        }
    }

    /// JSON quoting keeps quotes, backslashes and line breaks of any language safe inside JavaScript
    static func jsString(_ s: String) -> String {
        guard let data = try? JSONSerialization.data(withJSONObject: [s]),
              let arr = String(data: data, encoding: .utf8) else { return "\"\"" }
        return String(arr.dropFirst().dropLast())
    }
}

/// WKUserContentController keeps a strong reference to its handler; this breaks the cycle
private final class WeakHandler: NSObject, WKScriptMessageHandler {
    weak var target: WKScriptMessageHandler?
    init(_ target: WKScriptMessageHandler) { self.target = target }
    func userContentController(_ c: WKUserContentController, didReceive message: WKScriptMessage) {
        target?.userContentController(c, didReceive: message)
    }
}
