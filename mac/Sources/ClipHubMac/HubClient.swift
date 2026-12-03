import CryptoKit
import Foundation

struct Clip: Decodable {
    let id: Int64
    let text: String
    let deviceId: String
    let deviceName: String
    let ts: Int64
}

enum SyncMode: String, CaseIterable {
    case sync, sendOnly, receiveOnly, paused

    var label: String {
        switch self {
        case .sync: return "Sync both ways"
        case .sendOnly: return "Send only"
        case .receiveOnly: return "Receive only"
        case .paused: return "Paused"
        }
    }
    var canSend: Bool { self == .sync || self == .sendOnly }
    var canReceive: Bool { self == .sync || self == .receiveOnly }
}

/// Settings and the device token, kept in a private folder (0700) under Application Support.
/// CLIPHUB_HOME overrides the folder, which keeps test runs apart from real use.
final class Config {
    struct Stored: Codable {
        var hub: String?
        var token: String?
        var deviceId: String?
        var mode: String?
    }

    private let file: URL
    private(set) var stored = Stored()

    init() {
        let dir: URL
        if let custom = ProcessInfo.processInfo.environment["CLIPHUB_HOME"] {
            dir = URL(fileURLWithPath: custom)
        } else {
            dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
                .appendingPathComponent("ClipHub")
        }
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true,
                                                 attributes: [.posixPermissions: 0o700])
        file = dir.appendingPathComponent("config.json")
        if let data = try? Data(contentsOf: file), let s = try? JSONDecoder().decode(Stored.self, from: data) {
            stored = s
        }
    }

    var hub: String? { get { stored.hub } set { stored.hub = newValue; save() } }
    var token: String? { stored.token }
    var deviceId: String? { stored.deviceId }
    var mode: SyncMode {
        get { SyncMode(rawValue: stored.mode ?? "") ?? .sync }
        set { stored.mode = newValue.rawValue; save() }
    }
    var isPaired: Bool { stored.token != nil && stored.hub != nil }

    func setPairing(hub: String, token: String, deviceId: String) {
        stored.hub = hub
        stored.token = token
        stored.deviceId = deviceId
        save()
    }

    func unpair() {
        stored.token = nil
        stored.deviceId = nil
        save()
    }

    private func save() {
        guard let data = try? JSONEncoder().encode(stored) else { return }
        try? data.write(to: file, options: .atomic)
        try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: file.path)
    }
}

enum HubError: LocalizedError {
    case badAddress, http(Int, String), network(String)
    var errorDescription: String? {
        switch self {
        case .badAddress: return "Hub address should look like 192.168.1.20:8765"
        case .http(_, let msg): return msg
        case .network(let msg): return msg
        }
    }
}

/// Plain HTTP calls to the hub. Completions run on the main queue.
enum HubAPI {
    static func baseURL(_ hub: String) -> URL? {
        let s = hub.contains("://") ? hub : "http://\(hub)"
        return URL(string: s)
    }

    static func pair(hub: String, code: String, name: String, done: @escaping (Result<(String, String), Error>) -> Void) {
        guard let base = baseURL(hub) else { return done(.failure(HubError.badAddress)) }
        var req = URLRequest(url: base.appendingPathComponent("pair"))
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = try? JSONSerialization.data(withJSONObject: ["code": code, "name": name])
        send(req) { result in
            done(result.flatMap { data in
                guard let o = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
                      let token = o["token"] as? String, let id = o["deviceId"] as? String
                else { return .failure(HubError.network("Unexpected reply from hub")) }
                return .success((token, id))
            })
        }
    }

    static func postClip(hub: String, token: String, text: String, done: @escaping (Result<Void, Error>) -> Void) {
        guard let base = baseURL(hub) else { return done(.failure(HubError.badAddress)) }
        var req = URLRequest(url: base.appendingPathComponent("clip"))
        req.httpMethod = "POST"
        req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        req.setValue("text/plain; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.httpBody = Data(text.utf8)
        send(req) { done($0.map { _ in () }) }
    }

    static func recent(hub: String, token: String, limit: Int, done: @escaping (Result<[Clip], Error>) -> Void) {
        guard let base = baseURL(hub),
              var comps = URLComponents(url: base.appendingPathComponent("clips"), resolvingAgainstBaseURL: false)
        else { return done(.failure(HubError.badAddress)) }
        comps.queryItems = [URLQueryItem(name: "limit", value: String(limit))]
        var req = URLRequest(url: comps.url!)
        req.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        send(req) { result in
            done(result.flatMap { data in
                struct Wrapper: Decodable { let clips: [Clip] }
                guard let w = try? JSONDecoder().decode(Wrapper.self, from: data) else {
                    return .failure(HubError.network("Unexpected reply from hub"))
                }
                return .success(w.clips)
            })
        }
    }

    /// Asks a candidate hub for HMAC(sha256(token), nonce). The token itself is never sent.
    static func verify(hub: String, deviceId: String, token: String, done: @escaping (Bool) -> Void) {
        guard let base = baseURL(hub) else { return done(false) }
        let nonce = (0..<16).map { _ in String(format: "%02x", UInt8.random(in: 0...255)) }.joined()
        var req = URLRequest(url: base.appendingPathComponent("verify"))
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = try? JSONSerialization.data(withJSONObject: ["deviceId": deviceId, "nonce": nonce])
        let tokenHash = hex(SHA256.hash(data: Data(token.utf8)))
        let key = SymmetricKey(data: Data(tokenHash.utf8))
        let expected = hex(HMAC<SHA256>.authenticationCode(for: Data(nonce.utf8), using: key))
        send(req) { result in
            guard case .success(let data) = result,
                  let o = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
                  let proof = o["proof"] as? String
            else { return done(false) }
            done(proof == expected)
        }
    }

    private static func hex<S: Sequence>(_ bytes: S) -> String where S.Element == UInt8 {
        bytes.map { String(format: "%02x", $0) }.joined()
    }

    private static func send(_ req: URLRequest, done: @escaping (Result<Data, Error>) -> Void) {
        var req = req
        req.timeoutInterval = 8
        URLSession.shared.dataTask(with: req) { data, resp, err in
            let result: Result<Data, Error>
            if let err = err {
                result = .failure(HubError.network(err.localizedDescription))
            } else if let http = resp as? HTTPURLResponse, !(200..<300).contains(http.statusCode) {
                let msg = data.flatMap { String(data: $0, encoding: .utf8) } ?? "HTTP \(http.statusCode)"
                result = .failure(HubError.http(http.statusCode, msg))
            } else {
                result = .success(data ?? Data())
            }
            DispatchQueue.main.async { done(result) }
        }.resume()
    }
}

/// WebSocket that receives clips as they arrive, reconnecting with backoff.
final class LiveSocket: NSObject {
    var onClip: ((Clip) -> Void)?
    var onCleared: (() -> Void)?
    var onState: ((Bool) -> Void)?
    var onRepeatedFailure: (() -> Void)?

