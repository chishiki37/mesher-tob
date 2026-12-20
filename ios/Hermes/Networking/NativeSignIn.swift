import Foundation
import AuthenticationServices
import CryptoKit
import Network
import UIKit

struct AuthTokens: Codable, Equatable {
    var accessToken: String
    var refreshToken: String?
    var expiresAt: Double?
    var provider: String?

    var isExpiringSoon: Bool {
        guard let e = expiresAt, e > 0 else { return false }
        return Date().timeIntervalSince1970 > e - 120
    }

    init(accessToken: String, refreshToken: String? = nil, expiresAt: Double? = nil, provider: String? = nil) {
        self.accessToken = accessToken
        self.refreshToken = refreshToken
        self.expiresAt = expiresAt
        self.provider = provider
    }

    init?(json: JSONValue) {
        guard let at = json["access_token"]?.string, !at.isEmpty else { return nil }
        accessToken = at
        refreshToken = json["refresh_token"]?.string
        expiresAt = json["expires_at"]?.double
        provider = json["provider"]?.string
    }
}

enum SignInError: LocalizedError {
    case cancelled, badResponse(String), listener(String)
    var errorDescription: String? {
        switch self {
        case .cancelled: return "Sign-in was cancelled."
        case .badResponse(let m): return m
        case .listener(let m): return "Couldn't start sign-in: \(m)"
        }
    }
}

/// RFC 8252 native-app sign-in against the gateway's Webapp, the flow Hermes
/// Desktop uses (`hermes_cli/dashboard_auth/routes.py`):
///
/// 1. Listen on `http://127.0.0.1:<port>/callback` (loopback only; the gateway refuses other redirects).
/// 2. Open `/auth/native/authorize?code_challenge=…&redirect_uri=…&state=…` in a system browser
///    sheet. The person signs in with their Nous account or the Webapp password.
/// 3. The gateway redirects to the loopback with `code` + `state`.
/// 4. `POST /auth/native/token {code, code_verifier}` returns bearer + refresh tokens.
@MainActor
final class NativeSignIn: NSObject, ASWebAuthenticationPresentationContextProviding {
    private var authSession: ASWebAuthenticationSession?
    private var listener: NWListener?

    func signIn(baseURL: URL) async throws -> AuthTokens {
        let verifier = Self.randomURLSafe(48)
        let challenge = Data(SHA256.hash(data: Data(verifier.utf8))).base64URL
        let state = Self.randomURLSafe(24)

        let (port, codeStream) = try await startLoopbackListener(expectedState: state)
        defer { listener?.cancel(); listener = nil }
        let redirect = "http://127.0.0.1:\(port)/callback"

        var comps = URLComponents(url: baseURL.appendingPathComponent("auth/native/authorize"),
                                  resolvingAgainstBaseURL: false)!
        comps.queryItems = [
            .init(name: "code_challenge", value: challenge),
            .init(name: "code_challenge_method", value: "S256"),
            .init(name: "redirect_uri", value: redirect),
            .init(name: "state", value: state),
        ]
        guard let authorizeURL = comps.url else { throw SignInError.badResponse("Invalid server address") }

        let code: String = try await withTaskCancellationHandler {
            try await withThrowingTaskGroup(of: String.self) { group in
                group.addTask {
                    for await result in codeStream {
                        switch result {
                        case .success(let c): return c
                        case .failure(let e): throw e
                        }
                    }
                    throw SignInError.cancelled
                }
                group.addTask { @MainActor in
                    try await self.presentBrowser(url: authorizeURL)
                    // The sheet only "completes" on cancel: the loopback, not a custom
                    // scheme, receives the code. Give the listener a moment to win.
                    try await Task.sleep(for: .seconds(2))
                    throw SignInError.cancelled
                }
                let c = try await group.next()!
                group.cancelAll()
                return c
            }
        } onCancel: {
            Task { @MainActor in self.authSession?.cancel() }
        }
        authSession?.cancel()
        authSession = nil

        return try await Self.exchange(baseURL: baseURL, path: "auth/native/token",
                                       body: ["code": code, "code_verifier": verifier])
    }

    static func refresh(baseURL: URL, tokens: AuthTokens) async throws -> AuthTokens {
        guard let rt = tokens.refreshToken, !rt.isEmpty else { throw SignInError.badResponse("No refresh token") }
        var t = try await exchange(baseURL: baseURL, path: "auth/native/refresh",
                                   body: ["refresh_token": rt, "provider": tokens.provider ?? ""])
        if t.refreshToken == nil { t.refreshToken = rt }
        return t
    }

