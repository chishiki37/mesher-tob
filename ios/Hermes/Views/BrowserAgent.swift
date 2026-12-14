import Foundation
import SwiftUI
import WebKit

// MARK: - Protocol

/// One step Hermes asks the in-app browser to take, from a ```phone-browser block at the end of its reply.
struct BrowserAction {
    let name: String
    let args: [String: Any]

    func string(_ key: String) -> String? { args[key] as? String }
    func int(_ key: String) -> Int? {
        if let n = args[key] as? NSNumber { return n.intValue }
        return (args[key] as? String).flatMap { Int($0.trimmingCharacters(in: CharacterSet(charactersIn: "# "))) }
    }
}

/// The chat-level browser protocol. Hermes learns it from a note the app adds to the first message it sends
/// in a chat (hidden from the transcript here); the app runs the block's actions and posts the results back
/// as a hidden message, which starts Hermes's next step. No gateway change.
enum BrowserProtocol {
    static let fence = "phone-browser"
    static let resultPrefix = "[phone-browser result]"
    static let maxActionsPerLoop = 25
    static let maxActionsPerBlock = 8
    private static let open = "<phone-browser-protocol>"
    private static let close = "</phone-browser-protocol>"

    static let preamble = """


    \(open)
    (Added by the Hermes iOS app, not typed by the user.) This app has an in-app browser on the user's iPhone that you can drive. When the user asks you to open, read, browse or use a website, use it instead of your own browser or web tools: write one short sentence saying what you'll do, then end your reply with one block:
    ```phone-browser
    {"actions":[{"action":"open_url","url":"https://news.ycombinator.com"},{"action":"get_page"}]}
    ```
    Actions: open_url {url} · get_page {start?} (url, title, visible text, numbered elements) · click {id or selector} · type {id or selector, text} · submit {id?} · scroll {dy? or to: "top"/"bottom"} · back · forward · wait {ms}. Use element ids from the latest get_page and call get_page again after the page changes. Up to \(maxActionsPerBlock) actions per block. The app runs them and answers with a message starting "\(resultPrefix)" that holds JSON results; then send another block, or answer normally when you're done. Never type passwords: ask the user to type them in the browser. The user sees every action and can stop you.
    \(close)
    """

    /// The text with the app's protocol note removed (for showing a sent message).
    static func strip(_ text: String) -> String {
        guard let a = text.range(of: open) else { return text }
        let end = text.range(of: close, range: a.upperBound..<text.endIndex)?.upperBound ?? text.endIndex
        var t = text
        t.removeSubrange(a.lowerBound..<end)
        return t.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// The actions in the last browser block of a reply, if any.
    static func actions(in reply: String) -> [BrowserAction]? {
        guard let re = try? NSRegularExpression(pattern: "```" + fence + "[ \\t]*\\n([\\s\\S]*?)```"),
              let m = re.matches(in: reply, range: NSRange(reply.startIndex..., in: reply)).last,
              let r = Range(m.range(at: 1), in: reply) else { return nil }
        let list = parse(String(reply[r]))
        return list.isEmpty ? nil : list
    }

    static func parse(_ json: String) -> [BrowserAction] {
        guard let data = json.data(using: .utf8), let any = try? JSONSerialization.jsonObject(with: data) else { return [] }
        let raw: [Any]
        if let d = any as? [String: Any] { raw = (d["actions"] as? [Any]) ?? [d] } else { raw = (any as? [Any]) ?? [] }
        return raw.compactMap { item in
            guard let d = item as? [String: Any], let name = (d["action"] as? String)?.lowercased() else { return nil }
            return BrowserAction(name: name, args: d)
        }
    }

    /// One line for the chat log and the action strip.
    static func describe(_ a: BrowserAction) -> String {
        let target = a.int("id").map { "#\($0)" } ?? a.string("selector") ?? ""
        switch a.name {
        case "open_url", "open":
            let raw = a.string("url") ?? ""
            return "Open " + (BrowserLogic.url(for: raw)?.host() ?? raw)
        case "get_page", "read": return "Read the page"
        case "click": return "Click \(target)"
        case "type":
            let t = a.string("text") ?? ""
            return "Type “\(t.count > 30 ? String(t.prefix(30)) + "…" : t)” \(target.isEmpty ? "" : "into \(target)")"
        case "submit": return "Submit"
        case "scroll": return a.string("to").map { "Scroll to \($0)" } ?? ((a.int("dy") ?? 1) < 0 ? "Scroll up" : "Scroll down")
        case "back": return "Back"
        case "forward": return "Forward"
        case "wait": return "Wait"
        default: return a.name
        }
    }

    static func resultText(_ results: [[String: Any]], url: URL?, title: String) -> String {
        let payload: [String: Any] = ["results": results, "page": ["url": url?.absoluteString ?? "", "title": title]]
        let data = (try? JSONSerialization.data(withJSONObject: payload, options: [.withoutEscapingSlashes])) ?? Data()
        var json = String(decoding: data, as: UTF8.self)
        if json.count > 16_000 { json = String(json.prefix(16_000)) + " …(truncated)" }
        return resultPrefix + "\n" + json
    }
}

// MARK: - Agent

/// A chat's browser and Hermes's control of it: the switch (per chat, off by default), the ask cards,
/// the action strip, and the step budget for one run of browser turns.
@MainActor @Observable
final class BrowserAgent {
    enum Ask: Equatable { case permission, limit }

