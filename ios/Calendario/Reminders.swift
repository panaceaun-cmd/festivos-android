import Foundation
import UserNotifications

/// All reminders the page asked for (same data as Android's NotificationScheduler), kept in a file.
/// iOS keeps at most 64 pending notifications per app, so only the soonest ones are handed to the system;
/// the list is planned again every time the app is opened or a reminder fires while it is open.
/// Weekly, yearly and (without days in advance) monthly reminders use repeating triggers, so they keep
/// coming even if the app is not opened.
final class Reminders {
    static let shared = Reminders()

    struct Alarm: Codable {
        var title: String
        var note: String
        var anchor: String      // date of the event itself (yyyy-MM-dd)
        var time: String        // HH:mm
        var recurrence: String  // none | weekly | monthly | yearly
        var advance: Int        // days before the event
        var openId: String      // own reminder id (opens its form when the notification is tapped)
    }

    /// Own melody of a reminder / plan / section (alarm ids starting with the prefix use it)
    private var itemSounds: [String: SoundCfg] = [:]
    private let itemsURL: URL = {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        return dir.appendingPathComponent("item_sounds.json")
    }()

    private var alarms: [String: Alarm] = [:]
    private var pending: DispatchWorkItem?
    private let maxPending = 60   // system limit is 64; keep a few free
    private let fileURL: URL = {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appendingPathComponent("reminders.json")
    }()

    private init() {
        if let data = try? Data(contentsOf: fileURL),
           let saved = try? JSONDecoder().decode([String: Alarm].self, from: data) {
            alarms = saved
        }
        if let data = try? Data(contentsOf: itemsURL),
           let saved = try? JSONSerialization.jsonObject(with: data) as? [String: String] {
            for (prefix, json) in saved { if let cfg = ReminderSound.shared.cfg(fromJSON: json) { itemSounds[prefix] = cfg; itemJSON[prefix] = json } }
        }
    }

    private var itemJSON: [String: String] = [:]

    /// json = the page's melody object, or "" to use the settings melody again
    func setItemSound(prefix: String, json: String) {
        guard !prefix.isEmpty else { return }
        if json.isEmpty { itemSounds.removeValue(forKey: prefix); itemJSON.removeValue(forKey: prefix) }
        else if let cfg = ReminderSound.shared.cfg(fromJSON: json) { itemSounds[prefix] = cfg; itemJSON[prefix] = json }
        else { return }
        if let data = try? JSONSerialization.data(withJSONObject: itemJSON) { try? data.write(to: itemsURL, options: .atomic) }
        replanSoon()
    }

    /// The melody setup of an alarm: its own one (longest matching id prefix) or the one from the settings
    private func cfg(for id: String) -> SoundCfg {
        let key = id.hasSuffix("~q") ? String(id.dropLast(2)) : id
        var best = ""
        for k in itemSounds.keys where key.hasPrefix(k) && k.count > best.count { best = k }
        return best.isEmpty ? ReminderSound.shared.globalCfg() : (itemSounds[best] ?? ReminderSound.shared.globalCfg())
    }

    func schedule(id: String, title: String, note: String, anchor: String, time: String,
                  recurrence: String, advance: Int, openId: String) {
        guard !id.isEmpty else { return }
        alarms[id] = Alarm(title: title, note: note, anchor: anchor, time: time.isEmpty ? "09:00" : time,
                           recurrence: recurrence.isEmpty ? "none" : recurrence, advance: max(0, advance), openId: openId)
        changed()
    }

    func cancel(id: String) {
        if alarms.removeValue(forKey: id) != nil { changed() }
    }

    private func changed() {
        if let data = try? JSONEncoder().encode(alarms) { try? data.write(to: fileURL, options: .atomic) }
        replanSoon()
    }

