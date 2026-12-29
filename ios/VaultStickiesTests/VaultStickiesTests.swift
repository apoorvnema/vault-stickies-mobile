import XCTest
@testable import Vault_Stickies

final class NoteFormatTests: XCTestCase {
    func testRoundTripsFrontMatter() {
        let src = "---\ncolor: pink\npinned: true\n---\n\nGroceries\n- [ ] milk\n"
        let p = NoteFormat.parse(src)
        XCTAssertEqual(NoteFormat.colorOf(p.fm), "pink")
        XCTAssertTrue(NoteFormat.isPinned(p.fm))
        XCTAssertEqual(NoteFormat.compose(p), src)
    }

    func testTitleAndTasks() {
        XCTAssertEqual(NoteFormat.titleOf("# Hello\nworld", fallback: "x"), "Hello")
        XCTAssertEqual(NoteFormat.titleOf("", fallback: "x"), "x")
        let body = "List\n- [ ] milk\n- [x] eggs"
        XCTAssertTrue(NoteFormat.isTask("- [ ] milk"))
        XCTAssertTrue(NoteFormat.isDone("- [x] eggs"))
        XCTAssertEqual(NoteFormat.toggleTask(body, line: 1), "List\n- [x] milk\n- [x] eggs")
    }

    func testNamesAreSafeAndUnique() {
        XCTAssertFalse(NoteFormat.safeName("a/b:c").contains("/"))
        XCTAssertEqual(NoteFormat.uniqueName(["Note.md"], "Note"), "Note 2.md")
    }
}

@MainActor
final class NoteStoreTests: XCTestCase {
    private var dir: URL!
    private var store: NoteStore!

    override func setUp() async throws {
        dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        store = NoteStore(dir: dir, defaults: UserDefaults(suiteName: UUID().uuidString)!)
    }

    override func tearDown() async throws {
        try? FileManager.default.removeItem(at: dir)
    }

    func testCreateEditRenameDeleteRestore() {
        var id = store.create(color: "green", body: "")
        XCTAssertTrue(id.hasPrefix(NoteFormat.placeholder))
        id = store.save(id, body: "Shopping\n- [ ] bread", color: nil, finalize: true)
        XCTAssertEqual(id, "Shopping.md")
        XCTAssertEqual(store.notes.map(\.id), ["Shopping.md"])
        XCTAssertEqual(store.notes.first?.color, "green")

        store.setPinned(id, true)
        XCTAssertEqual(store.note(id)?.pinned, true)

        let t = store.delete(id)
        XCTAssertNotNil(t)
        XCTAssertTrue(store.notes.isEmpty)
        XCTAssertEqual(store.trash.count, 1)
        XCTAssertEqual(store.restore(t!), "Shopping.md")
        XCTAssertEqual(store.notes.count, 1)
    }

    func testEmptyNoteIsDiscarded() {
        let id = store.create(color: "yellow", body: "")
        XCTAssertNil(store.delete(id, discardIfEmpty: true))
        XCTAssertTrue(store.trash.isEmpty)
    }

    private func put(_ name: String, _ text: String) throws {
        try Data(text.utf8).write(to: dir.appendingPathComponent(name))
    }

    private func file(_ name: String) throws -> String {
        try String(contentsOf: dir.appendingPathComponent(name), encoding: .utf8)
    }

    /// The note was changed in Obsidian while the editor had it open.
    func testSavingMergesEditsMadeOutside() throws {
        try put("Shop.md", "---\ncolor: blue\naliases: [Shop]\n---\n- [ ] milk\n- [ ] eggs\n- [ ] bread\n- [ ] tea\n")
        let sent = "- [ ] eggs\n- [ ] bread\n- [x] milk"
        let r = store.saveFrom(NoteStore.Base(body: "- [ ] milk\n- [ ] eggs\n- [ ] bread", color: "yellow"), "Shop.md", body: sent, color: "yellow")
        XCTAssertEqual(r, NoteStore.Saved(id: "Shop.md", body: "- [ ] eggs\n- [ ] bread\n- [ ] tea\n- [x] milk", color: "blue"))
        XCTAssertEqual(store.note("Shop.md")?.body, r?.body)
        XCTAssertTrue(try file("Shop.md").contains("aliases: [Shop]"))

        // Closing an editor nothing was typed in leaves the outside edit alone.
        let before = try file("Shop.md")
        store.saveFrom(NoteStore.Base(body: "- [ ] milk", color: "yellow"), "Shop.md", body: "- [ ] milk", color: "yellow", finalize: true)
        XCTAssertEqual(try file("Shop.md"), before)
        XCTAssertEqual(store.notes.count, 1)
    }

    func testSavingOverAnEditOfTheSameLineKeepsBoth() throws {
        try put("N.md", "---\ncolor: pink\n---\ncall mum tonight\n")
        let r = store.saveFrom(NoteStore.Base(body: "call mum", color: "yellow"), "N.md", body: "call mum at 6", color: "yellow")
        XCTAssertEqual(store.note("N.md")?.body, "call mum at 6")
        let copy = try XCTUnwrap(r?.copy)
        XCTAssertTrue(copy.hasPrefix("N (conflict "))
        XCTAssertEqual(store.note(copy)?.body, "call mum tonight")
        XCTAssertEqual(store.note(copy)?.color, "pink")
        XCTAssertEqual(store.notes.count, 2)
    }

