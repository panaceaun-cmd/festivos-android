import UIKit
import Speech
import AVFoundation

/// "One-click voice reminder": listens in the app's language (Apple speech recognition) and returns the text.
/// Stops by itself after a short silence; ✓ finishes at once, ✕ cancels.
final class VoiceInputController: UIViewController {
    private let languageTag: String
    private let promptText: String
    private let noServiceText: String
    private let onResult: (String) -> Void

    private let audioEngine = AVAudioEngine()
    private var request: SFSpeechAudioBufferRecognitionRequest?
    private var task: SFSpeechRecognitionTask?
    private var silenceTimer: Timer?
    private var maxTimer: Timer?
    private var text = ""
    private var finished = false

    private let card = UIView()
    private let mic = UILabel()
    private let promptLabel = UILabel()
    private let textLabel = UILabel()

    init(languageTag: String, prompt: String, noService: String, onResult: @escaping (String) -> Void) {
        self.languageTag = languageTag
        self.promptText = prompt
        self.noServiceText = noService
        self.onResult = onResult
        super.init(nibName: nil, bundle: nil)
    }
    required init?(coder: NSCoder) { fatalError("not used") }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = UIColor.black.withAlphaComponent(0.45)

        card.backgroundColor = .systemBackground
        card.layer.cornerRadius = 22
        card.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(card)

        mic.text = "🎤"
        mic.font = .systemFont(ofSize: 54)
        mic.textAlignment = .center
        promptLabel.text = promptText
        promptLabel.font = .preferredFont(forTextStyle: .headline)
        promptLabel.numberOfLines = 0
        promptLabel.textAlignment = .center
        textLabel.text = "…"
        textLabel.font = .preferredFont(forTextStyle: .title3)
        textLabel.numberOfLines = 0
        textLabel.textAlignment = .center

        let cancel = UIButton(type: .system)
        cancel.setTitle("✕", for: .normal)
        cancel.titleLabel?.font = .systemFont(ofSize: 26, weight: .semibold)
        cancel.addTarget(self, action: #selector(cancelTapped), for: .touchUpInside)
        let done = UIButton(type: .system)
        done.setTitle("✓", for: .normal)
        done.titleLabel?.font = .systemFont(ofSize: 30, weight: .bold)
        done.tintColor = UIColor(red: 198 / 255, green: 11 / 255, blue: 30 / 255, alpha: 1)
        done.addTarget(self, action: #selector(doneTapped), for: .touchUpInside)
        let buttons = UIStackView(arrangedSubviews: [cancel, done])
        buttons.distribution = .fillEqually

        let stack = UIStackView(arrangedSubviews: [mic, promptLabel, textLabel, buttons])
        stack.axis = .vertical
        stack.spacing = 14
        stack.translatesAutoresizingMaskIntoConstraints = false
        card.addSubview(stack)
        NSLayoutConstraint.activate([
            card.centerYAnchor.constraint(equalTo: view.centerYAnchor),
            card.leadingAnchor.constraint(equalTo: view.leadingAnchor, constant: 20),
            card.trailingAnchor.constraint(equalTo: view.trailingAnchor, constant: -20),
            stack.topAnchor.constraint(equalTo: card.topAnchor, constant: 22),
            stack.bottomAnchor.constraint(equalTo: card.bottomAnchor, constant: -14),
            stack.leadingAnchor.constraint(equalTo: card.leadingAnchor, constant: 18),
            stack.trailingAnchor.constraint(equalTo: card.trailingAnchor, constant: -18),
            buttons.heightAnchor.constraint(equalToConstant: 50)
        ])
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        askPermissionsAndStart()
    }

    private func askPermissionsAndStart() {
        SFSpeechRecognizer.requestAuthorization { status in
            DispatchQueue.main.async {
                guard status == .authorized else { self.fail(); return }
                AVAudioSession.sharedInstance().requestRecordPermission { granted in
                    DispatchQueue.main.async { granted ? self.start() : self.fail() }
                }
            }
        }
    }

    private func start() {
        guard let recognizer = SFSpeechRecognizer(locale: Locale(identifier: languageTag)), recognizer.isAvailable else {
            fail(); return
        }
        do {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.record, mode: .measurement, options: .duckOthers)
            try session.setActive(true, options: .notifyOthersOnDeactivation)

            let req = SFSpeechAudioBufferRecognitionRequest()
            req.shouldReportPartialResults = true
            request = req
            let input = audioEngine.inputNode
            let format = input.outputFormat(forBus: 0)
            // no microphone input (busy or unavailable): installTap would stop the app
            guard format.sampleRate > 0, format.channelCount > 0 else { fail(); return }
            input.installTap(onBus: 0, bufferSize: 1024, format: format) { buffer, _ in req.append(buffer) }
            audioEngine.prepare()
            try audioEngine.start()

            task = recognizer.recognitionTask(with: req) { [weak self] result, error in
                DispatchQueue.main.async {
                    guard let self = self else { return }
                    if let result = result {
                        self.text = result.bestTranscription.formattedString
                        self.textLabel.text = self.text.isEmpty ? "…" : self.text
                        self.restartSilenceTimer()
                        if result.isFinal { self.finish(send: true) }
                    } else if error != nil {
                        self.finish(send: !self.text.isEmpty)
                    }
                }
            }
            maxTimer = Timer.scheduledTimer(withTimeInterval: 30, repeats: false) { [weak self] _ in self?.finish(send: true) }
        } catch {
            fail()
        }
    }

    private func restartSilenceTimer() {
        silenceTimer?.invalidate()
        silenceTimer = Timer.scheduledTimer(withTimeInterval: 1.8, repeats: false) { [weak self] _ in self?.finish(send: true) }
    }

    @objc private func doneTapped() { finish(send: true) }
    @objc private func cancelTapped() { finish(send: false) }

    private func stopAudio() {
        silenceTimer?.invalidate(); maxTimer?.invalidate()
        if audioEngine.isRunning {
            audioEngine.stop()
            audioEngine.inputNode.removeTap(onBus: 0)
        }
        request?.endAudio()
        task?.cancel()
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }

    private func finish(send: Bool) {
        guard !finished else { return }
        finished = true
        stopAudio()
        let result = text.trimmingCharacters(in: .whitespacesAndNewlines)
        dismiss(animated: true) {
            if send && !result.isEmpty { self.onResult(result) }
        }
    }

    private func fail() {
        guard !finished else { return }
        finished = true
        stopAudio()
        let message = noServiceText.isEmpty ? "No speech recognition service" : noServiceText
        let alert = UIAlertController(title: "🎤", message: message, preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: "OK", style: .default) { _ in self.dismiss(animated: true) })
        present(alert, animated: true)
    }
}
