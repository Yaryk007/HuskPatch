// SPDX-License-Identifier: GPL-2.0-or-later
import SwiftUI
import UIKit

/// HuskPatch: how Android apps on the translation layer look and fit (Developer options).
///
/// - **iOS look** (a test): an app's alert dialogs and text toasts are shown as the iPhone's own -- a glass alert or action
///   sheet and a glass capsule -- in frosted glass or Liquid Glass (husk/NativeUI.java decides which dialogs can be; the
///   rest keep Android's look). The taps go back to the app's real buttons.
/// - **Edge-to-edge apps**: every app draws under the status bar and the home indicator, and is told their sizes (insets) to
///   keep its controls clear of them. Apps made for Android 15 and later always are, as on Android.
///
/// The Java runtime reads both as an app starts (HUSK_IOS_UI, HUSK_EDGE_TO_EDGE), so a change applies from the next app.
enum NativeLook {
    static let key = "huskpatch.dev.iosLook"          // "off" | "frosted" | "liquid"
    static let edgeKey = "huskpatch.dev.edgeToEdge"

    enum Style: String, CaseIterable, Identifiable {
        case off, frosted, liquid
        var id: String { rawValue }
        var title: String {
            switch self {
            case .off: "Off (Android)"
            case .frosted: "Frosted Glass"
            case .liquid: "Liquid Glass"
            }
        }
    }
    static var style: Style { Style(rawValue: UserDefaults.standard.string(forKey: key) ?? "off") ?? .off }

    /// Hands the choices to the Java runtime. At launch and whenever one changes.
    static func export() {
        if style == .off { unsetenv("HUSK_IOS_UI") } else { setenv("HUSK_IOS_UI", style.rawValue, 1) }
        if UserDefaults.standard.bool(forKey: edgeKey) { setenv("HUSK_EDGE_TO_EDGE", "1", 1) } else { unsetenv("HUSK_EDGE_TO_EDGE") }
    }

    /// Registers HuskPatch as the translation layer's host for native alerts and toasts. At launch.
    static func install() {
        export()
        husk_nativeui_set_host({ id, style, title, message, buttons, items, checked in
            let s = { (p: UnsafePointer<CChar>?) in p.map { String(cString: $0) } ?? "" }
            let alert = NativeAlert(id: id, sheet: style & 1 != 0, cancelable: style & 2 != 0, title: s(title), message: s(message),
                                    buttons: s(buttons).components(separatedBy: "\n"),
                                    items: s(items).isEmpty ? [] : s(items).components(separatedBy: "\n"), checked: Int(checked))
            Task { @MainActor in NativeLookPresenter.shared.show(alert) }
        }, { id in
            Task { @MainActor in NativeLookPresenter.shared.dismiss(id) }
        }, { text, long in
            let t = text.map { String(cString: $0) } ?? ""
            Task { @MainActor in NativeLookPresenter.shared.toast(t, long: long != 0) }
        })
    }
}

struct NativeAlert: Identifiable {
    let id: Int32
    let sheet, cancelable: Bool
    let title, message: String
    let buttons: [String]       // positive, negative, neutral ("" = none)
    let items: [String]
    let checked: Int
}

/// The windows the alerts and toasts are shown in, over whatever is on screen.
@MainActor final class NativeLookPresenter: ObservableObject {
    static let shared = NativeLookPresenter()
    @Published var alert: NativeAlert?
    @Published var toastText: String?
    private var queue: [NativeAlert] = []
    private var alertWindow: UIWindow?, toastWindow: UIWindow?
    private weak var previousKey: UIWindow?
    private var toastToken = 0

    func show(_ a: NativeAlert) {
        if alert != nil { queue.append(a); return }
        present(a)
    }
    private func present(_ a: NativeAlert) {
        guard let scene = scene() else { husk_nativeui_result(a.id, -1); return }
        if alertWindow == nil {
            previousKey = scene.windows.first { $0.isKeyWindow }
            let w = UIWindow(windowScene: scene)
            w.windowLevel = .alert + 1
            let host = NativeLookHostingController(rootView: NativeAlertOverlay())
            host.view.backgroundColor = .clear
            host.orientations = scene.interfaceOrientation.isLandscape ? .landscape : .portrait
            w.rootViewController = host
            w.backgroundColor = .clear
            w.makeKeyAndVisible()
            alertWindow = w
        }
        withAnimation(.spring(response: 0.32, dampingFraction: 0.86)) { alert = a }
    }