    func testTickingOnTheBoardKeepsEditsMadeOutside() throws {
        try put("Shop.md", "- [ ] milk\n- [ ] eggs\n")
        store.reload()
        // The board still shows two items when the second one is ticked.
        try put("Shop.md", "- [ ] tea\n- [ ] milk\n- [ ] eggs\n")
        store.toggleTask("Shop.md", line: 1)
        XCTAssertEqual(store.note("Shop.md")?.body, "- [ ] tea\n- [ ] milk\n- [x] eggs")
    }

    func testANoteDeletedElsewhereStaysDeletedUnlessTypedIn() {
        let base = NoteStore.Base(body: "Hi", color: "yellow")
        store.saveFrom(base, "Gone.md", body: "Hi", color: "yellow", finalize: true)
        XCTAssertNil(store.note("Gone.md"))
        store.saveFrom(base, "Gone.md", body: "Hi there", color: "yellow", finalize: true)
        XCTAssertEqual(store.note("Gone.md")?.body, "Hi there")
    }

    func testANoteThatCannotBeReadIsNotOverwritten() throws {
        let bytes = Data([0x48, 0x69, 0xFF, 0xFE, 0xFF])
        try bytes.write(to: dir.appendingPathComponent("Odd.md"))
        let base = NoteStore.Base(body: "Hi", color: "yellow")
        XCTAssertNil(store.saveFrom(base, "Odd.md", body: "Hi there", color: "yellow"))
        let r = store.saveFrom(base, "Odd.md", body: "Hi there", color: "yellow", finalize: true)
        XCTAssertEqual(try Data(contentsOf: dir.appendingPathComponent("Odd.md")), bytes)
        let copy = try XCTUnwrap(r?.copy)
        XCTAssertEqual(store.note(copy)?.body, "Hi there")
    }

    func testFolderForTheSyncEngine() throws {
        let f = FileFolder(dir)
        let w = try f.write(name: "From sync.md", data: Data("Hi".utf8))
        XCTAssertEqual(w.size, 2)
        XCTAssertEqual(try f.list().map(\.name), ["From sync.md"])
        store.reload()
        XCTAssertEqual(store.notes.first?.title, "Hi")
        try f.trash(name: "From sync.md")
        XCTAssertNil(f.stat(name: "From sync.md"))
    }

    func testNotesInFolders() throws {
        let f = FileFolder(dir)
        XCTAssertTrue(f.subfolders())
        XCTAssertEqual(try f.write(name: "A/B/Deep.md", data: Data("Deep".utf8)).name, "A/B/Deep.md")
        let id = store.create(color: "blue", body: "Plan", folder: "A")
        XCTAssertEqual(id, "A/Plan.md")
        XCTAssertEqual(Set(store.notes.map(\.id)), ["A/B/Deep.md", "A/Plan.md"])
        XCTAssertEqual(Set(try f.list().map(\.name)), ["A/B/Deep.md", "A/Plan.md"])

        // The trash keeps the folder, and a restored note goes back into it.
        XCTAssertEqual(store.delete(id), "A/Plan.md")
        XCTAssertEqual(store.trash.map(\.id), ["A/Plan.md"])
        XCTAssertEqual(store.restore("A/Plan.md"), "A/Plan.md")

        // Folders the sync leaves empty go away; a moved note leaves no copy in the trash.
        try f.remove(name: "A/B/Deep.md")
        XCTAssertFalse(FileManager.default.fileExists(atPath: dir.appendingPathComponent("A/B").path))
        XCTAssertTrue(store.trash.isEmpty)
    }

    func testImagesFollowTheirNote() throws {
        let f = FileFolder(dir)
        XCTAssertTrue(f.images())
        let photo = try Images.add("Photo", "jpg", Data("img".utf8), to: dir)
        let there = "attachments/" + photo
        XCTAssertTrue(Images.isOurs(photo))
        let a = store.create(color: "yellow", body: "One\n" + Images.line(photo))
        let b = store.create(color: "yellow", body: "Two\n" + Images.line(photo))
        XCTAssertEqual(Set(try f.list().map(\.name)), [a, b, there])

        // Another note still shows it, even from the trash.
        store.save(a, body: "One", color: nil)
        let t = store.delete(b)!
        XCTAssertNotNil(f.stat(name: there))
        store.deleteForever(t)
        XCTAssertNil(f.stat(name: there))
        XCTAssertNotNil(Images.find(photo, in: dir)) // in the trash for 30 days
        store.save(a, body: "One\n" + Images.line(photo), color: nil)
        XCTAssertNotNil(f.stat(name: there))

        // A deletion from another device keeps the file's name in the trash.
        try f.trash(name: there)
        XCTAssertTrue(FileManager.default.fileExists(atPath: dir.appendingPathComponent(".trash/" + there).path))
        // A note shows it, so it isn't deleted for good but comes back.
        Images.purge(in: dir, before: Date().addingTimeInterval(60))
        XCTAssertNotNil(f.stat(name: there))
    }

    func testAnImageStillInICloudIsNotADeletedOne() throws {
        let d = dir.appendingPathComponent("attachments")
        try FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        try Data("mine".utf8).write(to: d.appendingPathComponent("mine.png"))
        XCTAssertEqual(try FileFolder(dir).list().map(\.name), ["attachments/mine.png"])
        try Data().write(to: d.appendingPathComponent(".Photo.jpg.icloud"))
        XCTAssertThrowsError(try FileFolder(dir).list())
    }

