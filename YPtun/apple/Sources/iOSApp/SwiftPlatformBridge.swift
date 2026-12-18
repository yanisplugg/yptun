import Foundation
import SwiftUI
import SharedUI
import UniformTypeIdentifiers
import UIKit
import WebKit

final class SwiftPlatformBridge: NSObject, @preconcurrency IosPlatformBridge, UIDocumentPickerDelegate {
    weak var presenter: UIViewController?

    private enum DocumentAction {
        case importConfig(IosTextCallback)
        case exportLogs(IosMessageCallback, URL)
    }

    private var documentAction: DocumentAction?

    func readClipboard() -> String? {
        UIPasteboard.general.string
    }

    func writeClipboard(text: String) {
        DispatchQueue.main.async {
            UIPasteboard.general.string = text
        }
    }

    func pickConfigText(callback: IosTextCallback) {
        DispatchQueue.main.async {
            self.documentAction = .importConfig(callback)
            let picker = UIDocumentPickerViewController(
                forOpeningContentTypes: [.plainText, .json, .data],
                asCopy: true
            )
            picker.delegate = self
            self.present(picker)
        }
    }

    func shareText(title: String, text: String) {
        DispatchQueue.main.async {
            let controller = UIActivityViewController(activityItems: [text], applicationActivities: nil)
            controller.title = title
            self.present(controller)
        }
    }

    func saveLogs(defaultName: String, content: String, callback: IosMessageCallback) {
        DispatchQueue.main.async {
            do {
                let url = try self.writeTemporaryFile(defaultName: defaultName, content: content)
                self.documentAction = .exportLogs(callback, url)
                let picker = UIDocumentPickerViewController(forExporting: [url], asCopy: true)
                picker.delegate = self
                self.present(picker)
            } catch {
                callback.onError(message: error.localizedDescription)
            }
        }
    }

    func shareLogs(defaultName: String, content: String, callback: IosMessageCallback) {
        DispatchQueue.main.async {
            do {
                let url = try self.writeTemporaryFile(defaultName: defaultName, content: content)
                let controller = UIActivityViewController(activityItems: [url], applicationActivities: nil)
                controller.completionWithItemsHandler = { _, completed, _, error in
                    if let error {
                        callback.onError(message: error.localizedDescription)
                    } else if completed {
                        callback.onSuccess(message: "Logs shared")
                    } else {
                        callback.onError(message: "Log sharing cancelled")
                    }
                }
                self.present(controller)
            } catch {
                callback.onError(message: error.localizedDescription)
            }
        }
    }

    func showMessage(message: String) {
        DispatchQueue.main.async {
            guard let presenter = self.topPresenter() else { return }
            let alert = UIAlertController(title: nil, message: message, preferredStyle: .alert)
            alert.addAction(UIAlertAction(title: "OK", style: .default))
            presenter.present(alert, animated: true)
        }
    }

    func readTunnelStats() -> String {
        var ifaddr: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifaddr) == 0, let first = ifaddr else { return "0,0" }
        defer { freeifaddrs(ifaddr) }

        var totalIn: UInt64 = 0
        var totalOut: UInt64 = 0

        var cursor: UnsafeMutablePointer<ifaddrs>? = first
        while let current = cursor {
            let name = String(cString: current.pointee.ifa_name)
            if name.hasPrefix("utun"), let data = current.pointee.ifa_data {
                let networkData = data.assumingMemoryBound(to: if_data.self)
                totalIn += UInt64(networkData.pointee.ifi_ibytes)
                totalOut += UInt64(networkData.pointee.ifi_obytes)
            }
            cursor = current.pointee.ifa_next
        }
        return "\(totalIn),\(totalOut)"
    }

    func loginVkSession(callback: IosTextCallback) {
        DispatchQueue.main.async {
            guard let presenter = self.topPresenter() else {
                callback.onError(message: "Unable to open login window")
                return
            }
            let vc = VkSessionLoginViewController { cookieHeader in
                if let cookieHeader, !cookieHeader.isEmpty {
                    callback.onSuccess(text: cookieHeader)
                } else {
                    callback.onError(message: "Login cancelled")
                }
            }
            let nav = UINavigationController(rootViewController: vc)
            nav.modalPresentationStyle = .pageSheet
            presenter.present(nav, animated: true)
        }
    }

    func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
        guard let action = documentAction else { return }
        documentAction = nil

        switch action {
        case .importConfig(let callback):
            guard let url = urls.first else {
                callback.onError(message: "No file selected")
                return
            }
            let didAccess = url.startAccessingSecurityScopedResource()
            defer {
                if didAccess {
                    url.stopAccessingSecurityScopedResource()
                }
            }
            do {
                callback.onSuccess(text: try String(contentsOf: url, encoding: .utf8))
            } catch {
                callback.onError(message: error.localizedDescription)
            }

        case .exportLogs(let callback, let tempUrl):
            callback.onSuccess(message: "Logs saved")
            try? FileManager.default.removeItem(at: tempUrl)
        }
    }

    func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) {
        guard let action = documentAction else { return }
        documentAction = nil

        switch action {
        case .importConfig(let callback):
            callback.onError(message: "File import cancelled")
        case .exportLogs(let callback, let tempUrl):
            callback.onError(message: "Log export cancelled")
            try? FileManager.default.removeItem(at: tempUrl)
        }
    }

    private func present(_ controller: UIViewController) {
        guard let presenter = topPresenter() else { return }
        if let popover = controller.popoverPresentationController {
            popover.sourceView = presenter.view
            popover.sourceRect = CGRect(
                x: presenter.view.bounds.midX,
                y: presenter.view.bounds.midY,
                width: 1,
                height: 1
            )
            popover.permittedArrowDirections = []
        }
        presenter.present(controller, animated: true)
    }

    private func topPresenter() -> UIViewController? {
        var top = presenter ?? UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .flatMap(\.windows)
            .first { $0.isKeyWindow }?
            .rootViewController

        while let presented = top?.presentedViewController {
            top = presented
        }

        return top
    }

    private func writeTemporaryFile(defaultName: String, content: String) throws -> URL {
        let sanitized = (defaultName.isEmpty ? "olcbox-logs.txt" : defaultName)
            .replacingOccurrences(of: "/", with: "_")
        let url = FileManager.default.temporaryDirectory
            .appendingPathComponent("\(UUID().uuidString)-\(sanitized)")
        try content.write(to: url, atomically: true, encoding: .utf8)
        return url
    }
}

