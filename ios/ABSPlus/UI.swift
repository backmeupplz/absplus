import AVKit
import SwiftUI

/// Covers from the server (resized to 400px webp), cached in memory and on disk.
@MainActor enum Covers {
    private static let cache = NSCache<NSString, UIImage>()
    private static var missing = Set<String>() // no cover on the server (this run only)
    private static var loading: [String: Task<UIImage?, Never>] = [:]
    // Never read or migrate legacy covers/<id>: those bytes have no proven owner.
    private static func directory(_ session: Abs) -> URL {
        URL.cachesDirectory.appending(path: "account-covers/" + session.mediaScope)
    }
    private static func key(_ id: String, _ session: Abs) -> String { session.mediaScope + "/" + id }

    static func mem(_ id: String, session: Abs = app) -> UIImage? {
        guard session.me != nil else { return nil }
        return cache.object(forKey: key(id, session) as NSString)
    }

    static func clear() {
        loading.values.forEach { $0.cancel() }; loading = [:]
        cache.removeAllObjects(); missing = []
        // Cleanup is not the isolation boundary: every read/write uses account ownership.
        try? FileManager.default.removeItem(at: directory(app))
    }

    static func get(_ id: String, session app: Abs = app) async -> UIImage? {
        let epoch = app.mediaEpoch
        let key = key(id, app), dir = directory(app)
        guard !Task.isCancelled, app.me != nil else { return nil }
        if id.isEmpty || missing.contains(key) { return nil }
        if let i = mem(id, session: app) { return i }
        if let t = loading[key] { let img = await t.value; return epoch == app.mediaEpoch && !Task.isCancelled ? img : nil }
        let t = Task { () -> UIImage? in
            defer { if epoch == app.mediaEpoch { loading[key] = nil } }
            let f = dir.appending(path: id.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? "invalid")
            var data = try? Data(contentsOf: f)
            if data == nil {
                do {
                    data = try await app.api("GET", "/api/items/\(id)/cover?width=400&format=webp")
                    try app.checkSession(epoch)
                    try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
                    try? data?.write(to: f)
                } catch let e as HttpErr where e.code == 404 {
                    if epoch == app.mediaEpoch { missing.insert(key) }
                } catch { return nil }
            }
            guard let data, let img = await UIImage(data: data)?.byPreparingForDisplay(), epoch == app.mediaEpoch, !Task.isCancelled else { return nil }
            cache.setObject(img, forKey: key as NSString)
            return img
        }
        loading[key] = t
        let img = await t.value
        return epoch == app.mediaEpoch && !Task.isCancelled ? img : nil
    }
}

/// Rounded cover; height = width * ratio.
struct Cover: View {
    let id: String
    var ratio: CGFloat = 1
    var radius: CGFloat = 8
    @State private var img: UIImage?

    var body: some View {
        Rectangle().fill(.fill.tertiary)
            .aspectRatio(1 / ratio, contentMode: .fit)
            .overlay {
                if let img { Image(uiImage: img).resizable().scaledToFill() }
                else { Image(systemName: "book.closed").font(.title3).foregroundStyle(.tertiary) }
            }
            .clipShape(.rect(cornerRadius: radius))
            .task(id: id) {
                img = Covers.mem(id)
                if img == nil {
                    let image = await Covers.get(id)
                    guard !Task.isCancelled else { return }
                    img = image
                }
            }
    }
}

/// Cover at its natural aspect ratio, for the item page.
struct BigCover: View {
    let id: String
    @State private var img: UIImage?

    var body: some View {
        Group {
            if let img { Image(uiImage: img).resizable().scaledToFit().clipShape(.rect(cornerRadius: 16)) }
            else { RoundedRectangle(cornerRadius: 16).fill(.fill.tertiary).aspectRatio(1, contentMode: .fit) }
        }
        .frame(maxHeight: 300)
        .shadow(color: .black.opacity(0.25), radius: 16, y: 8)
        .task(id: id) {
            img = Covers.mem(id)
            let image = await Covers.get(id)
            guard !Task.isCancelled else { return }
            img = image
        }
    }
}

struct Tile: View {
    let card: Card
    var ratio: CGFloat = 1

