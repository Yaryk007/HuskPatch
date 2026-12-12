// SPDX-License-Identifier: GPL-2.0-or-later
import Foundation

/// Match manifest identities, including when the APK has been renamed.
enum AndroidRequirement: String {
    case terminal = "com.termux"
    case wine = "com.winlator"
    case video = "com.novavision.editor"

    var reason: String {
        switch self {
        case .terminal: return "Termux needs a Linux terminal and child processes to run a shell."
        case .wine: return "Winlator runs Wine and Box64 as Linux processes. Graphics support depends on the Android guest."
        case .video: return "Nova Editor can use Android’s media codecs and file picker here. Video export is experimental."
        }
    }

    static func detect(in urls: [URL]) -> Self? {
        for url in urls where url.pathExtension.lowercased() == "apk" {
            if let id = AndroidInstall.packageID(url), let match = Self(rawValue: id) { return match }
        }
        return nil
    }
}

/// Each completed directory is one package installer transaction. A JIT
/// relaunch can change the container path, so persist relative names only.
struct AndroidInstall: Identifiable {
    let id: URL
    let files: [URL]

    private static var root: URL {
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("AndroidInstalls", isDirectory: true)
    }

    static func packageID(_ apk: URL) -> String? {
        guard let manifest = TranslationLayerStore.entry(apk.path, "AndroidManifest.xml", limit: 8 << 20) else { return nil }
        return ApkMetadata.packageName(manifest)
    }

    static func pending() -> [AndroidInstall] {
        let fm = FileManager.default
        let dirs = (try? fm.contentsOfDirectory(at: root, includingPropertiesForKeys: nil)) ?? []
        return dirs.sorted { $0.lastPathComponent < $1.lastPathComponent }.compactMap { dir in
            if dir.lastPathComponent.hasPrefix(".staging-") {
                try? fm.removeItem(at: dir)
                return nil
            }
            guard let files = try? fm.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil),
                  !files.isEmpty, files.allSatisfy({ $0.pathExtension == "apk" }) else { return nil }
            return AndroidInstall(id: dir, files: files.sorted { $0.lastPathComponent < $1.lastPathComponent })
        }
    }

    static func prepare(_ urls: [URL]) throws -> [AndroidInstall] {
        let fm = FileManager.default
        let nonce = UUID().uuidString
        let staging = root.appendingPathComponent(".staging-" + nonce, isDirectory: true)
        try fm.createDirectory(at: staging, withIntermediateDirectories: true)
        defer { try? fm.removeItem(at: staging) }
        var apks: [URL] = []
        for (index, url) in urls.enumerated() {
            let ext = url.pathExtension.lowercased()
            if BundleUnpacker.extensions.contains(ext) {
                let dir = staging.appendingPathComponent("bundle-\(index)")
                try fm.createDirectory(at: dir, withIntermediateDirectories: true)
                let names = try BundleUnpacker.unpack(url, into: dir)
                apks += names.filter { $0.lowercased().hasSuffix(".apk") }.map { dir.appendingPathComponent($0) }
            } else if ext == "apk" {
                apks.append(url)
            }
        }
        guard !apks.isEmpty else {
            throw BundleUnpacker.Failure.unsupported("Choose an APK or split bundle. Expansion files need the translation layer.")
        }

        var groups: [String: [URL]] = [:]
        for apk in apks {
            guard let package = packageID(apk) else {
                throw BundleUnpacker.Failure.unsupported("Could not read the package name in \(apk.lastPathComponent).")
            }
            groups[package, default: []].append(apk)
        }
        var batches: [AndroidInstall] = []
        let prefix = "\(Date().timeIntervalSince1970)-\(nonce)"
        do {
            for (index, package) in groups.keys.sorted().enumerated() {
                let scratch = staging.appendingPathComponent("package-\(index)")
                try fm.createDirectory(at: scratch, withIntermediateDirectories: true)
                let dest = root.appendingPathComponent("\(prefix)-\(index)")
                var files: [URL] = []
                for (part, source) in (groups[package] ?? []).enumerated() {
                    let name = "\(part)-" + source.deletingPathExtension().lastPathComponent + ".apk"
                    // All sources are already local. Clone on APFS, so a
                    // queued install cannot modify the library's original.
                    try fm.copyItem(at: source, to: scratch.appendingPathComponent(name))
                    files.append(dest.appendingPathComponent(name))
                }
                try fm.moveItem(at: scratch, to: dest)
                batches.append(AndroidInstall(id: dest, files: files))
            }
            return batches
        } catch {
            for batch in batches { try? fm.removeItem(at: batch.id) }
            throw error
        }
    }
}
