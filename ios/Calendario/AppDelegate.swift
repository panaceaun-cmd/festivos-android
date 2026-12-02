import UIKit
import UserNotifications

@main
final class AppDelegate: UIResponder, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    var window: UIWindow?
    private let webController = WebViewController()

    func application(_ application: UIApplication,
                     didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]?) -> Bool {
        // Must be set before launch ends, so a tap on a notification that started the app is delivered
        let center = UNUserNotificationCenter.current()
        center.delegate = self
        center.requestAuthorization(options: [.alert, .sound, .badge]) { _, _ in
            DispatchQueue.main.async { Reminders.shared.replanSoon() }
        }

        window = UIWindow(frame: UIScreen.main.bounds)
        window?.rootViewController = webController
        window?.makeKeyAndVisible()
        return true
    }

    func applicationWillEnterForeground(_ application: UIApplication) {
        webController.appDidResume()
        Reminders.shared.replanSoon()
    }

    func applicationWillResignActive(_ application: UIApplication) {
        WebStorage.shared.saveNow()
    }

    // A reminder that fires while the app is open is still shown as a banner with its sound
    func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification,
                                withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void) {
        Reminders.shared.replanSoon()
        if #available(iOS 14.0, *) {
            completionHandler([.banner, .list, .sound])
        } else {
            completionHandler([.alert, .sound])
        }
    }

    // Tap on a notification: open the app on that reminder (own reminder: edit form; holiday: that day's sheet)
    func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse,
                                withCompletionHandler completionHandler: @escaping () -> Void) {
        let info = response.notification.request.content.userInfo
        let advance = info["adv"] as? Int ?? 0
        // repeating notifications fire many times: the shown event date is the delivery date + days in advance
        let delivered = response.notification.date
        let eventDate = Calendar.current.date(byAdding: .day, value: advance, to: delivered) ?? delivered
        let payload: [String: String] = [
            "id": info["openId"] as? String ?? "",
            "date": Reminders.isoDay(eventDate),
            "title": response.notification.request.content.title
        ]
        webController.openFromNotification(payload)
        Reminders.shared.replanSoon()
        completionHandler()
    }
}