    private var task: URLSessionWebSocketTask?
    private var hub = ""
    private var token = ""
    private var failures = 0
    private var stopped = true
    private var pingTimer: Timer?
    private var generation = 0

    func connect(hub: String, token: String) {
        self.hub = hub
        self.token = token
        stopped = false
        open()
    }

    func stop() {
        stopped = true
        generation += 1
        pingTimer?.invalidate()
        task?.cancel(with: .goingAway, reason: nil)
        task = nil
        onState?(false)
    }

    private func open() {
        guard !stopped, let base = HubAPI.baseURL(hub),
              var comps = URLComponents(url: base.appendingPathComponent("ws"), resolvingAgainstBaseURL: false)
        else { return }
        comps.scheme = base.scheme == "https" ? "wss" : "ws"
        comps.queryItems = [URLQueryItem(name: "token", value: token)]
        generation += 1
        let gen = generation
        task?.cancel(with: .goingAway, reason: nil)
        let t = URLSession.shared.webSocketTask(with: comps.url!)
        task = t
        t.resume()
        receive(t, gen)
        pingTimer?.invalidate()
        pingTimer = Timer.scheduledTimer(withTimeInterval: 25, repeats: true) { [weak self] _ in
            t.sendPing { err in if err != nil { DispatchQueue.main.async { self?.failed(gen) } } }
        }
    }

    private func receive(_ t: URLSessionWebSocketTask, _ gen: Int) {
        t.receive { [weak self] result in
            DispatchQueue.main.async {
                guard let self = self, gen == self.generation else { return }
                switch result {
                case .success(let msg):
                    self.failures = 0
                    self.onState?(true)
                    if case .string(let s) = msg { self.handle(s) }
                    self.receive(t, gen)
                case .failure:
                    self.failed(gen)
                }
            }
        }
    }

    private func handle(_ s: String) {
        guard let data = s.data(using: .utf8),
              let o = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let type = o["type"] as? String else { return }
        if type == "cleared" { onCleared?(); return }
        if type == "clip", let c = o["clip"], let cd = try? JSONSerialization.data(withJSONObject: c),
           let clip = try? JSONDecoder().decode(Clip.self, from: cd) {
            onClip?(clip)
        }
    }

    private func failed(_ gen: Int) {
        guard gen == generation, !stopped else { return }
        generation += 1
        pingTimer?.invalidate()
        onState?(false)
        failures += 1
        if failures % 3 == 0 { onRepeatedFailure?() }
        let delay = min(30.0, pow(2.0, Double(min(failures, 5))))
        DispatchQueue.main.asyncAfter(deadline: .now() + delay) { [weak self] in self?.open() }
    }

    /// Reconnect now, for example after wake from sleep or a new hub address.
    func reconnect(hub: String? = nil) {
        if let hub = hub { self.hub = hub }
        guard !stopped else { return }
        failures = 0
        open()
    }
}

/// Finds the hub over Bonjour (_cliphub._tcp) and reports "ip:port".
final class HubFinder: NSObject, NetServiceBrowserDelegate, NetServiceDelegate {
    private let browser = NetServiceBrowser()
    private var services: [NetService] = []
    private var done: ((String) -> Void)?

    func find(_ done: @escaping (String) -> Void) {
        self.done = done
        browser.stop()
        services.removeAll()
        browser.delegate = self
        browser.searchForServices(ofType: "_cliphub._tcp.", inDomain: "local.")
        DispatchQueue.main.asyncAfter(deadline: .now() + 10) { [weak self] in self?.browser.stop() }
    }

    func netServiceBrowser(_ browser: NetServiceBrowser, didFind service: NetService, moreComing: Bool) {
        services.append(service)
        service.delegate = self
        service.resolve(withTimeout: 5)
    }

    func netServiceDidResolveAddress(_ sender: NetService) {
        guard let addrs = sender.addresses else { return }
        for data in addrs {
            let ip: String? = data.withUnsafeBytes { raw in
                guard let sa = raw.baseAddress?.assumingMemoryBound(to: sockaddr.self),
                      sa.pointee.sa_family == sa_family_t(AF_INET) else { return nil }
                var sin = raw.load(as: sockaddr_in.self)
                var buf = [CChar](repeating: 0, count: Int(INET_ADDRSTRLEN))
                inet_ntop(AF_INET, &sin.sin_addr, &buf, socklen_t(INET_ADDRSTRLEN))
                return String(cString: buf)
            }
            if let ip = ip {
                browser.stop()
                done?("\(ip):\(sender.port)")
                done = nil
                return
            }
        }
    }
}