    let model = BrowserModel()
    var enabled: Bool {
        didSet {
            UserDefaults.standard.set(enabled, forKey: defaultsKey)
            if !enabled { stopRun() }
        }
    }
    var showing = false
    var detent: PresentationDetent = .large
    var ask: Ask?
    var strip: String?
    private(set) var running = false
    /// Posts the results as a hidden message (Hermes's next step).
    @ObservationIgnored var onResult: ((String) -> Void)?
    @ObservationIgnored private let defaultsKey: String
    @ObservationIgnored private var waiting: [BrowserAction] = []
    @ObservationIgnored private var used = 0
    @ObservationIgnored private var run: Task<Void, Never>?

    init(chatID: String) {
        defaultsKey = "browserControl." + chatID
        enabled = UserDefaults.standard.bool(forKey: defaultsKey)
    }

    /// You opened a link or a blank browser in this chat.
    func open(_ url: URL?) {
        if let url { model.load(url) }
        detent = .large
        showing = true
    }

    /// A finished reply asked for browser actions.
    func handle(_ actions: [BrowserAction]) {
        guard !actions.isEmpty else { return }
        waiting = actions
        if !enabled { ask = .permission; Haptics.warning(); return }
        if used + min(actions.count, BrowserProtocol.maxActionsPerBlock) > BrowserProtocol.maxActionsPerLoop {
            ask = .limit; Haptics.warning(); return
        }
        start()
    }

    func allow() {
        if ask == .permission { enabled = true } else { used = 0 }
        ask = nil
        handle(waiting)
    }

    func dismissAsk() {
        ask = nil
        waiting = []
    }

    /// You sent a message or pressed Stop: drop whatever Hermes was doing in the browser.
    func userTookOver() {
        used = 0
        dismissAsk()
        stopRun()
    }

    private func stopRun() {
        run?.cancel()
        run = nil
        running = false
        strip = nil
    }

