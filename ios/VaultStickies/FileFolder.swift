import Foundation

/// The notes folder as the Rust sync engine sees it. Each write takes the
/// folder lock, so a sync never writes a note at the same moment as the app.
final class FileFolder: NoteFolder, @unchecked Sendable {
    let dir: URL
    private let fm = FileManager.default

    init(_ dir: URL) { self.dir = dir }

    private func info(_ name: String) -> LocalFile? {
        let url = dir.appendingPathComponent(name)
        guard let a = try? fm.attributesOfItem(atPath: url.path), (a[.type] as? FileAttributeType) == .typeRegular else { return nil }
        let size = (a[.size] as? NSNumber)?.uint64Value ?? 0
        let mod = (a[.modificationDate] as? Date) ?? Date()
        return LocalFile(name: name, size: size, mtime: Int64(mod.timeIntervalSince1970 * 1000))
    }

    private func fail(_ e: Error) -> SyncException { .Failed(msg: e.localizedDescription) }

    func list() throws -> [LocalFile] {
        do { return try (Folders.notes(in: dir) + Images.attachments(in: dir)).compactMap(info) } catch let e as SyncException { throw e } catch { throw fail(error) }
    }

    func read(name: String) throws -> Data {
        do { return try Data(contentsOf: dir.appendingPathComponent(name)) } catch { throw fail(error) }
    }

    func write(name: String, data: Data) throws -> LocalFile {
        folderLock.lock()
        defer { folderLock.unlock() }
        let url = dir.appendingPathComponent(name)
        do {
            try fm.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            try data.write(to: url, options: .atomic)
        } catch { throw fail(error) }
        guard let f = info(name) else { throw SyncException.Failed(msg: "Could not write \(name)") }
        return f
    }

    /// A note deleted on another device goes to `.trash`, as deleting it here does.
    func trash(name: String) throws {
        folderLock.lock()
        defer { folderLock.unlock() }
        if Images.isAttachment(name) { return Images.move(Folders.fileOf(name), in: dir, toTrash: true) }
        guard fm.fileExists(atPath: dir.appendingPathComponent(name).path) else { return }
        do { _ = try Folders.trash(name, in: dir) } catch { throw fail(error) }
        Folders.removeEmpty(in: dir, around: name)
    }

    /// A note that another device moved: it is already at its new place.
    func remove(name: String) throws {
        folderLock.lock()
        defer { folderLock.unlock() }
        do { try fm.removeItem(at: dir.appendingPathComponent(name)) } catch { throw fail(error) }
        Folders.removeEmpty(in: dir, around: name)
    }

    /// `list` has the images too; without this the sync would take them for deleted.
    func images() -> Bool { true }

    func subfolders() -> Bool { !Folders.isVaultRoot(dir) }

    func stat(name: String) -> LocalFile? { info(name) }
}