    var body: some View {
        let p = app.pct(card.key) ?? 0
        VStack(alignment: .leading, spacing: 4) {
            Cover(id: card.id, ratio: ratio)
                .overlay(alignment: .topTrailing) {
                    if app.downloaded(card) {
                        Image(systemName: "arrow.down.circle.fill")
                            .symbolRenderingMode(.palette).foregroundStyle(.white, .tint)
                            .font(.system(size: 18)).padding(4)
                            .accessibilityLabel("Downloaded")
                    }
                }
            ProgressView(value: min(p, 1)).opacity(p > 0 ? 1 : 0)
            Text(card.title.isEmpty ? String(localized: "Loading title…", comment: "Placeholder while a favorite's title is fetched from the server") : card.title).font(.footnote.weight(.semibold)).lineLimit(2)
            Text(card.sub).font(.caption).foregroundStyle(.secondary).lineLimit(1)
        }
        .contentShape(.rect)
    }
}

/// Put it in a ScrollView with `.contentMargins(16, for: .scrollContent)`, not inner padding:
/// on iOS 26 an edge-swipe back to a scrolled grid left padded content 16pt to the left.
struct CardGrid: View {
    let cards: [Card]
    var ratio: CGFloat = 1
    @Environment(\.horizontalSizeClass) private var size

    var body: some View {
        // Regular width (iPhone Duo inner display, iPad) gets bigger covers, not just more of the phone's tiles.
        LazyVGrid(columns: [GridItem(.adaptive(minimum: size == .regular ? 140 : 104), spacing: size == .regular ? 20 : 12, alignment: .top)], spacing: 16) {
            ForEach(cards, id: \.key) { c in
                NavigationLink(value: Route.item(c.id)) { Tile(card: c, ratio: ratio) }.buttonStyle(.plain)
            }
        }
        .scrollTargetLayout()
    }
}

struct Row<A: View>: View {
    let card: Card
    let meta: String
    @ViewBuilder var action: A

    var body: some View {
        HStack(spacing: 14) {
            Cover(id: card.id).frame(width: 56, height: 56)
            VStack(alignment: .leading, spacing: 2) {
                Text(card.title).font(.subheadline.weight(.semibold)).lineLimit(2)
                Text(meta).font(.caption).foregroundStyle(.secondary).lineLimit(1)
            }
            Spacer(minLength: 0)
            action
        }
    }
}

extension Row where A == EmptyView {
    init(card: Card, meta: String) { self.init(card: card, meta: meta) { EmptyView() } }
}

struct PlayButton: View {
    let busy: Bool
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            if busy { ProgressView() } else { Image(systemName: "play.fill") }
        }
        .disabled(busy)
        .buttonStyle(.bordered).buttonBorderShape(.circle)
        .accessibilityLabel("Play")
    }
}

/// done -> remove, downloading -> cancel (a ring shows how far it got), otherwise -> download what's missing
struct DlButton: View {
    let n: Now
    @State private var ask = false

    var body: some View {
        let _ = app.dlv
        let done = n.tracks.allSatisfy { app.done(n.item, $0) }
        let failed = app.downloadError(n) != nil
        let busy = !done && app.queued(n) && !failed
        Button {
            if done || busy { ask = true } else {
                app.toast = String(localized: "Downloading…", comment: "Toast after tapping the download button")
                Task { await app.download(n) }
            }
        } label: {
            if busy { DlRing(n: n) }
            else { Image(systemName: done ? "checkmark.circle.fill" : "arrow.down.circle") }
        }
        .accessibilityLabel(done ? "Remove download" : busy ? "Cancel download" : failed ? "Retry download" : "Download")
        .confirmationDialog(busy ? "Cancel downloading “\(n.title)”?" : "Remove the download of “\(n.title)”?", isPresented: $ask, titleVisibility: .visible) {
            Button(busy ? "Cancel download" : "Remove download", role: .destructive) { app.remove(n) }
        }
    }
}

/// download progress around a stop square; a spinner until bytes arrive
struct DlRing: View {
    let n: Now

    var body: some View {
        let (have, total) = app.dlBytes(n)
        ZStack {
            if have > 0 && total > 0 {
                Circle().stroke(.tint.opacity(0.25), lineWidth: 2.5)
                Circle().trim(from: 0, to: Double(have) / Double(total))
                    .stroke(.tint, style: StrokeStyle(lineWidth: 2.5, lineCap: .round))
                    .rotationEffect(.degrees(-90))
                    .animation(.linear(duration: 0.5), value: have)
            } else {
                ProgressView()
            }
            Image(systemName: "stop.fill").font(.system(size: 7, weight: .black))
        }
        .frame(width: 20, height: 20)
    }
}