    private func start() {
        let actions = Array(waiting.prefix(BrowserProtocol.maxActionsPerBlock))
        waiting = []
        running = true
        if !showing { detent = .medium; showing = true }
        run = Task { [weak self] in
            guard let self else { return }
            var results: [[String: Any]] = []
            for a in actions {
                if Task.isCancelled { return }
                self.strip = BrowserProtocol.describe(a)
                var r = await self.model.perform(a)
                r["action"] = a.name
                results.append(r)
                self.used += 1
            }
            if Task.isCancelled { return }
            self.running = false
            self.run = nil
            self.onResult?(BrowserProtocol.resultText(results, url: self.model.webView.url, title: self.model.webView.title ?? ""))
            try? await Task.sleep(for: .seconds(2))
            if !self.running { self.strip = nil }
        }
    }
}

// MARK: - Actions

extension BrowserModel {
    /// Runs one action in the page. Scripts run in the app's own content world (the page can't see or
    /// tamper with them); they never read cookies, storage or password / card / one-time-code values.
    func perform(_ a: BrowserAction) async -> [String: Any] {
        switch a.name {
        case "open_url", "open":
            guard let raw = a.string("url"), let url = BrowserLogic.url(for: raw), BrowserLogic.isWeb(url) else {
                return ["ok": false, "error": "open_url needs an http(s) url."]
            }
            load(url)
            await settle()
            return page()
        case "get_page", "read":
            return await script(BrowserScripts.getPage, ["start": a.int("start") ?? 0, "maxText": 6000, "maxElements": 80])
        case "click":
            let r = await script(BrowserScripts.click, target(a))
            await settle()
            return r.merging(page()) { old, _ in old }
        case "type":
            return await script(BrowserScripts.type, target(a).merging(["text": a.string("text") ?? ""]) { $1 })
        case "submit":
            let r = await script(BrowserScripts.submit, target(a))
            await settle()
            return r.merging(page()) { old, _ in old }
        case "scroll":
            return await script(BrowserScripts.scroll, ["dy": orNull(a.int("dy") ?? a.int("amount")), "to": orNull(a.string("to"))])
        case "back", "forward":
            let back = a.name == "back"
            guard back ? webView.canGoBack : webView.canGoForward else { return ["ok": false, "error": "Nothing to go \(a.name) to."] }
            if back { webView.goBack() } else { webView.goForward() }
            await settle()
            return page()
        case "wait":
            try? await Task.sleep(for: .milliseconds(min(max(a.int("ms") ?? 1000, 0), 10_000)))
            await settle()
            return page()
        default:
            return ["ok": false, "error": "Unknown action \(a.name)."]
        }
    }

    private func page() -> [String: Any] {
        ["ok": true, "url": webView.url?.absoluteString ?? "", "title": webView.title ?? ""]
    }

    private func target(_ a: BrowserAction) -> [String: Any] {
        ["id": orNull(a.int("id")), "selector": orNull(a.string("selector"))]
    }

    private func orNull(_ v: Any?) -> Any { v ?? NSNull() }

    /// Lets a navigation start, then waits (up to 15 s) for it to finish.
    private func settle() async {
        try? await Task.sleep(for: .milliseconds(400))
        let start = Date()
        while webView.isLoading, Date().timeIntervalSince(start) < 15 {
            try? await Task.sleep(for: .milliseconds(200))
        }
    }

    private func script(_ body: String, _ args: [String: Any]) async -> [String: Any] {
        do {
            let value = try await webView.callAsyncJavaScript(BrowserScripts.helpers + body, arguments: args, in: nil, contentWorld: .defaultClient)
            if let s = value as? String, let d = s.data(using: .utf8),
               let obj = try? JSONSerialization.jsonObject(with: d) as? [String: Any] { return obj }
            return ["ok": true]
        } catch {
            return ["ok": false, "error": error.localizedDescription]
        }
    }
}

/// Function bodies for callAsyncJavaScript (arguments arrive as local names).
private enum BrowserScripts {
    static let helpers = """
    const find = () => {
      if (typeof id !== 'undefined' && id !== null) return document.querySelector('[data-hb-id="' + String(id) + '"]');
      if (typeof selector !== 'undefined' && selector) return document.querySelector(selector);
      return null;
    };
    const isSecret = (el) => {
      const t = (el.getAttribute('type') || '').toLowerCase(), ac = (el.getAttribute('autocomplete') || '').toLowerCase();
      return t === 'password' || ac.includes('password') || ac.startsWith('cc-') || ac === 'one-time-code';
    };
    const labelOf = (el) => {
      const tag = el.tagName.toLowerCase(), t = (el.getAttribute('type') || '').toLowerCase();
      const field = tag === 'input' || tag === 'textarea' || tag === 'select';
      let s = el.getAttribute('aria-label') || (field ? '' : el.innerText) || el.getAttribute('placeholder') || el.getAttribute('title') || el.getAttribute('alt') || '';
      if (!s && tag === 'input' && ['submit', 'button', 'reset'].includes(t)) s = el.value || '';
      if (!s && el.labels && el.labels.length) s = el.labels[0].innerText;
      if (!s) s = el.getAttribute('name') || '';
      return String(s).replace(/\\s+/g, ' ').trim().slice(0, 80);
    };
    const out = (o) => JSON.stringify(o);

    """

