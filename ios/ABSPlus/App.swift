import StoreKit
import SwiftUI

@main
struct ABSPlusApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var delegate

    var body: some Scene {
        WindowGroup {
#if DEBUG
            if ProcessInfo.processInfo.arguments.contains("--download-removal-test") {
                DownloadRemovalFixture()
            } else if ProcessInfo.processInfo.arguments.contains("--progress-test") {
                ProgressFixture()
            } else if ProcessInfo.processInfo.arguments.contains("--download-retry-test") {
                DownloadRetryFixture()
            } else if ProcessInfo.processInfo.arguments.contains("--isolation-test") {
                IsolationFixture()
            } else if ProcessInfo.processInfo.arguments.contains("--retained-test") {
                RetainedFixture()
            } else if ProcessInfo.processInfo.arguments.contains("--fold-test") {
                FoldFixture()
            } else { RootView() }
#else
            RootView()
#endif
        }
    }
}

final class AppDelegate: NSObject, UIApplicationDelegate {
    func application(_ application: UIApplication, didFinishLaunchingWithOptions options: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        Downloader.shared.retireLegacyDownloads()
        return true
    }

    func application(_ a: UIApplication, handleEventsForBackgroundURLSession id: String, completionHandler: @escaping () -> Void) {
        Downloader.shared.retireLegacyDownloads()
        completionHandler() // obsolete background transfers are never adopted
    }
}

struct RootView: View {
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.requestReview) private var requestReview
    @State private var full = false
    @State private var tab = 0
    /// in the app with playback stopped without an error and the full player closed
    private var calm: Bool { scenePhase == .active && !full && !player.playing && player.playbackError == nil && !app.offline }

    var body: some View {
        Group {
            if app.me == nil || app.expired {
                LoginView()
            } else {
                TabView(selection: $tab) {
                    Tab("Home", systemImage: "house", value: 0) { Stack { HomeView() } }
                    Tab("Library", systemImage: "books.vertical", value: 1) { Stack { LibraryView() } }
                    Tab("Series", systemImage: "square.stack", value: 2) { Stack { SeriesView() } }
                    Tab("Favorites", systemImage: "heart", value: 3) { Stack { FavoritesView() } }
                }
                .tabViewStyle(.sidebarAdaptable) // iPad: a tab bar that opens into a sidebar; iPhone: the tab bar
                .tabViewSidebarBottomBar { // iPad: Feedback at the sidebar's foot too
                    Button { Feedback.send() } label: { Label("Send feedback", systemImage: "bubble.left").frame(maxWidth: .infinity, alignment: .leading) }
                        .padding(.horizontal, 20).padding(.vertical, 12)
                }
                .id(app.mediaEpoch)
                .tabViewBottomAccessory(isEnabled: player.now != nil) {
                    MiniPlayer().onTapGesture { full = true }
                }
                .safeAreaInset(edge: .top, spacing: 0) {
                    if app.offline {
                        HStack {
                            Text("Offline · showing downloads only").font(.footnote.weight(.semibold))
                            Spacer()
                            Button(app.pinging ? "Connecting…" : "Retry") { Task { await app.ping() } }.font(.footnote.weight(.semibold)).disabled(app.pinging)
                        }
                        .padding(.horizontal, 16).padding(.vertical, 8)
                        .foregroundStyle(.white)
                        .background(.red.gradient)
                    }
                }
                .sheet(isPresented: $full) { FullPlayer().presentationSizing(.page) } // iPad: a page-sized sheet, not a small form
                .task(id: app.mediaEpoch) {
                    let epoch = app.mediaEpoch
                    app.startProgressReplay()
                    await player.restore()
                    guard epoch == app.mediaEpoch, !Task.isCancelled else { return }
                    await app.resumeQueue()
                }
                .task(id: calm) {
                    guard calm else { return }
                    try? await Task.sleep(for: .seconds(2))
                    if !Task.isCancelled && RatingPrompt.ask() { requestReview() }
                }
            }
        }
        .onChange(of: scenePhase, initial: true) { _, phase in if phase == .active { RatingPrompt.used() } }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active { app.startProgressReplay(); Task { await app.resumeQueue() } }
        }
        .onChange(of: app.mediaEpoch) { full = false; tab = 0 }
        .overlay(alignment: .top) {
            if let t = app.toast {
                Text(t).font(.subheadline.weight(.medium)).multilineTextAlignment(.center)
                    .padding(.horizontal, 16).padding(.vertical, 10)
                    .glassEffect()
                    .padding(.horizontal, 24)
                    .transition(.move(edge: .top).combined(with: .opacity))
                    .onTapGesture { app.toast = nil }
            }
        }
        .animation(.default, value: app.toast)
        .task(id: app.toast) {
            guard app.toast != nil else { return }
            try? await Task.sleep(for: .seconds(5)) // time to read a sentence
            guard !Task.isCancelled else { return }
            app.toast = nil
        }
        .task(id: app.offline) { // try to get back online every 10s
            while app.offline && !Task.isCancelled {
                try? await Task.sleep(for: .seconds(10))
                guard !Task.isCancelled else { return }
                await app.ping()
            }
        }
        .confirmationDialog("Resume “\(player.choices?.title.title ?? "")” from", isPresented: Bindable(player).choices.some(), titleVisibility: .visible) {
            if let c = player.choices {
                ForEach(c.positions.indices, id: \.self) { i in
                    Button("\(c.positions[i].who) — \(fmt(c.positions[i].time))") { player.resume(c, at: i) }
                }
            }
        }
    }
}

