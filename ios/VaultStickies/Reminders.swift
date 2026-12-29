import SwiftUI
import UserNotifications

/// Alerts for the reminders in this iPhone's notes. `refresh` compares the
/// notes with the notifications iOS holds and corrects those: a reminder that
/// was stopped, snoozed or ticked anywhere loses its alert at the first sync
/// after the note changed. iOS shows the alerts itself, also when the app isn't running.
@MainActor
final class Reminders: NSObject, UNUserNotificationCenterDelegate {
    /// One reminder: on the note `note`, or on its item `text`.
    struct Reminder: Equatable {
        let note: String
        let title: String
        let text: String?
        let at: Date

        /// Names its alert. A snoozed reminder has another time, so it alerts anew.
        var key: String { [note, text ?? "", Remind.format(at)].joined(separator: "\n") }
    }

    /// iOS keeps 64 planned notifications per app.
    private nonisolated static let most = 60
    /// A reminder missed for longer than this no longer alerts, as on the desktop.
    private nonisolated static let late: TimeInterval = 7 * 86_400
    private static let snoozeMinutes = 10
    private static let seenKey = "reminders_seen"

    private let store: NoteStore
    private let sync: SyncService
    private let center = UNUserNotificationCenter.current()
    /// Opens a note, when its alert is tapped.
    var onOpen: ((String) -> Void)?

    init(store: NoteStore, sync: SyncService) {
        self.store = store
        self.sync = sync
        super.init()
        center.delegate = self
        let done = UNNotificationAction(identifier: "done", title: "Done")
        let snooze = UNNotificationAction(identifier: "snooze", title: "Snooze \(Self.snoozeMinutes) min")
        let stop = UNNotificationAction(identifier: "stop", title: "Stop")
        center.setNotificationCategories([
            UNNotificationCategory(identifier: "item", actions: [done, snooze, stop], intentIdentifiers: [], options: .customDismissAction),
            UNNotificationCategory(identifier: "note", actions: [snooze, stop], intentIdentifiers: [], options: .customDismissAction),
        ])
        store.onNotes = { [weak self] in self?.refreshSoon() }
        sync.afterChange = { [weak self] in await self?.refresh() }
        refreshSoon()
    }

    /// Every reminder set in `notes`, except on ticked items.
    nonisolated static func of(_ notes: [Note]) -> [Reminder] {
        notes.flatMap { n in
            (n.reminder.map { [Reminder(note: n.id, title: n.title, text: nil, at: $0)] } ?? [])
                + Remind.items(n.body).map { Reminder(note: n.id, title: n.title, text: $0.text, at: $0.at) }
        }
    }

    struct Plan: Equatable {
        /// To alert for at their time.
        var later: [Reminder]
        /// Due already.
        var due: [Reminder]
    }

    nonisolated static func plan(_ all: [Reminder], now: Date) -> Plan {
        let sorted = all.sorted { $0.at < $1.at }
        return Plan(later: Array(sorted.filter { $0.at > now }.prefix(most)),
                    due: sorted.filter { $0.at <= now && $0.at > now.addingTimeInterval(-late) })
    }

    // MARK: checking

    private var pending: Task<Void, Never>?