    func testDaysAndPages() {
        XCTAssertEqual(Folders.pageOf("P/Journal/2026-12-29.md")?.journal, "P/Journal/")
        XCTAssertEqual(Folders.pageOf("journal/2026-12-29.md")?.day, "2026-12-29")
        for id in ["2026-12-29.md", "P/2026-12-29.md", "Journal/2026-13-29.md", "Journal/2026-12-29 2.md", "Journal/Ideas.md", "Journal/"] {
            XCTAssertNil(Folders.pageOf(id), id)
        }
        XCTAssertEqual(Day.add(1, to: "2026-12-31"), "2027-01-01")
        XCTAssertEqual(Day.label("2026-12-28", today: "2026-12-29"), "Yesterday")
        XCTAssertEqual(Folders.moved("A/x.md", from: "A", to: "B"), "B/x.md")
        XCTAssertEqual(Folders.moved("AB/x.md", from: "A", to: "B"), "AB/x.md")
    }

    func testProjects() throws {
        let top = store.create(color: "yellow", body: "Top")
        XCTAssertEqual(try store.createProject(" Home "), "Home")
        XCTAssertEqual(store.projects, ["Home"])
        for bad in ["", "home", "journal", "Attachments"] { XCTAssertThrowsError(try store.createProject(bad), bad) }
        XCTAssertEqual(try store.move(top, toProject: "Home"), "Home/Top.md")
        XCTAssertEqual(try store.renameProject("Home", "HOME"), "HOME")
        XCTAssertEqual(try store.renameProject("HOME", "House"), "House")
        XCTAssertEqual(store.board.map(\.id), ["House/Top.md"])

        store.deleteFolder("House")
        XCTAssertEqual(store.projects, [])
        XCTAssertEqual(store.trash.count, 1)
        store.undoDelete()
        XCTAssertEqual(store.board.map(\.id), ["House/Top.md"])

        // An empty one comes back too.
        try store.createProject("Empty")
        store.deleteFolder("Empty")
        XCTAssertEqual(store.projects, ["House"])
        store.undoDelete()
        XCTAssertEqual(store.projects, ["Empty", "House"])
    }

    func testAJournalIsOneNoteWithPages() throws {
        let j = try store.createJournal(in: "Work")
        XCTAssertEqual(j, "Work/Journal/")
        XCTAssertEqual(try store.createJournal(in: "Work"), j)
        XCTAssertEqual(store.board.first?.pages, [])

        let a = Folders.page(j, "2026-12-28"), b = Folders.page(j, "2026-12-29")
        // Looking at a day doesn't make a page.
        store.savePage(a, body: "", color: "blue", pinned: false, reminder: nil, finalize: true)
        XCTAssertNil(store.note(a))
        store.savePage(a, body: "- [ ] old", color: "blue", pinned: true, reminder: nil)
        XCTAssertEqual(store.note(a)?.pinned, true)
        store.savePage(b, body: "new", color: "pink", pinned: false, reminder: nil, finalize: true)

        XCTAssertEqual(store.board.map(\.id), [j])
        XCTAssertEqual(store.board.first?.pages?.map(\.id), [b, a])
        XCTAssertEqual(store.board.first?.body, "new")
        XCTAssertEqual(store.notes.count, 2)
        XCTAssertEqual(store.journalDays(j), ["2026-12-28", "2026-12-29"])
        store.setColor(j, "green")
        XCTAssertEqual(store.note(b)?.color, "green")
        XCTAssertEqual(store.note(a)?.color, "blue")

        // An emptied page goes away.
        store.savePage(b, body: "", color: "green", pinned: false, reminder: nil, finalize: true)
        XCTAssertNil(store.note(b))
        XCTAssertEqual(store.note(j)?.body, "- [ ] old")

        store.deleteFolder(j)
        XCTAssertTrue(store.board.isEmpty)
        store.undoDelete()
        XCTAssertEqual(store.note(a)?.body, "- [ ] old")
    }

    func testAJournalPageKeepsEditsMadeOutside() throws {
        let j = try store.createJournal(in: "")
        let day = Folders.page(j, "2026-12-29")
        store.savePage(day, body: "- [ ] a\n- [ ] b", color: "blue", pinned: false, reminder: nil)
        let base = NoteStore.Base(body: "- [ ] a\n- [ ] b", color: "blue")
        try Data("- [ ] a\n- [ ] b\n- [ ] c\n".utf8).write(to: dir.appendingPathComponent(day))
        store.savePage(day, from: base, body: "- [x] a\n- [ ] b", color: "blue", pinned: false, reminder: nil)
        let body = try XCTUnwrap(store.note(day)?.body)
        XCTAssertTrue(body.contains("- [x] a") && body.contains("- [ ] c"))

        // Ticking on the journal's card ticks its latest page.
        store.toggleTask(j, line: 0)
        XCTAssertNotEqual(store.note(day)?.body, body)

        // Leaving a page that was empty here but written elsewhere keeps it.
        let other = Folders.page(j, "2026-12-30")
        try Data("from Obsidian\n".utf8).write(to: dir.appendingPathComponent(other))
        store.savePage(other, from: NoteStore.Base(body: "", color: "blue"), body: "", color: "blue", pinned: false, reminder: nil, finalize: true)
        XCTAssertEqual(store.note(other)?.body, "from Obsidian")
    }