struct LoginView: View {
    @State private var url = app.server
    @State private var user = ""
    @State private var pass = ""
    @State private var busy = false
    @State private var request: Task<Void, Never>?
    @State private var error: String?

    var body: some View {
        ScrollView {
            VStack(spacing: 12) {
                Image("Logo").resizable().frame(width: 96, height: 96)
                    .clipShape(.rect(cornerRadius: 22)).padding(.top, 56)
                Text("ABS+").font(.largeTitle.bold())
                Text("A tiny, fast Audiobookshelf player").foregroundStyle(.secondary).padding(.bottom, 20)
                Group {
                    TextField("Server URL", text: $url).keyboardType(.URL).textContentType(.URL)
                    TextField("Username", text: $user).textContentType(.username)
                    SecureField("Password", text: $pass).textContentType(.password)
                }
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .padding(14)
                .background(.fill.tertiary, in: .rect(cornerRadius: 12))
                Button(action: signIn) {
                    Group { if busy { ProgressView().accessibilityLabel("Signing in") } else { Text("Sign in") } }.frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .controlSize(.large)
                .disabled(busy || url.isEmpty || user.isEmpty)
                .padding(.top, 8)
                if let error { Text(error).foregroundStyle(.red).accessibilityIdentifier("login.error") }
                Text("You need an Audiobookshelf server to sign in to.")
                    .font(.footnote).foregroundStyle(.secondary).padding(.top, 8)
                Button("Send feedback") { Feedback.send() }.font(.footnote) // where people get stuck: one tap to ask
            }
            .padding(24)
            .frame(maxWidth: 480)
            .frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.interactively)
        .onSubmit(signIn)
        .onDisappear { request?.cancel(); request = nil; busy = false }
    }

    private func signIn() {
        guard !busy, !url.isEmpty, !user.isEmpty else { return }
        busy = true
        let epoch = app.mediaEpoch
        error = nil
        request = Task {
            defer { busy = false }
            do { _ = try await app.login(url, user, pass, main: true) } catch {
                if epoch == app.mediaEpoch, !Task.isCancelled, !(error is CancellationError) { self.error = error.localizedDescription }
            }
        }
    }
}

struct MiniPlayer: View {
    var body: some View {
        if let n = player.now {
            HStack(spacing: 10) {
                Cover(id: n.item, radius: 6).frame(width: 32, height: 32)
                VStack(alignment: .leading, spacing: 0) {
                    Text(n.title).font(.subheadline.weight(.semibold)).lineLimit(1)
                    Text(n.author).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                }
                Spacer(minLength: 0)
                if player.buffering { ProgressView().accessibilityLabel("Buffering audio") }
                HStack(spacing: 10) {
                    Button { player.toggle() } label: { Image(systemName: player.playing ? "pause.fill" : "play.fill").font(.title3) }
                        .accessibilityLabel(player.playing ? "Pause" : "Play")
                        .keyboardShortcut(.space, modifiers: []) // a hardware keyboard (iPad) plays and pauses with Space
                    Button { player.skip(30) } label: { Image(systemName: "goforward.30").font(.title3) }
                        .accessibilityLabel("Forward 30 seconds")
                }
                .environment(\.layoutDirection, .leftToRight) // media controls aren't mirrored in RTL languages
            }
            .buttonStyle(.plain)
            .padding(.horizontal, 12)
            .contentShape(.rect)
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("mini")
        }
    }
}

struct FullPlayer: View {
    @State private var drag: Double?
    @State private var area = CGSize.zero
    @Environment(\.horizontalSizeClass) private var size

