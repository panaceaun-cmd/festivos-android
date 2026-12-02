import Foundation
import Contacts

/// Birthdays from the phone contacts, as JSON for the page: [{"name":"…","month":M,"day":D,"year":Y?}, …]
/// (same format as the Android app). Read on the phone only, never sent anywhere.
enum ContactsBirthdays {
    private static let askedKey = "contacts_asked"

    static func hasPermission() -> Bool {
        let status = CNContactStore.authorizationStatus(for: .contacts)
        if #available(iOS 18.0, *), status == .limited { return true }
        return status == .authorized
    }

    static func request(_ done: @escaping (Bool) -> Void) {
        CNContactStore().requestAccess(for: .contacts) { granted, _ in
            DispatchQueue.main.async { done(granted || hasPermission()) }
        }
    }

    /// Like Android: asks once by itself at the first start, so birthdays appear without pressing anything
    static func askOnceAtStart(_ done: @escaping (Bool) -> Void) {
        let defaults = UserDefaults.standard
        guard !defaults.bool(forKey: askedKey),
              CNContactStore.authorizationStatus(for: .contacts) == .notDetermined else { return }
        defaults.set(true, forKey: askedKey)
        request(done)
    }

    static func birthdaysJSON() -> String {
        guard hasPermission() else { return "[]" }
        let keys: [CNKeyDescriptor] = [
            CNContactFormatter.descriptorForRequiredKeys(for: .fullName),
            CNContactBirthdayKey as CNKeyDescriptor,
            CNContactNicknameKey as CNKeyDescriptor,
            CNContactOrganizationNameKey as CNKeyDescriptor
        ]
        var result: [[String: Any]] = []
        let request = CNContactFetchRequest(keysToFetch: keys)
        do {
            try CNContactStore().enumerateContacts(with: request) { contact, _ in
                guard let b = contact.birthday, let month = b.month, let day = b.day,
                      (1...12).contains(month), (1...31).contains(day) else { return }
                var name = CNContactFormatter.string(from: contact, style: .fullName) ?? ""
                if name.isEmpty { name = contact.nickname }
                if name.isEmpty { name = contact.organizationName }
                if name.isEmpty { name = "Contacto" }
                var obj: [String: Any] = ["name": name, "month": month, "day": day]
                if let year = b.year, year > 1800 { obj["year"] = year }
                result.append(obj)
            }
        } catch {
            return "[]"
        }
        guard let data = try? JSONSerialization.data(withJSONObject: result),
              let json = String(data: data, encoding: .utf8) else { return "[]" }
        return json
    }
}
