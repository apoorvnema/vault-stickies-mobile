import SwiftUI

/// Asking for a project's name: the one to rename, or nil for a new one.
struct ProjectNaming: Equatable {
    let project: String?
}

/// The board's questions about projects: a name, and whether to delete one.
struct ProjectPrompts: ViewModifier {
    @EnvironmentObject var store: NoteStore
    @EnvironmentObject var router: AppRouter
    @Binding var naming: ProjectNaming?
    @Binding var deleting: String?
    @State private var name = ""

    func body(content: Content) -> some View {
        content
            .alert(naming?.project == nil ? "New project" : "Rename project",
                   isPresented: Binding(get: { naming != nil }, set: { if !$0 { naming = nil } }), presenting: naming) { n in
                TextField("Name", text: $name)
                Button("Save") { save(n.project) }
                Button("Cancel", role: .cancel) {}
            }
            .onChange(of: naming) { n in
                if let n { name = n.project.map(Folders.fileOf) ?? "" }
            }
            .confirmationDialog(deleting.map { "Delete the project “\(Folders.label($0))”?" } ?? "",
                                isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } }),
                                titleVisibility: .visible, presenting: deleting) { p in
                Button("Delete project", role: .destructive) { store.deleteFolder(p) }
            } message: { p in
                Text(message(store.notes.filter { Folders.isIn($0.id, p) }.count))
            }
    }

    private func message(_ count: Int) -> String {
        switch count {
        case 0: return "It has no notes."
        case 1: return "Its note goes to Trash."
        default: return "Its \(count) notes go to Trash."
        }
    }

    private func save(_ project: String?) {
        do {
            let path = try project.map { try store.renameProject($0, name) } ?? store.createProject(name)
            router.project = path
        } catch {
            let why = error.localizedDescription
            // Once this question has gone: only one can show at a time.
            Task { @MainActor in
                try? await Task.sleep(nanoseconds: 600_000_000)
                router.alert = .problem(why)
            }
        }
    }
}