    func testAWholeVaultKeepsItsFoldersToItself() throws {
        let fm = FileManager.default
        try fm.createDirectory(at: dir.appendingPathComponent(".obsidian"), withIntermediateDirectories: true)
        try fm.createDirectory(at: dir.appendingPathComponent("Other"), withIntermediateDirectories: true)
        try Data("x".utf8).write(to: dir.appendingPathComponent("Other/Private.md"))
        let f = FileFolder(dir)
        XCTAssertFalse(f.subfolders())
        XCTAssertTrue(try f.list().isEmpty)
    }
}

/// The Rust engine is linked and answers.
final class EngineTests: XCTestCase {
    func testBadPairLinkIsRefused() {
        XCTAssertThrowsError(try parsePairLink(link: "vaultstickies://pair?nope"))
    }

    func testUnreachableServerIsAnError() throws {
        // An S3 server that doesn't exist: the engine reports Offline or Failed, not a crash.
        let s = SyncSettings(enabled: true, backend: "s3", s3Endpoint: "http://127.0.0.1:9", s3Region: "us-east-1", s3Bucket: "b", s3KeyId: "k")
        let remote = RemoteSettings(backend: s.backend, webdavUrl: "", webdavUser: "", webdavPassword: "", webdavDir: "Vault Stickies",
                                    s3Endpoint: s.s3Endpoint, s3Region: s.s3Region, s3Bucket: s.s3Bucket, s3KeyId: s.s3KeyId, s3Secret: "x",
                                    s3PathStyle: true, peerAddrs: "", peerFingerprint: "", peerToken: "")
        let opts = SyncOptions(vaultPath: "Sticky", e2ePassword: "", device: "test", localId: "t", siblingStatePath: "", e2eMethod: "")
        XCTAssertThrowsError(try testConnection(remote: remote, opts: opts))
    }
}

/// Where notes live: app storage or a picked folder (an Obsidian vault uses its Sticky folder).
@MainActor
final class StorageTests: XCTestCase {
    private var root: URL!
    private var defaults: UserDefaults!

    override func setUp() async throws {
        root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defaults = UserDefaults(suiteName: UUID().uuidString)!
    }

    override func tearDown() async throws {
        try? FileManager.default.removeItem(at: root)
    }

    func testPickingAVaultUsesItsStickyFolderAndIsRemembered() throws {
        let vault = root.appendingPathComponent("My Vault")
        try FileManager.default.createDirectory(at: vault.appendingPathComponent(".obsidian"), withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: vault.appendingPathComponent("Sticky"), withIntermediateDirectories: true)
        try Data("Hello from Obsidian".utf8).write(to: vault.appendingPathComponent("Sticky/Hi.md"))

        let store = NoteStore(dir: root, defaults: defaults)
        try store.useFolder(vault)
        XCTAssertEqual(store.mode, .folder)
        XCTAssertEqual(store.dir.lastPathComponent, "Sticky")
        XCTAssertEqual(store.notes.map(\.id), ["Hi.md"])
        XCTAssertTrue(store.sharedWithObsidian)
        XCTAssertTrue(FileManager.default.fileExists(atPath: store.dir.appendingPathComponent(NoteStore.marker).path))

        // Next launch: the bookmark brings the same folder back.
        let again = NoteStore(defaults: defaults)
        XCTAssertEqual(again.mode, .folder)
        XCTAssertEqual(again.dir.standardizedFileURL.path, store.dir.standardizedFileURL.path)
        XCTAssertEqual(again.notes.map(\.id), ["Hi.md"])
    }

    func testAPlainFolderIsUsedAsIs() throws {
        let folder = root.appendingPathComponent("Notes")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let store = NoteStore(dir: root, defaults: defaults)
        try store.useFolder(folder)
        XCTAssertEqual(store.dir.lastPathComponent, "Notes")
        store.useAppStorage()
        XCTAssertEqual(store.mode, .app)
        XCTAssertFalse(store.sharedWithObsidian)
        XCTAssertEqual(store.folderLabel, "App storage")
    }

    func testFlagsOnlyInASharedFolder() throws {
        let store = NoteStore(dir: root, defaults: defaults)
        store.writeFlag(ObsidianTurns.appFlag, "{}")
        XCTAssertNil(store.readFlag(ObsidianTurns.appFlag), "app storage has no flags")
        try store.useFolder(root)
        store.writeFlag(ObsidianTurns.appFlag, "{\"x\":1}")
        XCTAssertEqual(store.readFlag(ObsidianTurns.appFlag), "{\"x\":1}")
        XCTAssertTrue(store.notes.isEmpty, "flag files are not notes")
    }

    func testLabels() {
        XCTAssertEqual(NoteStore.label(for: URL(fileURLWithPath: "/private/var/mobile/Library/Mobile Documents/com~apple~CloudDocs/Vault/Sticky")), "iCloud Drive › Vault › Sticky")
        XCTAssertEqual(NoteStore.label(for: URL(fileURLWithPath: "/private/var/mobile/Library/Mobile Documents/iCloud~md~obsidian/Documents/Vault/Sticky")), "Obsidian › Vault › Sticky")
        XCTAssertEqual(NoteStore.label(for: URL(fileURLWithPath: "/private/var/mobile/Containers/Shared/AppGroup/X/File Provider Storage/Vault/Sticky")), "On My iPhone › Vault › Sticky")
    }
}