    private static func exchange(baseURL: URL, path: String, body: [String: String]) async throws -> AuthTokens {
        var req = URLRequest(url: baseURL.appendingPathComponent(path))
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = try JSONSerialization.data(withJSONObject: body)
        let (data, resp) = try await URLSession.shared.data(for: req)
        let json = (try? JSONDecoder().decode(JSONValue.self, from: data)) ?? .null
        guard let http = resp as? HTTPURLResponse, (200..<300).contains(http.statusCode),
              let tokens = AuthTokens(json: json) else {
            throw SignInError.badResponse(json["detail"]?.string ?? json["error"]?.string ?? "Sign-in failed.")
        }
        return tokens
    }

    // MARK: Browser sheet

    private func presentBrowser(url: URL) async throws {
        try await withCheckedThrowingContinuation { (cont: CheckedContinuation<Void, Error>) in
            let session = ASWebAuthenticationSession(url: url, callbackURLScheme: "hermes-ios-signin") { _, error in
                if let e = error as? ASWebAuthenticationSessionError, e.code == .canceledLogin {
                    cont.resume(throwing: SignInError.cancelled)
                } else if let error {
                    cont.resume(throwing: error)
                } else {
                    cont.resume()
                }
            }
            session.presentationContextProvider = self
            session.prefersEphemeralWebBrowserSession = false
            authSession = session
            if !session.start() { cont.resume(throwing: SignInError.listener("the browser sheet didn't open")) }
        }
    }

    nonisolated func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor {
        MainActor.assumeIsolated {
            UIApplication.shared.connectedScenes
                .compactMap { $0 as? UIWindowScene }
                .flatMap(\.windows)
                .first { $0.isKeyWindow } ?? ASPresentationAnchor()
        }
    }

    // MARK: Loopback listener

    private func startLoopbackListener(expectedState: String)
        async throws -> (UInt16, AsyncStream<Result<String, Error>>) {
        let params = NWParameters.tcp
        // Binding to 127.0.0.1 already limits this listener to the device's own loopback.
        // Don't also set `acceptLocalOnly`: it relies on NECP, which fails inside the iOS
        // Simulator (`SO_NECP_LISTENUUID failed`), so the gateway's redirect to the
        // callback is dropped there and sign-in never completes.
        params.requiredLocalEndpoint = .hostPort(host: "127.0.0.1", port: .any)
        let l: NWListener
        do { l = try NWListener(using: params) } catch { throw SignInError.listener(error.localizedDescription) }
        listener = l

        let (stream, sink) = AsyncStream<Result<String, Error>>.makeStream()

        l.newConnectionHandler = { conn in
            conn.start(queue: .global())
            conn.receive(minimumIncompleteLength: 1, maximumLength: 16 * 1024) { data, _, _, _ in
                let request = data.flatMap { String(data: $0, encoding: .utf8) } ?? ""
                let firstLine = request.split(separator: "\r\n").first.map(String.init) ?? ""
                let target = firstLine.split(separator: " ").dropFirst().first.map(String.init) ?? ""
                let items = URLComponents(string: "http://127.0.0.1\(target)")?.queryItems ?? []
                let code = items.first { $0.name == "code" }?.value
                let state = items.first { $0.name == "state" }?.value
                let ok = code != nil && state == expectedState

                let html = ok
                    ? "<html><body style='font-family:-apple-system;background:#000;color:#eee;text-align:center;padding-top:30vh'><h2>Signed in to Hermes</h2><p>You can return to the app.</p></body></html>"
                    : "<html><body>Sign-in failed. Return to the app and try again.</body></html>"
                let response = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: \(html.utf8.count)\r\nConnection: close\r\n\r\n\(html)"
                conn.send(content: Data(response.utf8), completion: .contentProcessed { _ in conn.cancel() })

                if target.hasPrefix("/callback") {
                    if ok, let code { sink.yield(.success(code)) }
                    else { sink.yield(.failure(SignInError.badResponse("The sign-in response didn't match. Try again."))) }
                    sink.finish()
                }
            }
        }

        let port: UInt16 = try await withCheckedThrowingContinuation { cont in
            let once = ResumeOnce()
            l.stateUpdateHandler = { state in
                switch state {
                case .ready:
                    guard once.claim() else { return }
                    cont.resume(returning: l.port?.rawValue ?? 0)
                case .failed(let e):
                    guard once.claim() else { return }
                    cont.resume(throwing: SignInError.listener(e.localizedDescription))
                default: break
                }
            }
            l.start(queue: .global())
        }
        return (port, stream)
    }

    private static func randomURLSafe(_ bytes: Int) -> String {
        var b = [UInt8](repeating: 0, count: bytes)
        _ = SecRandomCopyBytes(kSecRandomDefault, bytes, &b)
        return Data(b).base64URL
    }
}

/// A thread-safe "first caller wins" flag for resuming a continuation once.
private final class ResumeOnce: @unchecked Sendable {
    private let lock = NSLock()
    private var done = false
    func claim() -> Bool {
        lock.lock(); defer { lock.unlock() }
        if done { return false }
        done = true
        return true
    }
}

extension Data {
    var base64URL: String {
        base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }
}
