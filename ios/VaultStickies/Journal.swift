import SwiftUI

/// A journal's days, above the page: the one shown, its neighbors, Today, and a
/// calendar where days with a page have a dot. As on Android and the desktop.
struct JournalBar: View {
    @EnvironmentObject var store: NoteStore
    let journal: String
    let day: String
    let paper: Paper
    let turn: (String) -> Void
    @State private var calendar = false

    var body: some View {
        HStack(spacing: 4) {
            Button { turn(Day.add(-1, to: day)) } label: { Image(systemName: "chevron.left").frame(width: 40, height: 40) }
                .accessibilityLabel("Previous day")
            Button { calendar = true } label: {
                Text(Day.label(day)).font(.subheadline.weight(.medium)).padding(.horizontal, 8).frame(minHeight: 40)
            }
            .accessibilityHint("Choose a day")
            Button { turn(Day.add(1, to: day)) } label: { Image(systemName: "chevron.right").frame(width: 40, height: 40) }
                .accessibilityLabel("Next day")
            Spacer()
            if day != Day.today {
                Button("Today") { turn(Day.today) }.font(.subheadline).padding(.horizontal, 12)
            }
        }
        .buttonStyle(.plain)
        .foregroundStyle(paper.ink)
        .padding(.horizontal, 6)
        .background(paper.bar)
        .contentShape(Rectangle())
        .modifier(TurnsPages(day: day, turn: turn))
        .sheet(isPresented: $calendar) {
            JournalCalendar(shown: day, days: store.journalDays(journal)) { d in
                calendar = false
                turn(d)
            }
            .presentationDetents([.medium, .large])
        }
    }
}

/// Swiping left goes to the next day and right to the previous one, like turning pages.
struct TurnsPages: ViewModifier {
    /// Nil for a note that isn't a page.
    let day: String?
    let turn: (String) -> Void

    func body(content: Content) -> some View {
        content.simultaneousGesture(
            DragGesture(minimumDistance: 30).onEnded { g in
                let x = g.translation.width, y = g.translation.height
                // Not a scroll, and not the swipe from the edge that goes back.
                guard let day, abs(x) > 70, abs(x) > 2 * abs(y), g.startLocation.x > 30 else { return }
                turn(Day.add(x < 0 ? 1 : -1, to: day))
            },
            including: day == nil ? .subviews : .all
        )
    }
}

/// A month of days to pick from.
struct JournalCalendar: View {
    let shown: String
    let days: Set<String>
    let pick: (String) -> Void
    /// Months from the one of the day shown.
    @State private var offset = 0

    private var month: Date {
        let start = Day.date(String(shown.prefix(8)) + "01") ?? Date()
        return Day.calendar.date(byAdding: .month, value: offset, to: start) ?? start
    }

    private var title: String {
        let f = DateFormatter()
        f.calendar = Day.calendar
        f.dateFormat = "LLLL yyyy"
        return f.string(from: month)
    }

    /// The month's days, with nil for the places before the first.
    private var cells: [String?] {
        let c = Day.calendar
        let before = (c.component(.weekday, from: month) - c.firstWeekday + 7) % 7
        let count = c.range(of: .day, in: .month, for: month)?.count ?? 30
        let first = Day.string(month)
        return Array(repeating: nil, count: before) + (0..<count).map { Day.add($0, to: first) }
    }

    private var weekdays: [String] {
        let s = Day.calendar.veryShortStandaloneWeekdaySymbols
        let first = Day.calendar.firstWeekday - 1
        return Array(s[first...]) + Array(s[..<first])
    }

    var body: some View {
        let columns = Array(repeating: GridItem(.flexible(), spacing: 4), count: 7)
        ScrollView {
            VStack(spacing: 12) {
                HStack {
                    Button { offset -= 1 } label: { Image(systemName: "chevron.left").frame(width: 44, height: 44) }
                        .accessibilityLabel("Previous month")
                    Text(title).font(.headline).frame(maxWidth: .infinity)
                    Button { offset += 1 } label: { Image(systemName: "chevron.right").frame(width: 44, height: 44) }
                        .accessibilityLabel("Next month")
                }
                LazyVGrid(columns: columns, spacing: 4) {
                    ForEach(Array(weekdays.enumerated()), id: \.offset) { _, d in
                        Text(d).font(.caption).foregroundStyle(.secondary)
                    }
                }
                .accessibilityHidden(true)
                LazyVGrid(columns: columns, spacing: 4) {
                    ForEach(Array(cells.enumerated()), id: \.offset) { _, d in
                        if let d { cell(d) } else { Color.clear.frame(height: 44) }
                    }
                }
            }
            .padding(16)
        }
    }

    private func cell(_ d: String) -> some View {
        let has = days.contains(d)
        return Button { pick(d) } label: {
            VStack(spacing: 3) {
                Text(String(Int(d.suffix(2)) ?? 0)).fontWeight(has ? .bold : .regular)
                Circle().fill(has ? Theme.accent : Color.clear).frame(width: 5, height: 5)
            }
            .frame(maxWidth: .infinity, minHeight: 44)
            .background(d == shown ? Theme.accent.opacity(0.25) : Color.clear, in: RoundedRectangle(cornerRadius: 8))
            .overlay(RoundedRectangle(cornerRadius: 8).stroke(d == Day.today ? Theme.accent : Color.clear))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Day.label(d) + (has ? ", has a page" : ""))
    }
}