    /// `refresh` in a moment, once for several changes in a row.
    private func refreshSoon() {
        pending?.cancel()
        pending = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 300_000_000)
            if !Task.isCancelled { await self?.refresh() }
        }
    }

    func refresh() async {
        guard store.mode != nil else { return }
        let all = Self.of(store.notes)
        if !all.isEmpty { await askPermission() }
        let plan = Self.plan(all, now: Date())
        let keys = Set((plan.later + plan.due).map(\.key))
        let planned = Set(await center.pendingNotificationRequests().map(\.identifier))
        let shown = Set(await center.deliveredNotifications().map(\.request.identifier))
        center.removePendingNotificationRequests(withIdentifiers: planned.subtracting(keys).sorted())
        center.removeDeliveredNotifications(withIdentifiers: shown.subtracting(keys).sorted())

        // One that came with a sync after its time alerts now, but only once.
        let defaults = UserDefaults.standard
        var seen = Set(defaults.stringArray(forKey: Self.seenKey) ?? []).intersection(keys)
        for r in plan.later where !planned.contains(r.key) { await add(r, now: false); seen.insert(r.key) }
        for r in plan.due where !seen.contains(r.key) && !shown.contains(r.key) { await add(r, now: true); seen.insert(r.key) }
        defaults.set(seen.sorted(), forKey: Self.seenKey)
    }

    private func add(_ r: Reminder, now: Bool) async {
        let c = UNMutableNotificationContent()
        let item = r.text.flatMap { $0.isEmpty ? nil : $0 }
        c.title = item ?? r.title
        if let item, item != r.title { c.body = r.title } else { c.body = Remind.label(r.at) }
        c.sound = .default
        c.categoryIdentifier = r.text == nil ? "note" : "item"
        c.userInfo = ["note": r.note, "title": r.title, "at": Remind.format(r.at)]
        if let t = r.text { c.userInfo["text"] = t }
        // Without a time zone, so it stays at 18:00 when the iPhone travels.
        let when = Calendar(identifier: .gregorian).dateComponents([.year, .month, .day, .hour, .minute], from: r.at)
        let trigger = now ? nil : UNCalendarNotificationTrigger(dateMatching: when, repeats: false)
        try? await center.add(UNNotificationRequest(identifier: r.key, content: c, trigger: trigger))
    }

    private func askPermission() async {
        guard UIApplication.shared.applicationState == .active,
              await center.notificationSettings().authorizationStatus == .notDetermined else { return }
        _ = try? await center.requestAuthorization(options: [.alert, .sound])
    }

    // MARK: answering

    /// Stops `r`, or moves it to `to`; `done` ticks its item too. The change is in the note, so it syncs.
    private func answer(_ r: Reminder, to: Date? = nil, done: Bool = false) async {
        store.answerReminder(r.note, text: r.text, was: r.at, to: to, tick: done)
        await refresh()
        // iOS gives the app a few seconds after an answer: use them to tell the other devices.
        _ = await sync.sync()
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent n: UNNotification,
                                            withCompletionHandler done: @escaping (UNNotificationPresentationOptions) -> Void) {
        done([.banner, .list, .sound])
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse,
                                            withCompletionHandler done: @escaping () -> Void) {
        let info = response.notification.request.content.userInfo
        let action = response.actionIdentifier
        guard let note = info["note"] as? String, let at = Remind.parse(info["at"] as? String) else { done(); return }
        let r = Reminder(note: note, title: info["title"] as? String ?? "", text: info["text"] as? String, at: at)
        Task { @MainActor in
            switch action {
            case "done": await self.answer(r, done: true)
            case "snooze": await self.answer(r, to: Date().addingTimeInterval(TimeInterval(Self.snoozeMinutes * 60)))
            case UNNotificationDefaultActionIdentifier:
                self.onOpen?(note)
                await self.answer(r)
            default: await self.answer(r) // Stop, or swiped away
            }
            done()
        }
    }
}

/// When a note or item reminds. Faded once that has passed, or `off`: a ticked item doesn't remind.
struct ReminderChip: View {
    let at: Date
    let paper: Paper
    var off = false

    var body: some View {
        HStack(spacing: 3) {
            Image(systemName: "alarm")
            Text(Remind.label(at)).lineLimit(1)
        }
        .font(.system(size: 11))
        .foregroundStyle(off || at <= Date() ? paper.faint : paper.ink)
        .padding(.horizontal, 7).padding(.vertical, 3)
        .background(paper.ink.opacity(0.08), in: RoundedRectangle(cornerRadius: 10))
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Reminder: \(Remind.label(at))")
    }
}

/// What the reminder sheet is for.
struct ReminderAsk: Identifiable {
    let id = UUID()
    let title: String
    let current: Date?
    let onPick: (Date?) -> Void
}

/// Asks when to remind: Keep's quick choices, or a date and time.
struct ReminderSheet: View {
    let ask: ReminderAsk
    @Environment(\.dismiss) private var dismiss
    @State private var at: Date

    init(ask: ReminderAsk) {
        self.ask = ask
        let current = ask.current.flatMap { $0 > Date() ? $0 : nil }
        _at = State(initialValue: current ?? Remind.choices().first?.at ?? Date())
    }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    ForEach(Remind.choices(), id: \.name) { c in
                        Button { pick(c.at) } label: {
                            HStack {
                                Text(c.name).foregroundStyle(.primary)
                                Spacer()
                                Text(Remind.label(c.at)).foregroundStyle(.secondary)
                            }
                        }
                    }
                }
                Section {
                    DatePicker("Date and time", selection: $at, in: Date()..., displayedComponents: [.date, .hourAndMinute])
                    Button("Set") { pick(at) }.disabled(at <= Date())
                }
                if ask.current != nil {
                    Button("Remove reminder", role: .destructive) { pick(nil) }
                }
            }
            .navigationTitle(ask.title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }
        .tint(Theme.accent)
        .presentationDetents([.medium, .large])
    }

    private func pick(_ d: Date?) {
        ask.onPick(d)
        dismiss()
    }
}
