import Foundation

enum Focus: String, CaseIterable, Codable {
    case full = "full_silhouette", bodice = "bodice_neckline", sleeves = "sleeves_armscye", skirt = "skirt_hemline"
    var label: String {
        switch self {
        case .full: return "Full silhouette"
        case .bodice: return "Bodice and neckline"
        case .sleeves: return "Sleeves and armholes"
        case .skirt: return "Skirt and hem"
        }
    }
}

struct Sample: Decodable, Identifiable {
    let slug, title, caption, imageUrl: String
    let defaultFocusRegion: Focus
    var id: String { slug }
}

struct Filters: Codable, Equatable {
    var substrate: String?
    var userBustIn: Double?
    var userHipIn: Double?
    var formats: [String] = []
    var skills: [String] = []
    mutating func clear(_ facet: String) {
        switch facet {
        case "substrate": substrate = nil
        case "userBustIn": userBustIn = nil
        case "userHipIn": userHipIn = nil
        case "formats": formats = []
        case "skills": skills = []
        default: break
        }
    }
}

struct PatternCard: Decodable, Identifiable {
    struct Chip: Decodable { let label: String }
    let patternId, viewId, viewLabel, matchedSizeBandId, title, makerName, designerSizeLabel: String
    let coverImageUrl, currency, substrateType, skillLevel: String
    let flatFrontImageUrl, flatBackImageUrl: String?
    let priceCents: Int?
    let formats: [String]
    let bustRangeIn, hipRangeIn: [Double?]
    let matchedChips, diffChips: [Chip]
    var id: String { patternId }
}

struct SearchResult: Decodable {
    struct Hint: Decodable { let facet, label: String }
    let querySessionId, queryStatus: String
    let warnings: [String]
    var results: [PatternCard]
    var relaxationHints: [Hint]
}

struct ServiceFailure: Decodable, LocalizedError {
    let code, message: String
    var availableFocusRegions: [String]?
    var retryAfter: TimeInterval?
    var errorDescription: String? { message }
}

enum Source {
    case sample(String), link(String), photo(Data, cropped: Bool)
}

struct SearchAPI {
    let fixture: Bool
    let origin: URL?
    var bundle: Bundle = .main
    var session: URLSession = SearchAPI.transientSession
    static let transientSession = URLSession(configuration: .ephemeral)
    private var decoder: JSONDecoder { JSONDecoder() }

    static func configured(bundle: Bundle = .main) -> SearchAPI {
        let config = bundle.object(forInfoDictionaryKey: "SeamLensMode") as? String
        let raw = bundle.object(forInfoDictionaryKey: "SeamLensOrigin") as? String ?? ""
        return SearchAPI(fixture: config == "Fixture", origin: validatedOrigin(raw, staging: config == "Staging"))
    }

    static func validatedOrigin(_ raw: String, staging: Bool) -> URL? {
        guard let parts = URLComponents(string: raw), let host = parts.host, !host.isEmpty,
              parts.user == nil, parts.password == nil, parts.query == nil, parts.fragment == nil,
              parts.path.isEmpty || parts.path == "/" else { return nil }
        let loopback = ["localhost", "127.0.0.1", "[::1]", "::1"].contains(host)
        guard parts.scheme == "https" || (staging && loopback && parts.scheme == "http") else { return nil }
        return parts.url
    }

    static func directImageLink(_ input: String) -> String? {
        let text = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let parts = URLComponents(string: text), parts.scheme?.lowercased() == "https",
              let host = parts.host, !host.isEmpty, parts.user == nil, parts.password == nil,
              parts.url != nil else { return nil }
        return text
    }

    func load<T: Decodable>(_ name: String) throws -> T {
        guard let url = bundle.url(forResource: name, withExtension: "json") else {
            throw ServiceFailure(code: "FIXTURE", message: "The demo resource is missing.")
        }
        return try decoder.decode(T.self, from: Data(contentsOf: url))
    }

    func assetURL(_ path: String) -> URL? {
        if fixture {
            let file = (path as NSString).lastPathComponent
            return Bundle.main.url(forResource: (file as NSString).deletingPathExtension,
                                   withExtension: (file as NSString).pathExtension)
        }
        guard let url = URL(string: path, relativeTo: origin)?.absoluteURL,
              url.scheme == "https" || (origin?.scheme == "http" && url.host == origin?.host && url.scheme == "http") else { return nil }
        return url
    }

    func makerURL(_ card: PatternCard, session: String, focus: Focus, rank: Int) -> URL? {
        guard let origin else { return nil }
        var link = URLComponents(url: origin.appendingPathComponent("go").appendingPathComponent(card.patternId),
                                 resolvingAgainstBaseURL: false)
        link?.queryItems = ["band": card.matchedSizeBandId, "v": card.viewId, "q": session,
                            "region": focus.rawValue, "pos": String(rank)].map { .init(name: $0.key, value: $0.value) }
        return link?.url
    }