    /// The page sends many alarms in a row; plan once when it is done
    func replanSoon() {
        pending?.cancel()
        let work = DispatchWorkItem { [weak self] in self?.replan() }
        pending = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.6, execute: work)
    }

    private func replan() {
        let now = Date()
        var upcoming: [(id: String, alarm: Alarm, fire: Date)] = []
        var expired: [String] = []
        for (id, a) in alarms {
            if let fire = Self.nextFire(a, after: now) { upcoming.append((id, a, fire)) }
            else if a.recurrence == "none" { expired.append(id) }
        }
        if !expired.isEmpty {
            expired.forEach { alarms.removeValue(forKey: $0) }
            if let data = try? JSONEncoder().encode(alarms) { try? data.write(to: fileURL, options: .atomic) }
        }
        upcoming.sort { $0.fire < $1.fire }

        let center = UNUserNotificationCenter.current()
        center.removeAllPendingNotificationRequests()    // also ends the repeats of anything that already rang: the app was opened

        func body(_ a: Alarm) -> String {
            !a.note.isEmpty ? a.note : a.advance == 0 ? "¡Es hoy!" : a.advance == 1 ? "Mañana" : "En \(a.advance) días"
        }
        // every notification to plan: the alarms themselves plus their repeats ("again every N minutes", for the next occurrence only)
        var entries: [(fire: Date, request: UNNotificationRequest)] = []
        var usedFiles = Set<String>()
        for item in upcoming.prefix(maxPending) {
            let a = item.alarm
            let silent = item.id.hasSuffix("~q")      // "Silent mode" of a section: the notification shows without sound
            let melody = cfg(for: item.id)
            if melody.kind == "file" { usedFiles.insert(melody.file) }
            let sound: UNNotificationSound? = silent ? nil : ReminderSound.shared.sound(for: melody)
            func make(_ identifier: String, _ trigger: UNNotificationTrigger) -> UNNotificationRequest {
                let content = UNMutableNotificationContent()
                content.title = a.title
                content.body = body(a)
                content.sound = sound
                content.userInfo = ["openId": a.openId, "adv": a.advance]
                return UNNotificationRequest(identifier: identifier, content: content, trigger: trigger)
            }
            entries.append((item.fire, make(item.id, Self.trigger(a, fire: item.fire))))
            if melody.rep > 1 {
                for k in 1..<min(melody.rep, 21) {          // at most 20 repeats: iOS keeps 64 pending notifications in all
                    let when = item.fire.addingTimeInterval(Double(k * melody.gap * 60))
                    let c = Self.calendar.dateComponents([.year, .month, .day, .hour, .minute], from: when)
                    entries.append((when, make("\(item.id)#r\(k)", UNCalendarNotificationTrigger(dateMatching: c, repeats: false))))
                }
            }
        }
        entries.sort { $0.fire < $1.fire }
        for e in entries.prefix(maxPending + 2) { center.add(e.request, withCompletionHandler: nil) }
        ReminderSound.shared.purge(keeping: usedFiles)
    }

    // MARK: - Dates

    private static var calendar: Calendar = {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = TimeZone.current
        return c
    }()

    private static let dayFormatter: DateFormatter = {
        let f = DateFormatter()
        f.calendar = Calendar(identifier: .gregorian)
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = TimeZone.current
        f.dateFormat = "yyyy-MM-dd"
        return f
    }()

    static func isoDay(_ d: Date) -> String { dayFormatter.string(from: d) }

    /// Next moment the alarm must ring (same rules as Android's scheduleCustom), nil if it is over
    static func nextFire(_ a: Alarm, after now: Date) -> Date? {
        guard var anchor = dayFormatter.date(from: a.anchor) else { return nil }
        let parts = a.time.split(separator: ":").map { Int($0) ?? 0 }
        let hh = parts.first ?? 9, mm = parts.count > 1 ? parts[1] : 0
        func fire(for anc: Date) -> Date? {
            guard let day = calendar.date(byAdding: .day, value: -a.advance, to: anc) else { return nil }
            return calendar.date(bySettingHour: hh, minute: mm, second: 0, of: day)
        }
        var f = fire(for: anchor)
        var steps = 0
        while let current = f, current < now, a.recurrence != "none", steps < 5000 {
            let unit: Calendar.Component = a.recurrence == "weekly" ? .weekOfYear : a.recurrence == "monthly" ? .month : .year
            guard let next = calendar.date(byAdding: unit, value: 1, to: anchor) else { return nil }
            anchor = next
            f = fire(for: anchor)
            steps += 1
        }
        guard let result = f, result >= now else { return nil }
        return result
    }

    private static func trigger(_ a: Alarm, fire: Date) -> UNCalendarNotificationTrigger {
        let c = calendar
        switch a.recurrence {
        case "weekly":
            var d = DateComponents(); d.weekday = c.component(.weekday, from: fire)
            d.hour = c.component(.hour, from: fire); d.minute = c.component(.minute, from: fire)
            return UNCalendarNotificationTrigger(dateMatching: d, repeats: true)
        case "yearly":
            let d = c.dateComponents([.month, .day, .hour, .minute], from: fire)
            return UNCalendarNotificationTrigger(dateMatching: d, repeats: true)
        case "monthly" where a.advance == 0:
            let d = c.dateComponents([.day, .hour, .minute], from: fire)
            return UNCalendarNotificationTrigger(dateMatching: d, repeats: true)
        default:
            // one-off (and monthly with days in advance): the next one is planned again when the app opens
            let d = c.dateComponents([.year, .month, .day, .hour, .minute], from: fire)
            return UNCalendarNotificationTrigger(dateMatching: d, repeats: false)
        }
    }
}