    /// The user chose: 0..2 a button, 100 + i a row, -1 cancel.
    func answer(_ choice: Int) {
        guard let a = alert else { return }
        husk_nativeui_result(a.id, Int32(choice))
        close()
    }
    /// The app closed the dialog itself.
    func dismiss(_ id: Int32) {
        queue.removeAll { $0.id == id }
        if alert?.id == id { close() }
    }
    private func close() {
        withAnimation(.easeOut(duration: 0.18)) { alert = nil }
        if let next = queue.first { queue.removeFirst(); DispatchQueue.main.asyncAfter(deadline: .now() + 0.2) { self.present(next) }; return }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.2) { [weak self] in
            guard let self, self.alert == nil else { return }
            self.alertWindow?.isHidden = true
            self.alertWindow = nil
            self.previousKey?.makeKey()
        }
    }

    func toast(_ text: String, long: Bool) {
        guard let scene = scene() else { return }
        if toastWindow == nil {
            let w = PassthroughWindow(windowScene: scene)
            w.windowLevel = .alert + 2
            let host = NativeLookHostingController(rootView: NativeToastOverlay())
            host.view.backgroundColor = .clear
            host.view.isUserInteractionEnabled = false
            w.rootViewController = host
            w.backgroundColor = .clear
            w.isUserInteractionEnabled = false
            w.isHidden = false
            toastWindow = w
        }
        toastToken += 1
        let token = toastToken
        withAnimation(.spring(response: 0.35, dampingFraction: 0.8)) { toastText = text }
        DispatchQueue.main.asyncAfter(deadline: .now() + (long ? 3.5 : 2.0)) { [weak self] in
            guard let self, self.toastToken == token else { return }
            withAnimation(.easeOut(duration: 0.25)) { self.toastText = nil }
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) {
                guard self.toastToken == token else { return }
                self.toastWindow?.isHidden = true
                self.toastWindow = nil
            }
        }
    }

    private func scene() -> UIWindowScene? {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        return scenes.first(where: { $0.activationState == .foregroundActive }) ?? scenes.first
    }
}

private final class PassthroughWindow: UIWindow {
    override func hitTest(_ point: CGPoint, with event: UIEvent?) -> UIView? { nil }
}

private final class NativeLookHostingController<V: View>: UIHostingController<V> {
    var orientations: UIInterfaceOrientationMask = .all
    override var supportedInterfaceOrientations: UIInterfaceOrientationMask { orientations }
    override var prefersHomeIndicatorAutoHidden: Bool { true }
}

// MARK: - glass

/// Liquid Glass where iOS has it (26), frosted glass otherwise or when chosen.
private struct GlassBackground<S: Shape>: ViewModifier {
    let shape: S
    var interactive = false
    func body(content: Content) -> some View {
        if NativeLook.style == .liquid, #available(iOS 26.0, *) {
            content.glassEffect(interactive ? .regular.interactive() : .regular, in: shape)
        } else {
            content.background(.regularMaterial, in: shape)
                .overlay(shape.stroke(Color.white.opacity(0.18), lineWidth: 0.5))
        }
    }
}
private extension View {
    func glass<S: Shape>(_ shape: S, interactive: Bool = false) -> some View { modifier(GlassBackground(shape: shape, interactive: interactive)) }
}

// MARK: - the alert and the action sheet

private struct NativeAlertOverlay: View {
    @ObservedObject private var p = NativeLookPresenter.shared

    var body: some View {
        ZStack {
            if let a = p.alert {
                Color.black.opacity(0.28)
                    .ignoresSafeArea()
                    .contentShape(Rectangle())
                    .onTapGesture { if a.cancelable && a.sheet { p.answer(-1) } }
                    .transition(.opacity)
                if a.sheet {
                    VStack { Spacer(); NativeActionSheet(alert: a) }
                        .padding(.horizontal, 8)
                        .padding(.bottom, 8)
                        .transition(.move(edge: .bottom))
                } else {
                    NativeAlertCard(alert: a)
                        .transition(.scale(scale: 1.12).combined(with: .opacity))
                }
            }
        }
    }
}

private struct NativeAlertCard: View {
    let alert: NativeAlert
    @ObservedObject private var p = NativeLookPresenter.shared

    /// iOS order: cancel (negative) on the left, the default (positive) on the right; the neutral one above them.
    private var actions: [(index: Int, title: String, role: ButtonRole?)] {
        var out: [(Int, String, ButtonRole?)] = []
        if alert.buttons.count > 2, !alert.buttons[2].isEmpty { out.append((2, alert.buttons[2], nil)) }
        if alert.buttons.count > 1, !alert.buttons[1].isEmpty { out.append((1, alert.buttons[1], .cancel)) }
        if !alert.buttons.isEmpty, !alert.buttons[0].isEmpty { out.append((0, alert.buttons[0], nil)) }
        return out
    }