    private func request<T: Decodable>(_ path: String, body: Data? = nil, type: String? = nil) async throws -> T {
        guard let origin else { throw ServiceFailure(code: "CONFIG", message: "Set the API origin in this build’s configuration.") }
        var req = URLRequest(url: origin.appendingPathComponent(path))
        req.timeoutInterval = 45
        req.cachePolicy = .reloadIgnoringLocalCacheData
        if let body {
            req.httpMethod = "POST"
            req.httpBody = body
            req.setValue(type ?? "application/json", forHTTPHeaderField: "Content-Type")
        }
        let (data, response) = try await session.data(for: req)
        guard let response = response as? HTTPURLResponse else { throw URLError(.badServerResponse) }
        guard (200..<300).contains(response.statusCode) else {
            var failure = (try? decoder.decode(ServiceFailure.self, from: data))
                ?? ServiceFailure(code: "SEARCH_FAILED", message: "Search is temporarily unavailable.")
            failure.retryAfter = response.value(forHTTPHeaderField: "Retry-After").flatMap(Double.init)
            throw failure
        }
        return try decoder.decode(T.self, from: data)
    }

    func gallery() async throws -> [Sample] {
        if fixture { return try load("gallery") }
        return try await request("api/v1/archetypes")
    }

    private struct Options: Encodable {
        let focusRegion: Focus
        let filters: Filters
        var archetypeSlug: String?
        var imageUrl: String?
        var querySessionId: String?
    }

    func analyze(_ source: Source, focus: Focus, filters: Filters) async throws -> SearchResult {
        if fixture {
            guard case .sample = source else {
                throw ServiceFailure(code: "FIXTURE", message: "This offline build supports the sample silhouette. Use the staging build for photos.")
            }
            return try fixtureResults(focus, filters)
        }
        var options = Options(focusRegion: focus, filters: filters)
        switch source {
        case .sample(let slug): options.archetypeSlug = slug
        case .link(let url):
            guard let validated = Self.directImageLink(url) else {
                throw ServiceFailure(code: "INVALID_INPUT", message: "Enter a public HTTPS image address without a username or password.")
            }
            options.imageUrl = validated
        case let .photo(bytes, cropped):
            let boundary = "SL-" + UUID().uuidString
            let body = try Self.multipart(bytes: bytes, cropped: cropped, focus: focus, filters: filters, boundary: boundary)
            return try await request("api/v1/search/analyze", body: body, type: "multipart/form-data; boundary=" + boundary)
        }
        return try await request("api/v1/search/analyze", body: JSONEncoder().encode(options))
    }

    static func multipart(bytes: Data, cropped: Bool, focus: Focus, filters: Filters, boundary: String) throws -> Data {
        guard bytes.count <= 4 * 1024 * 1024 else { throw ServiceFailure(code: "IMAGE_TOO_LARGE", message: "Crop closer to the garment.") }
        var data = Data()
        func append(_ text: String) { data.append(contentsOf: text.utf8) }
        func field(_ name: String, _ value: String) {
            append("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n")
        }
        field("focusRegion", focus.rawValue)
        field("filters", String(decoding: try JSONEncoder().encode(filters), as: UTF8.self))
        if cropped { field("cropApplied", "true") }
        append("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"garment.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n")
        data.append(bytes)
        append("\r\n--" + boundary + "--\r\n")
        return data
    }

    func refine(session: String, focus: Focus, filters: Filters) async throws -> SearchResult {
        if fixture { return try fixtureResults(focus, filters) }
        let options = Options(focusRegion: focus, filters: filters, querySessionId: session)
        return try await request("api/v1/search/query", body: JSONEncoder().encode(options))
    }

    private func fixtureResults(_ focus: Focus, _ filters: Filters) throws -> SearchResult {
        var result: SearchResult = try load(focus == .bodice ? "refined" : "search")
        func within(_ value: Double?, _ range: [Double?]) -> Bool {
            guard let value else { return true }
            guard range.count == 2, let low = range[0], let high = range[1] else { return true }
            return (low...high).contains(value)
        }
        result.results = result.results.filter { card in
            (filters.substrate == nil || filters.substrate == card.substrateType || card.substrateType == "both") &&
            within(filters.userBustIn, card.bustRangeIn) && within(filters.userHipIn, card.hipRangeIn) &&
            (filters.formats.isEmpty || !Set(filters.formats).isDisjoint(with: card.formats)) &&
            (filters.skills.isEmpty || filters.skills.contains(card.skillLevel))
        }
        return result
    }
}