    static let getPage = """
    document.querySelectorAll('[data-hb-id]').forEach(e => e.removeAttribute('data-hb-id'));
    const sel = 'a[href],button,input,select,textarea,summary,[role="button"],[role="link"],[role="tab"],[role="menuitem"],[role="checkbox"],[role="radio"],[role="switch"],[role="option"],[role="combobox"],[role="textbox"],[contenteditable="true"],[contenteditable=""]';
    const items = [];
    let n = 0;
    for (const el of document.querySelectorAll(sel)) {
      if (n >= maxElements) break;
      const t = (el.getAttribute('type') || '').toLowerCase();
      if (t === 'hidden' || el.disabled) continue;
      const r = el.getBoundingClientRect();
      if (r.width < 2 || r.height < 2) continue;
      const cs = getComputedStyle(el);
      if (cs.visibility === 'hidden' || cs.display === 'none') continue;
      n += 1;
      el.setAttribute('data-hb-id', String(n));
      const tag = el.tagName.toLowerCase();
      const item = { id: n, tag: tag, label: labelOf(el) };
      const role = el.getAttribute('role');
      if (role) item.role = role;
      if (t) item.type = t;
      if (tag === 'a' && el.href) item.href = el.href.slice(0, 150);
      if (isSecret(el)) item.secret = true;
      else if ((tag === 'input' && !['submit', 'button', 'reset', 'checkbox', 'radio', 'file', 'image'].includes(t)) || tag === 'textarea') { if (el.value) item.value = String(el.value).slice(0, 80); }
      else if (tag === 'select' && el.selectedIndex >= 0) item.value = el.options[el.selectedIndex].text.slice(0, 80);
      if (t === 'checkbox' || t === 'radio') item.checked = !!el.checked;
      if (r.bottom < 0 || r.top > innerHeight) item.offscreen = true;
      items.push(item);
    }
    const full = (document.body ? document.body.innerText : '').replace(/[ \\t]+\\n/g, '\\n').replace(/\\n{3,}/g, '\\n\\n').trim();
    const s = Math.max(0, start || 0);
    return out({ ok: true, url: location.href, title: document.title, text: full.slice(s, s + maxText), text_start: s,
                 text_total: full.length, elements: items, scroll_y: Math.round(scrollY), page_height: document.documentElement.scrollHeight });
    """

    static let click = """
    const el = find();
    if (!el) return out({ ok: false, error: 'Element not found. Call get_page again for fresh ids.' });
    el.scrollIntoView({ block: 'center', inline: 'center' });
    if (el.focus) el.focus({ preventScroll: true });
    el.click();
    return out({ ok: true, clicked: labelOf(el) });
    """

