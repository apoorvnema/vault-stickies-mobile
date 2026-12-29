import PhotosUI
import QuickLook
import SwiftUI

/// What the add menus put in a note.
enum AddImage {
    case camera, photos, drawing

    @ViewBuilder static func photoButtons(_ pick: @escaping (AddImage) -> Void) -> some View {
        if CameraView.isAvailable {
            Button { pick(.camera) } label: { Label("Take photo", systemImage: "camera") }
        }
        Button { pick(.photos) } label: { Label("Add image", systemImage: "photo") }
    }
}

/// A full-screen page over the editor.
private enum Cover: Identifiable {
    case camera
    /// `file`: the drawing being changed, or nil for a new one.
    case drawing(file: String?, start: Drawing?)

    var id: String {
        switch self {
        case .camera: return "camera"
        case let .drawing(file, _): return "drawing " + (file ?? "")
        }
    }
}

/// Editing one note. Saves as you type (after a short pause) and when you leave;
/// an empty new note is thrown away. Changes from a sync or another app show up
/// while you're not typing, and are merged in when you are. Preview shows the
/// note as on the board, with link cards and tasks to tick.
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
    @State private var cover: Cover?
    @State private var pickingPhotos = false
    @State private var picked: [PhotosPickerItem] = []
    /// The line new images go under (nil: the end).
    @State private var insertAt: Int?
    @State private var viewing: URL?
    @State private var problem: String?

    /// For a page of a journal: the journal and the day.
    private var page: (journal: String, day: String)? { Folders.pageOf(id) }

    // In two parts: the compiler gives up on one long chain.
    @ViewBuilder private var content: some View {
        let p = Paper.of(color)
        VStack(spacing: 0) {
            if let page { JournalBar(journal: page.journal, day: page.day, paper: p, turn: turn) }
            if loaded {
                if preview {
                    ScrollView {
                        VStack(alignment: .leading, spacing: 4) {
                            ForEach(Array(MdLine.doneLast(MdLine.parse(text)).enumerated()), id: \.offset) { _, l in
                                // Tapping a line edits it; the checkbox and link cards keep their own taps.
                                MdLineView(line: l, paper: p, compact: false, onToggle: { i in text = NoteFormat.toggleTask(text, line: i) },
                                           onImage: { open($0) }, onRemoveImage: { removeLine($0) }, onRemind: { askItem($0) })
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
                    .modifier(TurnsPages(day: page?.day, turn: turn))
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
                Menu {
                    AddImage.photoButtons { add($0) }
                    Button { add(.drawing) } label: { Label("Drawing", systemImage: "scribble") }
                } label: { Image(systemName: "plus.square") }
                .accessibilityLabel("Add photo or drawing")
                Button {
                    pinned.toggle()
                    flush()
                    // A journal is pinned as a whole, whatever day is shown.
                    store.setPinned(page?.journal ?? id, pinned)
                } label: {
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
                    ShareMenu(id: id, text: text)
                    Button { router.editing = nil } label: { Label("Notes list", systemImage: "square.grid.2x2") }
                    Button(role: .destructive) {
                        pending?.cancel(); flush(); gone = true; store.delete(id); dismiss()
                    } label: { Label(page == nil ? "Delete note" : "Delete this day", systemImage: "trash") }
                } label: { Image(systemName: "ellipsis.circle") }
                .accessibilityLabel("More")
            }
        }
        .tint(p.ink)
    }

    var body: some View {
        content
        .photosPicker(isPresented: $pickingPhotos, selection: $picked, maxSelectionCount: 10, matching: .images)
        .onChange(of: picked) { items in
            guard !items.isEmpty else { return }
            picked = []
            addPhotos(items.map { i in { try await i.loadTransferable(type: Data.self) } })
        }
        .fullScreenCover(item: $cover) { c in
            switch c {
            case .camera:
                CameraView { image in
                    cover = nil
                    if let image { addPhotos([{ image.jpegData(compressionQuality: 0.95) }]) }
                }
                .ignoresSafeArea()
            case let .drawing(file, start):
                DrawView(start: start) { svg in
                    cover = nil
                    if let svg { drawn(svg, instead: file) }
                }
            }
        }
        .quickLookPreview($viewing)
        .alert("Couldn't add the image", isPresented: Binding(get: { problem != nil }, set: { if !$0 { problem = nil } })) {
            Button("OK", role: .cancel) {}
        } message: { Text(problem ?? "") }
        .task {
            guard let what = router.adding else { return }
            router.adding = nil
            // Nothing can open over the editor while it slides in.
            try? await Task.sleep(nanoseconds: 600_000_000)
            add(what)
        }
        .sheet(item: $ask) { ReminderSheet(ask: $0) }
        .onAppear {
            controller.onRemind = { askItem($0) }
            guard !loaded else { return }
            guard let n = store.note(id) else {
                // A day without a page yet looks like the journal's latest.
                guard let page else { return }
                if let j = store.note(page.journal) { color = j.color; pinned = j.pinned }
                base = NoteStore.Base(body: "", color: color)
                focusOnOpen = true
                loaded = true
                return
            }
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
            color = n.color
            // A journal's pin is on its latest page, which may not be this one.
            if page == nil { pinned = n.pinned }
            base = NoteStore.Base(body: n.body, color: n.color)
            guard !NoteFormat.sameText(n.body, saved) else { return }
            text = n.body; saved = n.body; pinned = n.pinned
        }
        .task {
            // Left open on today, the journal turns to the new day after midnight.
            guard let day = page?.day, day == Day.today else { return }
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 10_000_000_000)
                if !Task.isCancelled && cover == nil && !pickingPhotos && day != Day.today && text == saved { return turn(Day.today) }
            }
        }
        .onDisappear {
            pending?.cancel()
            // Under the camera or the drawing board the note is still open.
            guard !gone, cover == nil else { return }
            // Without a base the note never opened here, so there is nothing to save or throw away.
            guard let base else { return }
            let theirs = store.note(id)?.body ?? base.body
            if page != nil {
                keep(store.savePage(id, from: base, body: text, color: color, pinned: pinned, reminder: reminder, finalize: true))
            } else if NoteFormat.isEffectivelyEmpty(text), NoteFormat.sameText(theirs, base.body) {
                store.delete(id, discardIfEmpty: true)
            } else {
                keep(store.saveFrom(base, id, body: text, color: color, finalize: true))
            }
        }
    }

    /// Shows another day of the journal; leaving this one saves it.
    private func turn(_ day: String) {
        guard let page, day != page.day else { return }
        router.editing = Folders.page(page.journal, day)
    }

    /// Leaves the preview for the editor, with the cursor at the end of a line
    /// (nil: the end of the note).
    private func edit(at line: Int?) {
        // Typing goes under a photo, not into its line.
        if line == nil, let last = text.components(separatedBy: "\n").last, Images.only(last) != nil { text += "\n" }
        startLine = line
        focusOnOpen = true
        preview = false
    }

    // MARK: photos and drawings

    private func add(_ what: AddImage) {
        insertAt = preview ? nil : controller.view?.cursorLine
        switch what {
        case .camera: cover = .camera
        case .photos: pickingPhotos = true
        case .drawing: cover = .drawing(file: nil, start: nil)
        }
    }

    /// A tapped image: a drawing opens on the board, a photo in the viewer.
    private func open(_ file: String) {
        guard let url = Images.find(file, in: store.dir) else { return }
        if Images.isDrawing(file), let svg = try? String(contentsOf: url, encoding: .utf8), let d = Drawing(svg: svg) {
            cover = .drawing(file: file, start: d)
        } else {
            viewing = url
        }
    }

    /// Shrinks and adds photos; the note is saved with each file already in place.
    private func addPhotos(_ load: [() async throws -> Data?]) {
        let dir = store.dir, at = insertAt
        Task {
            var files: [String] = []
            for f in load {
                do {
                    guard let data = try await f() else { throw Images.Problem("The photo couldn't be read.") }
                    files.append(try await Task.detached(priority: .userInitiated) {
                        let (small, ext) = try Images.shrink(data)
                        return try Images.add("Photo", ext, small, to: dir)
                    }.value)
                } catch { problem = error.localizedDescription }
            }
            change(Images.insert(files, into: text, after: at))
        }
    }

    private func drawn(_ svg: String, instead old: String?) {
        do {
            let file = svg.isEmpty ? nil : try Images.add("Drawing", "svg", Data(svg.utf8), to: store.dir)
            if let old { change(Images.replace(old, with: file, in: text)) } else if let file { change(Images.insert([file], into: text, after: insertAt)) }
        } catch { problem = error.localizedDescription }
    }

    private func removeLine(_ i: Int) {
        var lines = text.components(separatedBy: "\n")
        guard lines.indices.contains(i), Images.only(lines[i]) != nil else { return }
        lines.remove(at: i)
        change(lines.joined(separator: "\n"))
    }

    /// Changes the note's text from outside the text view, and saves it at once.
    private func change(_ body: String) {
        guard body != text else { return }
        text = body
        if !NoteFormat.isEffectivelyEmpty(body) { preview = true }
        flush()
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
        if page != nil {
            keep(store.savePage(id, from: base, body: text, color: color, pinned: pinned, reminder: reminder))
        } else {
            keep(store.saveFrom(base, id, body: text, color: color))
        }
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