/// "45% · 47 MB of 105 MB", or "Waiting" until the first bytes arrive
@MainActor func dlStatus(_ n: Now) -> String {
    if let error = app.downloadError(n) { return error }
    if app.downloadWaiting(n) { return String(localized: "Waiting to retry…", comment: "Download status: a failed file will be retried automatically") }
    let (have, total) = app.dlBytes(n)
    return have > 0 && total > 0 ? String(localized: "\(Int(Double(have) / Double(total) * 100))% · \(bytes(have)) of \(bytes(total))", comment: "Download status; %1$lld = percent done, %2$@ = bytes received, %3$@ = total size (e.g. 45% · 47 MB of 105 MB)") : String(localized: "Waiting", comment: "Download status: queued, no bytes received yet")
}

/// The title downloading now, above the player; tapping it opens Downloads.
struct DlBar: View {
    @Environment(Nav.self) private var nav

    var body: some View {
        if let n = app.dlq.first {
            let (have, total) = app.dlBytes(n)
            let more = app.dlq.count - 1
            Button { nav.open(.downloads) } label: {
                HStack(spacing: 10) {
                    Cover(id: n.item, radius: 6).frame(width: 32, height: 32)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(n.title).font(.subheadline.weight(.semibold)).lineLimit(1)
                        Text(dlStatus(n) + (more > 0 ? " · " + String(localized: "\(more) more", comment: "Download bar: number of other titles still queued; %lld = count") : "")).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                        ProgressView(value: total > 0 ? min(1, Double(have) / Double(total)) : 0)
                    }
                    Image(systemName: "arrow.down.circle").foregroundStyle(.secondary)
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 9)
                .contentShape(.rect)
                .glassEffect(.regular.interactive(), in: .rect(cornerRadius: 22))
                .frame(maxWidth: 560) // wider than any phone in compact width
            }
            .buttonStyle(.plain)
            .padding(.horizontal, 16)
            .padding(.bottom, 4)
            .accessibilityIdentifier("dlbar")
        }
    }
}

struct RoutePicker: UIViewRepresentable {
    func makeUIView(context: Context) -> AVRoutePickerView { AVRoutePickerView() }
    func updateUIView(_ v: AVRoutePickerView, context: Context) {}
}

enum Route: Hashable {
    case item(String), shelf(String, [Card], CGFloat), settings, downloads
}

/// a tab's navigation path, so any screen in it can push another
@Observable final class Nav {
    var path = NavigationPath()
    func open(_ r: Route) { path.append(r) }
}

/// A tab's navigation stack.
struct Stack<Root: View>: View {
    @ViewBuilder var root: Root
    @State private var nav = Nav()

    var body: some View {
        NavigationStack(path: $nav.path) {
            root.navigationDestination(for: Route.self) { r in
                switch r {
                case .item(let id): ItemView(id: id)
                case .shelf(let name, let cards, let ratio): ShelfView(name: name, cards: cards, ratio: ratio)
                case .settings: SettingsView()
                case .downloads: DownloadsView()
                }
            }
        }
        .safeAreaInset(edge: .bottom) { DlBar() }
        .environment(nav)
    }
}

/// Keep the full series roster for the lifetime of this route. Download and
/// connectivity changes refresh membership, not the navigation/scroll context.
struct ShelfView: View {
    let name: String
    let cards: [Card]
    let ratio: CGFloat
    @State private var visibleTitle: String?

    var body: some View {
        ScrollView { CardGrid(cards: avail(cards), ratio: ratio) }
            .contentMargins(16, for: .scrollContent)
            // Use native stable targets without pinning to .top: keep the intra-row offset.
            .scrollPosition(id: $visibleTitle)
            .navigationTitle(name)
    }
}

/// Insets a scrolling screen so its content stays at most `width` wide in a wider window (iPhone Duo inner display,
/// iPad) while it still scrolls edge to edge. Compact phones are narrower than any width used here, so this adds
/// nothing there. It is always applied (only the amount changes), so a size class change keeps the view's identity.
struct Readable: ViewModifier {
    let width: CGFloat
    @State private var inset: CGFloat = 0

    func body(content: Content) -> some View {
        content
            .safeAreaPadding(.horizontal, inset)
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { inset = max(0, ($0 - width) / 2) }
    }
}

extension View {
    func readable(_ width: CGFloat = 680) -> some View { modifier(Readable(width: width)) }