    static let type = """
    const el = find() || document.activeElement;
    if (!el || el === document.body) return out({ ok: false, error: 'Element not found. Call get_page again for fresh ids.' });
    const t = (el.getAttribute('type') || '').toLowerCase();
    if (t === 'password' || (el.getAttribute('autocomplete') || '').toLowerCase().includes('password'))
      return out({ ok: false, error: 'Refused: this is a password field. Ask the user to type it in the browser themselves.' });
    el.scrollIntoView({ block: 'center' });
    if (el.focus) el.focus({ preventScroll: true });
    if (el.isContentEditable) el.textContent = text;
    else if ('value' in el) el.value = text;
    else return out({ ok: false, error: 'Not a text field.' });
    el.dispatchEvent(new Event('input', { bubbles: true }));
    el.dispatchEvent(new Event('change', { bubbles: true }));
    return out({ ok: true, typed_into: labelOf(el) });
    """

    static let submit = """
    const el = find() || document.activeElement;
    const form = el ? (el.tagName === 'FORM' ? el : (el.form || (el.closest && el.closest('form')))) : null;
    if (form) { if (form.requestSubmit) form.requestSubmit(); else form.submit(); return out({ ok: true }); }
    if (el && el !== document.body) {
      for (const k of ['keydown', 'keypress', 'keyup']) el.dispatchEvent(new KeyboardEvent(k, { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
      return out({ ok: true, note: 'No form found; pressed Enter on the element.' });
    }
    return out({ ok: false, error: 'Nothing to submit.' });
    """

    static let scroll = """
    if (to === 'top') window.scrollTo(0, 0);
    else if (to === 'bottom') window.scrollTo(0, document.documentElement.scrollHeight);
    else window.scrollBy(0, dy === null ? Math.round(innerHeight * 0.8) : dy);
    return out({ ok: true, scroll_y: Math.round(scrollY), page_height: document.documentElement.scrollHeight, viewport: innerHeight });
    """
}

// MARK: - Views

/// A browser block in a reply, shown as compact log lines instead of JSON.
struct BrowserActionLog: View {
    let json: String

    var body: some View {
        let actions = BrowserProtocol.parse(json)
        VStack(alignment: .leading, spacing: 4) {
            if actions.isEmpty {
                Label("Browser", systemImage: "safari")
            } else {
                ForEach(Array(actions.enumerated()), id: \.offset) { _, a in
                    Label(BrowserProtocol.describe(a), systemImage: "safari")
                }
            }
        }
        .font(.caption)
        .foregroundStyle(Theme.textSecondary)
        .lineLimit(1)
    }
}

/// Above the composer: Hermes asked for the browser while control is off, or used up a run's steps.
struct BrowserAskCard: View {
    let ask: BrowserAgent.Ask
    let onAllow: () -> Void
    let onDismiss: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Label(ask == .permission ? "Allow Hermes to control the browser?" : "Hermes took \(BrowserProtocol.maxActionsPerLoop) browser steps",
                  systemImage: "safari")
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(Theme.textPrimary)
            Text(ask == .permission
                 ? "It can open pages, read them, and click, type and scroll in this chat's browser. It never sees passwords or cookies. Turn it off any time in the browser."
                 : "Paused so you can check what it's doing.")
                .font(.footnote)
                .foregroundStyle(Theme.textSecondary)
            HStack(spacing: 8) {
                Button("Not now", action: onDismiss)
                    .font(.subheadline.weight(.medium))
                    .padding(.horizontal, 14).padding(.vertical, 9)
                    .background(Theme.surfaceRaised, in: Capsule())
                    .foregroundStyle(Theme.textPrimary)
                Spacer(minLength: 0)
                Button(ask == .permission ? "Allow" : "Continue", action: onAllow)
                    .font(.subheadline.weight(.semibold))
                    .padding(.horizontal, 16).padding(.vertical, 9)
                    .background(Theme.textPrimary, in: Capsule())
                    .foregroundStyle(Theme.onPrimary)
            }
        }
        .padding(16)
        .background(Theme.surface, in: RoundedRectangle(cornerRadius: 22, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 22, style: .continuous).stroke(Theme.strokeStrong))
    }
}