@MainActor
private final class VkSessionLoginViewController: UIViewController, WKNavigationDelegate {
    private static let allowedCookieDomains = [
        "vk.ru", "vk.com", "login.vk.ru", "login.vk.com", "id.vk.ru", "id.vk.com"
    ]

    private let onFinish: (String?) -> Void
    private var webView: WKWebView!
    private var pollTimer: Timer?
    private var finished = false

    init(onFinish: @escaping (String?) -> Void) {
        self.onFinish = onFinish
        super.init(nibName: nil, bundle: nil)
    }

    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .systemBackground
        title = "id.vk.ru"
        navigationItem.leftBarButtonItem = UIBarButtonItem(
            title: "Закрыть",
            style: .plain,
            target: self,
            action: #selector(cancelTapped)
        )
        navigationItem.rightBarButtonItem = UIBarButtonItem(
            title: "Готово",
            style: .done,
            target: self,
            action: #selector(doneTapped)
        )

        let config = WKWebViewConfiguration()
        config.websiteDataStore = .nonPersistent()
        let wv = WKWebView(frame: .zero, configuration: config)
        wv.translatesAutoresizingMaskIntoConstraints = false
        wv.navigationDelegate = self
        view.addSubview(wv)
        NSLayoutConstraint.activate([
            wv.topAnchor.constraint(equalTo: view.safeAreaLayoutGuide.topAnchor),
            wv.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            wv.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            wv.bottomAnchor.constraint(equalTo: view.bottomAnchor),
        ])
        self.webView = wv

        if let url = URL(string: "https://id.vk.ru") {
            wv.load(URLRequest(url: url))
        }

        pollTimer = Timer.scheduledTimer(withTimeInterval: 1.0, repeats: true) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.checkCookies(manual: false)
            }
        }
    }

    override func viewDidDisappear(_ animated: Bool) {
        super.viewDidDisappear(animated)
        pollTimer?.invalidate()
        pollTimer = nil
        if isBeingDismissed || navigationController?.isBeingDismissed == true {
            complete(with: nil)
        }
    }

    @objc private func cancelTapped() {
        complete(with: nil)
    }

    @objc private func doneTapped() {
        checkCookies(manual: true)
    }

    func webView(
        _ webView: WKWebView,
        decidePolicyFor navigationAction: WKNavigationAction,
        decisionHandler: @escaping (WKNavigationActionPolicy) -> Void
    ) {
        if let url = navigationAction.request.url {
            if let host = url.host, !host.isEmpty {
                title = host
            }
            let scheme = (url.scheme ?? "").lowercased()
            if !scheme.isEmpty && scheme != "http" && scheme != "https" && scheme != "about" && scheme != "blob" && scheme != "data" {
                decisionHandler(.cancel)
                return
            }
        }
        decisionHandler(.allow)
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        if let host = webView.url?.host, !host.isEmpty {
            title = host
        }
        checkCookies(manual: false)
    }

    private func checkCookies(manual: Bool) {
        guard !finished, let store = webView?.configuration.websiteDataStore.httpCookieStore else { return }
        store.getAllCookies { [weak self] cookies in
            let pairs = cookies.compactMap { cookie -> (String, String)? in
                let domain = cookie.domain.trimmingCharacters(in: CharacterSet(charactersIn: ".")).lowercased()
                let matches = Self.allowedCookieDomains.contains { allowed in
                    domain == allowed || domain.hasSuffix("." + allowed)
                }
                guard matches, !cookie.name.isEmpty, !cookie.value.isEmpty, cookie.value != "deleted" else {
                    return nil
                }
                return (cookie.name, cookie.value)
            }
            Task { @MainActor [weak self] in
                self?.handleExtractedCookies(pairs, manual: manual)
            }
        }
    }

    private func handleExtractedCookies(_ pairs: [(String, String)], manual: Bool) {
        guard !finished else { return }
        var merged: [String: String] = [:]
        for (k, v) in pairs {
            merged[k] = v
        }
        if let sid = merged["remixsid"], !sid.isEmpty, sid != "deleted" {
            let header = merged.map { "\($0.key)=\($0.value)" }.sorted().joined(separator: "; ")
            complete(with: header)
        } else if manual {
            let alert = UIAlertController(
                title: nil,
                message: "Вход ещё не завершён. Завершите авторизацию в VK, после чего окно закроется автоматически.",
                preferredStyle: .alert
            )
            alert.addAction(UIAlertAction(title: "OK", style: .default))
            present(alert, animated: true)
        }
    }

    private func complete(with cookieHeader: String?) {
        guard !finished else { return }
        finished = true
        pollTimer?.invalidate()
        pollTimer = nil
        let cb = onFinish
        dismiss(animated: true) {
            cb(cookieHeader)
        }
    }
}