    /// Reports how wide this view is inside the safe area, so not counting the column beside an iPhone Duo's status
    /// pill. Regular width alone does not mean room: a narrow window can be regular too.
    func onSafeWidthChange(_ action: @escaping (CGFloat) -> Void) -> some View {
        onGeometryChange(for: CGFloat.self) { $0.size.width - $0.safeAreaInsets.leading - $0.safeAreaInsets.trailing } action: { action($0) }
    }

    /// Feedback and Settings, on every tab's main screen.
    func settingsButton() -> some View {
        toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button { Feedback.send() } label: { Image(systemName: "bubble.left") }.accessibilityLabel("Feedback")
            }
            ToolbarItem(placement: .topBarTrailing) {
                NavigationLink(value: Route.settings) { Image(systemName: "gearshape") }.accessibilityLabel("Settings")
            }
        }
    }
}

extension Binding {
    /// true while an optional is set; setting false clears it
    func some<T>() -> Binding<Bool> where Value == T? {
        Binding<Bool>(get: { wrappedValue != nil }, set: { if !$0 { wrappedValue = nil } })
    }
}

/// offline: only what's playable without the server
@MainActor func avail(_ cards: [Card]) -> [Card] { app.offline ? cards.filter { app.downloaded($0) } : cards }

/// library cover shape; ABS coverAspectRatio: 1 = square, 0 = book (1.6)
@MainActor func ratio(_ lib: String) -> CGFloat {
    let r = UserDefaults.standard.double(forKey: "ratio:\(lib)")
    return r > 0 ? r : 1
}

func bytes(_ b: Int64) -> String { ByteCountFormatter.string(fromByteCount: b, countStyle: .file) }

func plain(_ html: String) -> String {
    guard !html.isEmpty, let data = html.data(using: .utf8),
          let a = try? NSAttributedString(data: data, options: [.documentType: NSAttributedString.DocumentType.html, .characterEncoding: String.Encoding.utf8.rawValue], documentAttributes: nil)
    else { return html }
    return a.string.trimmingCharacters(in: .whitespacesAndNewlines)
}

/// *Send feedback*: the mail app with the email written, worded as on Android. Only the app, the system, the device
/// model and the language go in, never the server, the account or anything from a library. With no mail app (a
/// simulator, Mail deleted), the address and details go on the clipboard and a toast says so.
@MainActor enum Feedback {
    static let address = "absplus@borodutch.com"

    static func mail(platform: String, version: String, build: String, os: String, device: String, language: String) -> (url: URL, text: String) {
        let subject = "ABS+ feedback (\(platform) \(version))"
        let details = "App: ABS+ \(platform) \(version) (\(build))\nSystem: \(os)\nDevice: \(device)\nLanguage: \(language)\n"
        let body = "\n\n--\n" + details // two empty lines to write in
        // what Android's Uri.encode leaves as is, so both write the same link
        let keep = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_.~!'()*")
        func enc(_ s: String) -> String { s.addingPercentEncoding(withAllowedCharacters: keep)! }
        let url = URL(string: "mailto:\(address)?subject=\(enc(subject))&body=\(enc(body.replacingOccurrences(of: "\n", with: "\r\n")))")!
        return (url, "To: \(address)\nSubject: \(subject)\n\n\(details)")
    }

    static func send() {
        let info = Bundle.main.infoDictionary
        let d = UIDevice.current
        let m = mail(platform: d.userInterfaceIdiom == .pad ? "iPad" : "iPhone", version: info?["CFBundleShortVersionString"] as? String ?? "",
                     build: info?["CFBundleVersion"] as? String ?? "", os: "\(d.systemName) \(d.systemVersion)", device: model,
                     language: Locale.preferredLanguages.first ?? "")
        UIApplication.shared.open(m.url) { ok in
            guard !ok else { return }
            UIPasteboard.general.string = m.text
            app.toast = String(localized: "No mail app opened, so the address and details are copied.")
        }
    }

    /// The hardware model (iPhone17,1), never the name the person gave the device.
    private static var model: String {
        if let sim = ProcessInfo.processInfo.environment["SIMULATOR_MODEL_IDENTIFIER"] { return sim }
        var u = utsname()
        uname(&u)
        return withUnsafeBytes(of: &u.machine) { String(decoding: $0.prefix { $0 != 0 }, as: UTF8.self) }
    }
}