/// The board: reorder, pin by dragging, undo a delete.
@MainActor
final class BoardTests: XCTestCase {
    private var dir: URL!
    private var store: NoteStore!

    override func setUp() async throws {
        dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        store = NoteStore(dir: dir, defaults: UserDefaults(suiteName: UUID().uuidString)!)
    }

    override func tearDown() async throws {
        try? FileManager.default.removeItem(at: dir)
    }

    func testMoveReordersAndPins() {
        let a = store.create(color: "yellow", body: "A")
        let b = store.create(color: "yellow", body: "B")
        let c = store.create(color: "yellow", body: "C")
        store.arrange([a, b, c])
        XCTAssertEqual(store.notes.map(\.id), [a, b, c])
        store.move(c, before: a, pinned: false)
        XCTAssertEqual(store.notes.map(\.id), [c, a, b])
        // Dropped on the pinned section: pinned, and first.
        store.move(b, before: nil, pinned: true)
        XCTAssertEqual(store.notes.first?.id, b)
        XCTAssertEqual(store.note(b)?.pinned, true)
        XCTAssertEqual(store.notes.map(\.id), [b, c, a])
        // An edited note goes back to the top of its section.
        XCTAssertTrue(raw(c).contains("order: "))
        store.save(a, body: "A edited", color: nil)
        XCTAssertFalse(raw(a).contains("order: "))
    }

    private func raw(_ id: String) -> String {
        (try? String(contentsOf: dir.appendingPathComponent(id), encoding: .utf8)) ?? ""
    }

    func testAnOrderKeptOnThisDeviceMovesIntoTheNotes() throws {
        let defaults = UserDefaults(suiteName: UUID().uuidString)!
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        for (i, n) in ["A", "B", "C"].enumerated() {
            try "---\nupdated: 2026-12-0\(i + 1) 10:00\n---\n\(n)\n".write(to: dir.appendingPathComponent(n + ".md"), atomically: true, encoding: .utf8)
        }
        defaults.set(["B.md", "C.md", "A.md"], forKey: "order")
        let s = NoteStore(dir: dir, defaults: defaults)
        s.reload()
        XCTAssertEqual(s.notes.map(\.id), ["B.md", "C.md", "A.md"])
        XCTAssertNil(defaults.stringArray(forKey: "order"))
    }

    func testSharedFile() throws {
        let url = try NoteFile(id: "Sticky 1.md", body: "# Trip # Goa?\n- [ ] pack\n").write()
        XCTAssertEqual(url.lastPathComponent, "Trip Goa.md")
        XCTAssertEqual(try String(contentsOf: url, encoding: .utf8), "# Trip # Goa?\n- [ ] pack\n")
    }

    func testAnEmptyNewNoteDoesNotSync() {
        var synced = 0
        store.onLocalChange = { synced += 1 }
        let id = store.create(color: "yellow", body: "- [ ] ")
        XCTAssertEqual(synced, 0)
        store.save(id, body: "Milk", color: nil)
        XCTAssertEqual(synced, 1)
    }

    func testUndoDelete() {
        let id = store.save(store.create(color: "pink", body: ""), body: "Keep me", color: nil, finalize: true)
        store.delete(id)
        XCTAssertEqual(store.lastTrashed?.title, "\"Keep me\"")
        XCTAssertTrue(store.notes.isEmpty)
        store.undoDelete()
        XCTAssertEqual(store.notes.map(\.id), ["Keep me.md"])
        XCTAssertNil(store.lastTrashed)
    }
}