    var body: some View {
        if let n = player.now {
            let t = drag ?? player.pos
            let regular = size == .regular
            // Regular width (iPhone Duo inner display) gets a bigger cover and controls at a comfortable width; a
            // window wider than tall puts the cover beside them. AnyLayout keeps the controls' identity (and a
            // slider drag in progress) when either changes.
            let side = regular && area.width > area.height
            let layout = side ? AnyLayout(HStackLayout(spacing: 40)) : AnyLayout(VStackLayout(spacing: 20))
            VStack(spacing: 20) {
                // Regular width (an iPad's page sheet, a Duo's inner display) has height to spare: centered, not top-heavy.
                // The spacer has its own slot, so the layout below keeps its identity when the size class changes.
                if regular { Spacer(minLength: 0) }
                layout {
                    Cover(id: n.item, radius: 16)
                        .frame(maxWidth: regular ? 440 : 340)
                        .shadow(color: .black.opacity(0.25), radius: 20, y: 10)
                        .padding(.top, 40)
                    VStack(spacing: 20) { controls(n, t) }
                        .frame(maxWidth: regular ? 560 : nil)
                        .padding(.top, side ? 40 : 0)
                }
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 24)
            .onGeometryChange(for: CGSize.self) { $0.size } action: { area = $0 }
            .presentationDragIndicator(.visible)
        }
    }

    @ViewBuilder private func controls(_ n: Now, _ t: Double) -> some View {
        VStack(spacing: 4) {
            Text(n.title).font(.title2.bold()).multilineTextAlignment(.center).lineLimit(2)
            Text(n.author).font(.headline).foregroundStyle(.secondary).lineLimit(1)
        }
        if player.buffering { ProgressView("Buffering audio…") }
        if let error = player.playbackError {
            Text(error).font(.footnote).foregroundStyle(.red)
            Button("Retry playback") { player.play() }
        }
        VStack(spacing: 2) {
            Slider(value: Binding(get: { t }, set: { drag = $0 }), in: 0...max(1, n.duration)) { editing in
                if !editing, let d = drag {
                    player.seek(d)
                    drag = nil
                }
            }
            HStack {
                Text(fmt(t))
                Spacer()
                Text(verbatim: "\u{2066}-" + fmt(n.duration - t) + "\u{2069}") // isolated LTR: "-1:02:03", not "1:02:03-"
            }
            .font(.caption.monospacedDigit()).foregroundStyle(.secondary)
        }
        // Media controls and the timeline stay left to right in RTL languages (Material/HIG bidirectionality guidance).
        .environment(\.layoutDirection, .leftToRight)
        HStack {
            Button(String(format: "%g×", player.speed)) { player.nextSpeed() }
                .font(.headline.monospacedDigit()).frame(width: 64)
                .accessibilityLabel("Playback speed \(String(format: "%g", player.speed))")
            Spacer()
            Button { player.skip(-30) } label: { Image(systemName: "gobackward.30").font(.system(size: 32)) }
                .accessibilityLabel("Back 30 seconds")
            Spacer()
            Button { player.toggle() } label: {
                Image(systemName: player.playing ? "pause.circle.fill" : "play.circle.fill").font(.system(size: 76))
            }
            .accessibilityLabel(player.playing ? "Pause" : "Play")
            .keyboardShortcut(.space, modifiers: [])
            Spacer()
            Button { player.skip(30) } label: { Image(systemName: "goforward.30").font(.system(size: 32)) }
                .accessibilityLabel("Forward 30 seconds")
            Spacer()
            RoutePicker().frame(width: 64, height: 44)
        }
        .buttonStyle(.plain)
        .foregroundStyle(.tint)
        .environment(\.layoutDirection, .leftToRight)
    }
}
