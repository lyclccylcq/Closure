import AppKit

#if RESUME_LAUNCHER
// The signed launcher and the private SwiftUI window are siblings in Contents/Helpers.
// Wait for Launch Services to finish before requesting focus for the accessory window.
@main
struct ResumeLauncher {
    static func main() {
        let folder = URL(fileURLWithPath: CommandLine.arguments[0]).deletingLastPathComponent()
        let target = folder.appendingPathComponent("ResumeAssistant.app", isDirectory: true)
        let config = NSWorkspace.OpenConfiguration()
        config.activates = true
        config.addsToRecentItems = false
        config.createsNewApplicationInstance = false
        config.allowsRunningApplicationSubstitution = false
        NSWorkspace.shared.openApplication(at: target, configuration: config) { app, error in
            guard let app, error == nil, app.bundleIdentifier == "local.closure.desktop.preview.resume",
                  app.bundleURL?.standardizedFileURL.path == target.standardizedFileURL.path else { exit(1) }
            exit(app.activate(options: [.activateAllWindows]) ? 0 : 1)
        }
        RunLoop.main.run()
    }
}
#else
import SwiftUI
import WebKit

// The helper has no Dock tile. A click in Closure must also bring back a minimized window.
@MainActor
final class ResumeWindowDelegate: NSObject, NSApplicationDelegate {
    private weak var window: NSWindow?

    func show(_ sender: NSApplication) {
        if window == nil {
            window = sender.windows.first { $0.canBecomeMain && !($0 is NSPanel) }
        }
        guard let window else { return }
        if window.isMiniaturized { window.deminiaturize(nil) }
        sender.activate()
        window.makeKeyAndOrderFront(nil)
        window.attachedSheet?.makeKeyAndOrderFront(nil)
    }

    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        show(sender)
        return false
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool { true }
}

@main @MainActor
struct ClosureResumeHost: App {
    @NSApplicationDelegateAdaptor(ResumeWindowDelegate.self) private var delegate
    private let batch: Batch
    private let portals: Portals

    init() {
        let empty = Batch()
        batch = empty
        // Reuse the embedded assistant's existing profile, including logins made before this upgrade.
        let profile = WKWebsiteDataStore.default()
        portals = Portals(batch: empty, dataStore: profile)
    }

    var body: some Scene {
        Window("简历助手", id: "resume") {
            Workspace(batch: batch, portals: portals)
                .onAppear { DispatchQueue.main.async { delegate.show(NSApp) } }
        }
        .defaultSize(width: 1230, height: 790)
        .windowResizability(.contentMinSize)
    }
}
#endif