    var body: some View {
        VStack(spacing: 0) {
            VStack(spacing: 6) {
                if !alert.title.isEmpty {
                    Text(alert.title).font(.headline).multilineTextAlignment(.center)
                }
                if !alert.message.isEmpty {
                    ScrollView { Text(alert.message).font(.footnote).multilineTextAlignment(.center).frame(maxWidth: .infinity) }
                        .frame(maxHeight: 320)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 20)
            if !alert.items.isEmpty {
                Divider()
                ScrollView { rows }.frame(maxHeight: 300).fixedSize(horizontal: false, vertical: true)
            }
            let acts = actions
            if !acts.isEmpty {
                Divider()
                if acts.count == 2 {
                    HStack(spacing: 0) {
                        button(acts[0]); Divider().frame(height: 44); button(acts[1])
                    }
                } else {
                    VStack(spacing: 0) { ForEach(Array(acts.enumerated()), id: \.offset) { i, act in if i > 0 { Divider() }; button(act) } }
                }
            }
        }
        .frame(width: 280)
        .glass(RoundedRectangle(cornerRadius: NativeLook.style == .liquid ? 30 : 14, style: .continuous))
        .shadow(color: .black.opacity(0.18), radius: 24, y: 8)
    }

    private var rows: some View {
        VStack(spacing: 0) {
            ForEach(Array(alert.items.enumerated()), id: \.offset) { i, item in
                if i > 0 { Divider() }
                Button { p.answer(100 + i) } label: {
                    HStack {
                        Text(item).frame(maxWidth: .infinity, alignment: .leading)
                        if i == alert.checked { Image(systemName: "checkmark").fontWeight(.semibold) }
                    }
                    .padding(.horizontal, 18).frame(minHeight: 44).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
            }
        }
    }

    private func button(_ act: (index: Int, title: String, role: ButtonRole?)) -> some View {
        Button(role: act.role) { p.answer(act.index) } label: {
            Text(act.title)
                .fontWeight(act.index == 0 ? .semibold : .regular)
                .frame(maxWidth: .infinity, minHeight: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .foregroundStyle(Color.accentColor)
    }
}

private struct NativeActionSheet: View {
    let alert: NativeAlert
    @ObservedObject private var p = NativeLookPresenter.shared

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: NativeLook.style == .liquid ? 30 : 14, style: .continuous)
        VStack(spacing: 8) {
            VStack(spacing: 0) {
                if !alert.title.isEmpty {
                    Text(alert.title).font(.footnote.weight(.semibold)).foregroundStyle(.secondary)
                        .multilineTextAlignment(.center).padding(14).frame(maxWidth: .infinity)
                    Divider()
                }
                ScrollView {
                    VStack(spacing: 0) {
                        ForEach(Array(alert.items.enumerated()), id: \.offset) { i, item in
                            if i > 0 { Divider() }
                            Button { p.answer(100 + i) } label: {
                                HStack(spacing: 8) {
                                    Text(item).font(.title3).frame(maxWidth: .infinity)
                                    if i == alert.checked { Image(systemName: "checkmark").fontWeight(.semibold) }
                                }
                                .padding(.horizontal, 16).frame(minHeight: 56).contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .foregroundStyle(Color.accentColor)
                        }
                    }
                }
                .frame(maxHeight: 420)
                .fixedSize(horizontal: false, vertical: true)
            }
            .glass(shape)
            if alert.cancelable || alert.buttons.allSatisfy(\.isEmpty) {
                Button { p.answer(alert.buttons.count > 1 && !alert.buttons[1].isEmpty ? 1 : -1) } label: {
                    Text(alert.buttons.count > 1 && !alert.buttons[1].isEmpty ? alert.buttons[1] : "Cancel")
                        .font(.title3.weight(.semibold)).frame(maxWidth: .infinity, minHeight: 56).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .foregroundStyle(Color.accentColor)
                .glass(shape, interactive: true)
            }
        }
        .frame(maxWidth: 500)
    }
}

// MARK: - the toast

private struct NativeToastOverlay: View {
    @ObservedObject private var p = NativeLookPresenter.shared

    var body: some View {
        VStack {
            Spacer()
            if let text = p.toastText {
                Text(text)
                    .font(.subheadline.weight(.medium))
                    .multilineTextAlignment(.center)
                    .lineLimit(4)
                    .padding(.horizontal, 20).padding(.vertical, 12)
                    .glass(Capsule())
                    .shadow(color: .black.opacity(0.15), radius: 12, y: 4)
                    .padding(.horizontal, 32)
                    .padding(.bottom, 64)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}
