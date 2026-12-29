import Foundation

/// Reminders as they are written in the notes (a port of Android's `Remind.kt`):
///
/// - on a checklist item, `- [ ] Call mum ⏰ 2026-12-30 18:00`;
/// - on a whole note, `reminder: 2026-12-30 18:00` in the frontmatter.
///
/// The time is the clock's time wherever the device is. Stopping a reminder
/// takes it out of the note and snoozing changes its time, so both reach other
/// devices like any other edit.
enum Remind {
    static let key = "reminder"

    private static let item = try! NSRegularExpression(pattern: #" *⏰\x{FE0F}? *(\d{4}-\d{2}-\d{2})[ T](\d{2}:\d{2})(?!\d)"#)

    private static let formatter: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.calendar = Calendar(identifier: .gregorian)
        f.dateFormat = "yyyy-MM-dd HH:mm"
        f.isLenient = false
        return f
    }()

    /// Reads `2026-12-30 18:00`, also as Obsidian's date-and-time property
    /// (`2026-12-30T18:00:00`) and in quotes.
    static func parse(_ s: String?) -> Date? {
        guard let s else { return nil }
        var t = s.trimmingCharacters(in: CharacterSet(charactersIn: " \"'")).replacingOccurrences(of: "T", with: " ")
        if t.range(of: #"^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}$"#, options: .regularExpression) != nil { t = String(t.dropLast(3)) }
        guard t.count == 16 else { return nil }
        formatter.timeZone = .current
        return formatter.date(from: t)
    }

    static func format(_ at: Date) -> String {
        formatter.timeZone = .current
        return formatter.string(from: at)
    }

    private static func find(_ text: String) -> (range: NSRange, at: Date)? {
        let ns = text as NSString
        for m in item.matches(in: text, range: NSRange(location: 0, length: ns.length)) {
            if let at = parse(ns.substring(with: m.range(at: 1)) + " " + ns.substring(with: m.range(at: 2))) { return (m.range, at) }
        }
        return nil
    }

    /// Where the reminder is in a line, for styling it.
    static func range(_ text: String) -> NSRange? { find(text)?.range }

    /// The reminder in a checklist item's text.
    static func of(_ text: String) -> Date? { find(text)?.at }

    /// An item's text without its reminder.
    static func strip(_ text: String) -> String {
        guard let f = find(text) else { return text }
        return (text as NSString).replacingCharacters(in: f.range, with: "")
    }

    /// An item's text with its reminder set, changed or (nil) removed.
    static func with(_ text: String, _ at: Date?) -> String {
        guard let at else { return strip(text) }
        let chip = " ⏰ " + format(at)
        if let f = find(text) { return (text as NSString).replacingCharacters(in: f.range, with: chip) }
        return NoteFormat.trimEnd(text) + chip
    }

    /// The note's body with the reminder of the item on `line` set or removed.
    static func setItem(_ body: String, line: Int, _ at: Date?) -> String {
        var lines = body.components(separatedBy: "\n")
        guard lines.indices.contains(line), let old = NoteFormat.taskText(lines[line]) else { return body }
        lines[line] = String(lines[line].dropLast(old.count)) + with(old, at)
        return lines.joined(separator: "\n")
    }

    /// The reminders of the items still to do in a note's body.
    static func items(_ body: String) -> [(text: String, at: Date)] {
        body.components(separatedBy: "\n").compactMap { line in
            guard !NoteFormat.isDone(line), let text = NoteFormat.taskText(line), let at = of(text) else { return nil }
            return (strip(text), at)
        }
    }

    /// Changes the reminder of the item `text` that is set to `was`, and ticks
    /// the item too when `tick`. Nil when there is no such item any more.
    static func changeItem(_ body: String, text: String, was: Date, to: Date?, tick: Bool) -> String? {
        let lines = body.components(separatedBy: "\n")
        guard let i = lines.firstIndex(where: { l in
            guard let t = NoteFormat.taskText(l) else { return false }
            return of(t) == was && strip(t) == text
        }) else { return nil }
        let changed = setItem(body, line: i, to)
        return tick && !NoteFormat.isDone(lines[i]) ? NoteFormat.toggleTask(changed, line: i) : changed
    }

    // MARK: showing and choosing

    /// "Today, 18:00", "Tomorrow, 08:00", "2 Jan, 09:00".
    static func label(_ at: Date) -> String {
        let cal = Calendar.current
        let time = at.formatted(date: .omitted, time: .shortened)
        if cal.isDateInToday(at) { return "Today, \(time)" }
        if cal.isDateInTomorrow(at) { return "Tomorrow, \(time)" }
        if cal.isDateInYesterday(at) { return "Yesterday, \(time)" }
        let sameYear = cal.isDate(at, equalTo: Date(), toGranularity: .year)
        let day = sameYear ? at.formatted(.dateTime.day().month(.abbreviated)) : at.formatted(.dateTime.day().month(.abbreviated).year())
        return "\(day), \(time)"
    }

    /// Keep's quick choices that are still to come.
    static func choices(_ now: Date = Date()) -> [(name: String, at: Date)] {
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = .current
        func at(_ days: Int, _ hour: Int) -> Date {
            let day = cal.date(byAdding: .day, value: days, to: cal.startOfDay(for: now)) ?? now
            return cal.date(bySettingHour: hour, minute: 0, second: 0, of: day) ?? day
        }
        let toMonday = (9 - cal.component(.weekday, from: now)) % 7 // Sunday is 1
        return [("Later today", at(0, 18)), ("Tomorrow", at(1, 8)), ("Next week", at(toMonday == 0 ? 7 : toMonday, 8))]
            .filter { $0.1 > now }.map { (name: $0.0, at: $0.1) }
    }
}