/// Obsidian's report, the sync link, and taking turns.
final class ObsidianTests: XCTestCase {
    func testParsesTheBridgeReport() {
        let s = ObsidianStatus.parse(#"{"vault":"My Vault","syncing":false,"last_ok":1000,"last_error":null,"updated":1000}"#)
        XCTAssertEqual(s?.vault, "My Vault")
        XCTAssertEqual(s?.lastOk, 1000)
        XCTAssertNil(s?.lastError)
        XCTAssertNil(ObsidianStatus.parse("not json"))
        XCTAssertEqual(s?.text(now: 1000 + 5 * 60_000), "Synced 5 min ago")
    }

    func testSyncLink() {
        XCTAssertEqual(ObsidianStatus.syncLink(vault: "My Vault")?.absoluteString, "obsidian://vault-stickies?vault=My%20Vault&run=sync&back=1")
    }

    func testObsidianSyncingIgnoresStaleFlags() {
        let now: Int64 = 10_000_000
        XCTAssertTrue(ObsidianTurns.obsidianSyncing(#"{"syncing":true,"updated":\#(now - 1000)}"#, now: now))
        XCTAssertFalse(ObsidianTurns.obsidianSyncing(#"{"syncing":true,"updated":\#(now - 4 * 60_000)}"#, now: now))
        XCTAssertFalse(ObsidianTurns.obsidianSyncing(#"{"syncing":false,"updated":\#(now)}"#, now: now))
        XCTAssertFalse(ObsidianTurns.obsidianSyncing(nil, now: now))
    }

    func testAppFlagIsJSON() throws {
        let f = ObsidianTurns.Flag(backend: "peer", device: "iPhone \"X\"", syncing: true, updated: 5, lastOk: 3, lastError: nil)
        let obj = try JSONSerialization.jsonObject(with: Data(f.json().utf8)) as? [String: Any]
        XCTAssertEqual(obj?["device"] as? String, "iPhone \"X\"")
        XCTAssertEqual(obj?["syncing"] as? Bool, true)
        XCTAssertTrue(obj?["last_error"] is NSNull)
    }
}

/// Links from the computer's QR code and the bridge plugin.
@MainActor
final class LinkTests: XCTestCase {
    func testLinksOpenTheRightScreen() {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = NoteStore(dir: dir, defaults: UserDefaults(suiteName: UUID().uuidString)!)
        let id = store.save(store.create(color: "yellow", body: ""), body: "My Note", color: nil, finalize: true)
        let r = AppRouter()
        r.open(URL(string: "vaultstickies://open?note=My%20Note")!, store: store)
        XCTAssertEqual(r.editing, id)
        let inProject = store.create(color: "yellow", body: "Plan", folder: "Work")
        r.open(URL(string: "vaultstickies://open?note=Sticky/Work/Plan")!, store: store)
        XCTAssertEqual(r.editing, inProject)
        r.open(URL(string: "vaultstickies://board")!, store: store)
        XCTAssertNil(r.editing)
        r.open(URL(string: "vaultstickies://new")!, store: store)
        XCTAssertNotNil(r.editing)
        r.open(URL(string: "vaultstickies://pair?nope")!, store: store)
        if case .error = r.alert {} else { XCTFail("a bad pair link shows an error") }
    }
}

/// Reminders in the notes; the same cases as Android's `RemindTest`.
@MainActor
final class RemindTests: XCTestCase {
    private func t(_ s: String) -> Date { Remind.parse(s)! }

    func testReadsAndWritesAnItemsReminder() {
        let item = "Call mum ⏰ 2026-12-30 18:00"
        XCTAssertEqual(Remind.of(item), t("2026-12-30 18:00"))
        XCTAssertEqual(Remind.strip(item), "Call mum")
        XCTAssertEqual(Remind.with("Call mum", Remind.of(item)), item)
        XCTAssertEqual(Remind.with(item, t("2027-01-02 08:05")), "Call mum ⏰ 2027-01-02 08:05")
        XCTAssertEqual(Remind.with(item, nil), "Call mum")
        XCTAssertEqual(Remind.strip("Pay ⏰\u{FE0F}2026-12-30T18:00 📅 2026-12-31"), "Pay 📅 2026-12-31")
        XCTAssertEqual(NoteFormat.titleOf("- [ ] " + item, fallback: ""), "Call mum")
        XCTAssertEqual(Remind.parse("\"2026-12-30T18:00:00\""), t("2026-12-30 18:00"))
        for s in ["", "⏰", "wake up ⏰ early", "⏰ 2026-12-30", "⏰ 2026-13-30 18:00", "⏰ 2026-12-30 18:001", "at 2026-12-30 18:00"] {
            XCTAssertNil(Remind.of(s), s)
        }
    }

    func testChangesItems() {
        let body = "Home\n- [ ] Milk ⏰ 2026-12-30 18:00\n- [x] Eggs ⏰ 2026-12-30 19:00"
        let at = t("2026-12-30 18:00")
        XCTAssertEqual(Remind.items(body).map(\.text), ["Milk"])
        XCTAssertEqual(Remind.changeItem(body, text: "Milk", was: at, to: nil, tick: true), "Home\n- [x] Milk\n- [x] Eggs ⏰ 2026-12-30 19:00")
        XCTAssertNil(Remind.changeItem(body, text: "Milk", was: t("2026-12-30 18:01"), to: nil, tick: false))
        XCTAssertEqual(Remind.setItem("- [ ] a\n- [ ] b", line: 1, at), "- [ ] a\n- [ ] b ⏰ 2026-12-30 18:00")
    }

    func testChoicesAreToCome() {
        XCTAssertEqual(Remind.choices(t("2026-12-29 10:00")).map { Remind.format($0.at) }, ["2026-12-29 18:00", "2026-12-30 08:00", "2027-01-04 08:00"])
        XCTAssertEqual(Remind.choices(t("2026-12-28 18:00")).map { Remind.format($0.at) }, ["2026-12-29 08:00", "2027-01-04 08:00"])
    }

    func testAnswersInTheStoreAndPlansAlerts() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = NoteStore(dir: dir, defaults: UserDefaults(suiteName: UUID().uuidString)!)
        let at = t("2026-12-30 18:00")
        let id = store.create(color: "yellow", body: "Home\n- [ ] Milk ⏰ 2026-12-30 18:00\n- [ ] Tea ⏰ 2026-12-30 19:00\n- [ ] Old ⏰ 2026-12-01 19:00")
        store.setReminder(id, at)
        XCTAssertEqual(store.note(id)?.reminder, at)

        let plan = Reminders.plan(Reminders.of(store.notes), now: at)
        XCTAssertEqual(Set(plan.due.map(\.text)), [nil, "Milk"])
        XCTAssertEqual(plan.later.map(\.text), ["Tea"])

        store.answerReminder(id, text: nil, was: at.addingTimeInterval(60), to: nil, tick: false) // changed elsewhere
        XCTAssertEqual(store.note(id)?.reminder, at)
        store.answerReminder(id, text: nil, was: at, to: nil, tick: false)
        XCTAssertNil(store.note(id)?.reminder)
        store.answerReminder(id, text: "Milk", was: at, to: nil, tick: true)
        XCTAssertEqual(store.note(id)?.body.hasPrefix("Home\n- [x] Milk\n"), true)
    }
}

/// Markdown on cards and the editor's list rules.
final class MarkdownTests: XCTestCase {
    func testParsesLines() {
        let l = MdLine.parse("# Title\n- [x] done\n  - item\n1. one\n---\nhttps://example.com\n\ntext")
        XCTAssertEqual(l[0], .heading(index: 0, level: 1, text: "Title"))
        XCTAssertEqual(l[1], .task(index: 1, indent: 0, done: true, text: "done"))
        XCTAssertEqual(l[2], .bullet(index: 2, indent: 2, text: "item"))
        XCTAssertEqual(l[3], .numbered(index: 3, indent: 0, number: "1.", text: "one"))
        XCTAssertEqual(l[4], .rule(index: 4))
        XCTAssertEqual(l[5], .link(index: 5, title: "", url: "https://example.com"))
        XCTAssertEqual(l[6], .blank(index: 6))
        XCTAssertEqual(l[7], .text(index: 7, text: "text"))
    }

    func testInlineMarkersAreHidden() {
        let a = InlineMd.attributed("a **b** ==c== [d](https://x.y)", ink: .black)
        XCTAssertEqual(String(a.characters), "a b c d")
    }

    func testListEditing() {
        XCTAssertEqual(MdEdit.continuation(MdEdit.prefix("  - [x] milk")), "  - [ ] ")
        XCTAssertEqual(MdEdit.continuation(MdEdit.prefix("- bread")), "- ")
        XCTAssertEqual(MdEdit.continuation(MdEdit.prefix("3. three")), "4. ")
        XCTAssertEqual(MdEdit.continuation(MdEdit.prefix("plain")), "")
        XCTAssertEqual(MdEdit.toggle("milk", to: .task), "- [ ] milk")
        XCTAssertEqual(MdEdit.toggle("- [ ] milk", to: .task), "milk")
        XCTAssertEqual(MdEdit.toggle("- [ ] milk", to: .bullet), "- milk")
        XCTAssertEqual(MdEdit.indent("- milk", by: 2), "  - milk")
        XCTAssertEqual(MdEdit.indent("  - milk", by: -2), "- milk")
        XCTAssertEqual(MdEdit.indent("text", by: 2), "text")
        XCTAssertEqual(MdEdit.cycleHeading("Title"), "# Title")
        XCTAssertEqual(MdEdit.cycleHeading("### Title"), "Title")
    }
}

/// The same rules as the desktop's `tests/lists.test.js`.
final class ListTests: XCTestCase {
    func testNumbersCountUpPerListAndLevel() {
        func n(_ s: String) -> [Int?] { MdEdit.numbers(s.components(separatedBy: "\n")) }
        XCTAssertEqual(n("5. a\n9. b"), [5, 6])
        XCTAssertEqual(n("1. a\n    1. x\n    7. y\n8. b\n    3. z"), [1, 1, 2, 2, 3])
        XCTAssertEqual(n("1. a\n    - note\n3. b"), [1, nil, 2])
        XCTAssertEqual(n("1. a\n\n1. b\ntext\n4. c"), [1, nil, 1, nil, 4])
        XCTAssertEqual(n("1. a\n1) b\n2) c"), [1, 1, 2])
        XCTAssertEqual(MdLine.parse("5. a\n5. b")[1], .numbered(index: 1, indent: 0, number: "6.", text: "b"))
    }

    func testEditsRenumberTheList() {
        let was = "1. a\n2. b\n3. c"
        XCTAssertEqual(MdEdit.renumber("1. a\n2. new\n2. b\n3. c", was: was), "1. a\n2. new\n3. b\n4. c")
        XCTAssertEqual(MdEdit.renumber("2. b\n3. c", was: was), "1. b\n2. c")
        XCTAssertEqual(MdEdit.renumber("4. new", was: ""), "4. new")
        XCTAssertEqual(MdEdit.indent("2. b", by: 2), "  1. b")
        XCTAssertEqual(MdEdit.continuation(MdEdit.prefix("1) a")), "2) ")
    }

    func testLinesMoveWithTheirSubItems() {
        let l = ["- a", "  - a1", "- b", "text"]
        XCTAssertEqual(MdEdit.move(l, 0, by: 1)?.lines, ["- b", "- a", "  - a1", "text"])
        XCTAssertEqual(MdEdit.move(l, 0, by: 1)?.at, 1)
        XCTAssertEqual(MdEdit.move(l, 2, by: -1)?.lines, ["- b", "- a", "  - a1", "text"])
        XCTAssertEqual(MdEdit.move(l, 2, by: 1)?.lines, ["- a", "  - a1", "text", "- b"])
        XCTAssertNil(MdEdit.move(l, 1, by: -1))
        XCTAssertNil(MdEdit.move(l, 1, by: 1))
        XCTAssertNil(MdEdit.move(l, 3, by: 1))
    }

    @MainActor
    func testTheEditorNumbersAndMovesLines() {
        let v = MarkdownTextView()
        v.setMarkdown("1. a\n2. b\n3. c")
        v.selectedRange = NSRange(location: 4, length: 0)
        XCTAssertFalse(v.textView(v, shouldChangeTextIn: v.selectedRange, replacementText: "\n"))
        XCTAssertEqual(v.text, "1. a\n2. \n3. b\n4. c")
        XCTAssertEqual(v.selectedRange.location, 8)
        v.setMarkdown("1. a\n2. b\n3. c")
        v.selectedRange = NSRange(location: 14, length: 0)
        v.moveLine(-1)
        XCTAssertEqual(v.text, "1. a\n2. c\n3. b")
        XCTAssertEqual(v.selectedRange.location, 9)
    }
}

final class DoneLastTests: XCTestCase {
    func testTickedItemsGoLastAndKeepTheirLines() {
        let body = "Shopping\n- [x] Milk\n  - [ ] skimmed\n- [ ] Bread\n- [x] Eggs\n- [ ] Tea\n\nAfter"
        let order = MdLine.doneLast(MdLine.parse(body)).map(\.index)
        XCTAssertEqual(order, [0, 3, 5, 1, 2, 4, 6, 7])
    }

    func testSeparateListsStaySeparate() {
        let body = "- [x] a\n- [ ] b\nText\n- [x] c\n- [ ] d"
        XCTAssertEqual(MdLine.doneLast(MdLine.parse(body)).map(\.index), [1, 0, 2, 4, 3])
    }
}

final class ImageTests: XCTestCase {
    func testLinesThatShowImages() {
        let body = "![[A b.jpg]]\ntext ![[x/C.png|300]] [[Note]] ![[Other note]]\n![d](attachments/D%20e.svg) ![f](<attachments/F g.png>)\n![w](https://x.org/w.png)"
        XCTAssertEqual(Images.embeds(body), ["A b.jpg", "C.png", "D e.svg", "F g.png"])
        XCTAssertEqual(MdLine.parse("a\n ![[A b.jpg]] ")[1], .image(index: 1, file: "A b.jpg"))
        XCTAssertNil(Images.only("see ![[A b.jpg]]"))
        XCTAssertEqual(NoteFormat.titleOf("![[A b.jpg]]\nTrip", fallback: "x"), "Trip")
    }

    func testAddingAndReplacingLines() {
        XCTAssertEqual(Images.insert(["a.jpg"], into: "", after: nil), "![[a.jpg]]")
        XCTAssertEqual(Images.insert(["a.jpg", "b.jpg"], into: "one\ntwo", after: 0), "one\n![[a.jpg]]\n![[b.jpg]]\ntwo")
        XCTAssertEqual(Images.insert(["a.jpg"], into: "one\n\ntwo", after: 1), "one\n![[a.jpg]]\ntwo")
        XCTAssertEqual(Images.replace("a.svg", with: "b.svg", in: "x\n![[a.svg]]"), "x\n![[b.svg]]")
        XCTAssertEqual(Images.replace("a.svg", with: nil, in: "x\n![[a.svg]]\ny"), "x\ny")
    }

    func testDrawingsAreReadAsTheyWereWritten() {
        let strokes = [Stroke(color: 0xD93025, width: 4, opacity: 1, points: [CGPoint(x: 10, y: 20.5), CGPoint(x: 300, y: 200)]),
                       Stroke(color: 0xF29900, width: 20, opacity: 0.4, points: [CGPoint(x: -5, y: 5), CGPoint(x: -5, y: 5)])]
        let svg = Drawing.svg(strokes)
        XCTAssertTrue(svg.contains("d=\"M10 20.5L300 200\" fill=\"none\" stroke=\"#d93025\" stroke-width=\"4\" stroke-linecap"))
        let d = Drawing(svg: svg)
        XCTAssertEqual(d?.strokes, strokes)
        XCTAssertEqual(d?.box, CGRect(x: -31, y: -21, width: 349, height: 239))
        XCTAssertEqual(d?.image(side: 100).size.width, 100)
        XCTAssertNil(Drawing(svg: "<svg viewBox=\"0 0 9 9\"></svg>"))
        XCTAssertEqual(Drawing.svg([]), "")
    }

    @MainActor
    func testTheBoardErasesWholeLinesAndUndoes() {
        let board = DrawBoard([])
        XCTAssertNil(board.result)
        let line = Stroke(color: 0x202124, width: 4, opacity: 1, points: [CGPoint(x: 0, y: 0), CGPoint(x: 100, y: 0)])
        board.change([line])
        XCTAssertFalse(board.erase(at: CGPoint(x: 50, y: 40), slack: 8, continued: false))
        XCTAssertTrue(board.erase(at: CGPoint(x: 50, y: 6), slack: 8, continued: false))
        XCTAssertEqual(board.result, "")
        board.undo()
        XCTAssertEqual(board.strokes, [line])
        board.undo()
        XCTAssertNil(board.result)
    }

    func testPhotosAreMadeSmaller() throws {
        let f = UIGraphicsImageRendererFormat()
        f.scale = 1
        let big = UIGraphicsImageRenderer(size: CGSize(width: 3000, height: 1500), format: f).image { c in
            UIColor.red.setFill()
            c.fill(CGRect(x: 0, y: 0, width: 3000, height: 1500))
        }
        let (data, ext) = try Images.shrink(big.jpegData(compressionQuality: 0.9)!)
        XCTAssertEqual(ext, "jpg")
        XCTAssertEqual(UIImage(data: data)?.size, CGSize(width: 2048, height: 1024))
        XCTAssertEqual(try Images.shrink(big.pngData()!).1, "png")
        XCTAssertThrowsError(try Images.shrink(Data("no image".utf8)))
    }
}
