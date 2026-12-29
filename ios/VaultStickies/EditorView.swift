import SwiftUI

/// Editing one note. Saves as you type (after a short pause) and when you leave;
/// an empty new note is thrown away. Changes from a sync or another app show up
/// while you're not typing, and are merged in when you are. Preview shows the note as on the board, with link cards and
/// tasks to tick.
struct EditorView: View {
    @EnvironmentObject var store: NoteStore
    @EnvironmentObject var router: AppRouter
    @Environment(\.dismiss) private var dismiss
    @State var id: String
    @State private var text = ""
    // Known from the start, so the top bar has the note's color at once.
    @State var color = "yellow"
    @State private var pinned = false
    @State private var updated = ""
    @State private var reminder: Date?
    @State private var ask: ReminderAsk?
    @State private var saved = ""
    /// The note this text started from, so that a save can tell what changed elsewhere.
    @State private var base: NoteStore.Base?
    @State private var pending: Task<Void, Never>?
    @State private var gone = false
    @State private var preview = false
    @State private var loaded = false
    @State private var focusOnOpen = false
    @State private var startLine: Int?
    @StateObject private var controller = EditorController()

    var body: some View {
        let p = Paper.of(color)
        VStack(spacing: 0) {
            if loaded {
                if preview {
                    ScrollView {
                        VStack(alignment: .leading, spacing: 4) {
                            ForEach(Array(MdLine.doneLast(MdLine.parse(text)).enumerated()), id: \.offset) { _, l in
                                // Tapping a line edits it; the checkbox and link cards keep their own taps.
                                MdLineView(line: l, paper: p, compact: false, onToggle: { i in text = NoteFormat.toggleTask(text, line: i) }, onRemind: { askItem($0) })
                                    .contentShape(Rectangle())
                                    .onTapGesture { edit(at: l.index) }
                            }
                            // The empty paper below the note edits it too, with the cursor at the end.
                            Color.clear.frame(height: 200).contentShape(Rectangle())
                                .onTapGesture { edit(at: nil) }
                        }
                        .padding(16)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                } else {
                    MarkdownEditor(text: $text, paper: p, controller: controller, focus: focusOnOpen, startLine: startLine) {
                        // Hiding the keyboard goes back to the preview, as on Android.
                        if !NoteFormat.isEffectivelyEmpty(text) { preview = true }
                    }
                }
            }
            HStack {
                Text(updated.isEmpty ? "" : "Edited \(updated)").font(.caption).foregroundStyle(p.faint)
                Spacer()
                if let at = reminder {
                    Button { askNote() } label: { ReminderChip(at: at, paper: p) }.buttonStyle(.plain)
                }
            }
            .padding(.horizontal, 16).padding(.vertical, 8)
            .background(p.bar.opacity(0.5))
        }
        .background(p.paper.ignoresSafeArea())
        .navigationBarTitleDisplayMode(.inline)
        .toolbarBackground(p.bar, for: .navigationBar)
        .toolbarBackground(.visible, for: .navigationBar)
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                Button { pinned.toggle(); flush(); store.setPinned(id, pinned) } label: {
                    Image(systemName: pinned ? "pin.fill" : "pin")
                }
                .accessibilityLabel(pinned ? "Unpin" : "Pin")
                Button { askNote() } label: { Image(systemName: reminder == nil ? "bell" : "bell.fill") }
                    .accessibilityLabel("Remind me of this note")
                Menu {
                    Picker("Color", selection: Binding(get: { color }, set: { c in color = c; flush(); store.setColor(id, c) })) {
                        ForEach(NoteFormat.colors, id: \.self) { c in
                            Label(c.capitalized, systemImage: "circle.fill").tag(c)
                        }
                    }
                } label: { Image(systemName: "paintpalette") }
                .accessibilityLabel("Color")
                Menu {
                    Button { if preview { edit(at: nil) } else { preview = true } } label: {
                        preview ? Label("Edit", systemImage: "pencil") : Label("Preview", systemImage: "eye")
                    }
                    Button { router.editing = nil } label: { Label("Notes list", systemImage: "square.grid.2x2") }
                    Button(role: .destructive) {
                        pending?.cancel(); flush(); gone = true; store.delete(id); dismiss()
                    } label: { Label("Delete note", systemImage: "trash") }
                } label: { Image(systemName: "ellipsis.circle") }
                .accessibilityLabel("More")
            }
        }
        .tint(p.ink)
        .sheet(item: $ask) { ReminderSheet(ask: $0) }
        .onAppear {
            controller.onRemind = { askItem($0) }
            guard !loaded, let n = store.note(id) else { return }
            text = n.body; saved = n.body; color = n.color; pinned = n.pinned; updated = n.updated; reminder = n.reminder
            base = NoteStore.Base(body: n.body, color: n.color)
            // Notes open as a preview, as on Android; an empty one opens for typing.
            focusOnOpen = NoteFormat.isEffectivelyEmpty(n.body)
            preview = !focusOnOpen
            loaded = true
        }
        .onChange(of: text) { _ in
            pending?.cancel()
            pending = Task {
                try? await Task.sleep(nanoseconds: 800_000_000)
                if !Task.isCancelled { flush() }
            }
        }
        .onReceive(store.$notes) { _ in
            // A sync changed this note: show it, unless there's typing not saved yet.
            guard text == saved, let n = store.note(id) else { return }
            updated = n.updated; reminder = n.reminder
            color = n.color; pinned = n.pinned
            base = NoteStore.Base(body: n.body, color: n.color)
            guard !NoteFormat.sameText(n.body, saved) else { return }
            text = n.body; saved = n.body
        }
        .onDisappear {
            pending?.cancel()
            guard !gone else { return }
            // Without a base the note never opened here, so there is nothing to save or throw away.
            guard let base else { return }
            let theirs = store.note(id)?.body ?? base.body
            if NoteFormat.isEffectivelyEmpty(text), NoteFormat.sameText(theirs, base.body) {
                store.delete(id, discardIfEmpty: true)
            } else {
                keep(store.saveFrom(base, id, body: text, color: color, finalize: true))
            }
        }
    }

    /// Leaves the preview for the editor, with the cursor at the end of a line
    /// (nil: the end of the note).
    private func edit(at line: Int?) {
        startLine = line
        focusOnOpen = true
        preview = false
    }

    private func askNote() {
        ask = ReminderAsk(title: "Remind me of this note", current: reminder) { at in
            flush()
            store.setReminder(id, at)
            reminder = at
        }
    }

    private func askItem(_ line: Int) {
        let lines = text.components(separatedBy: "\n")
        guard lines.indices.contains(line), let item = NoteFormat.taskText(lines[line]) else {
            router.alert = .error("Put the cursor in a checklist item first.")
            return
        }
        ask = ReminderAsk(title: "Remind me of this item", current: Remind.of(item)) { text = Remind.setItem(text, line: line, $0) }
    }

    private func flush() {
        guard text != saved else { return }
        // `saved` changes only after the save, so the store's own update isn't taken for an outside one.
        keep(store.saveFrom(base, id, body: text, color: color))
        updated = store.note(id)?.updated ?? updated
    }

    /// Goes on from what a save left in the file. After a failed one (nil) the text still counts as unsaved.
    private func keep(_ r: NoteStore.Saved?) {
        guard let r else { return }
        id = r.id
        color = r.color
        base = NoteStore.Base(body: r.body, color: r.color)
        if !NoteFormat.sameText(r.body, text) { text = r.body }
        saved = text
        if r.copy != nil { router.alert = .keptBoth }
    }
}
