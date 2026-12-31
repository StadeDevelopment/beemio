import Foundation
import UserNotifications

struct Announcement: Equatable, Sendable {
    enum Kind: String, Sendable {
        case offer
        case text
    }

    let kind: Kind
    let title: String
    let body: String
    let hidden: String
    let accept: String
    let decline: String
}

@MainActor
protocol Announcer: AnyObject {
    var onAnswer: ((Bool) -> Void)? { get set }
    func prepare() async
    func show(_ announcement: Announcement)
    func withdraw(_ kind: Announcement.Kind)
    func withdrawAll()
}

@MainActor
final class NotificationAnnouncer: NSObject, Announcer, UNUserNotificationCenterDelegate {
    private static let acceptAction = "accept"
    private static let declineAction = "decline"

    var onAnswer: ((Bool) -> Void)?
    private let center = UNUserNotificationCenter.current()

    override init() {
        super.init()
        center.delegate = self
    }

    func prepare() async {
        guard await center.notificationSettings().authorizationStatus == .notDetermined else { return }
        _ = try? await center.requestAuthorization(options: [.alert, .sound])
    }

    func show(_ announcement: Announcement) {
        let actions = announcement.kind == .offer ? [
            UNNotificationAction(identifier: Self.acceptAction, title: announcement.accept, options: [.authenticationRequired, .foreground]),
            UNNotificationAction(identifier: Self.declineAction, title: announcement.decline, options: [.authenticationRequired])
        ] : []
        center.setNotificationCategories([UNNotificationCategory(
            identifier: announcement.kind.rawValue, actions: actions, intentIdentifiers: [],
            hiddenPreviewsBodyPlaceholder: announcement.hidden, options: []
        )])
        let content = UNMutableNotificationContent()
        content.title = announcement.title
        content.body = announcement.body
        content.sound = .default
        content.categoryIdentifier = announcement.kind.rawValue
        center.add(UNNotificationRequest(identifier: announcement.kind.rawValue, content: content, trigger: nil))
    }

    func withdraw(_ kind: Announcement.Kind) {
        center.removeDeliveredNotifications(withIdentifiers: [kind.rawValue])
        center.removePendingNotificationRequests(withIdentifiers: [kind.rawValue])
    }

    func withdrawAll() {
        center.removeAllDeliveredNotifications()
        center.removeAllPendingNotificationRequests()
    }

    nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse
    ) async {
        let answer: Bool? = switch response.actionIdentifier {
        case Self.acceptAction: true
        case Self.declineAction: false
        default: nil
        }
        if let answer { await MainActor.run { onAnswer?(answer) } }
    }

    nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter, willPresent notification: UNNotification
    ) async -> UNNotificationPresentationOptions { [] }
}
