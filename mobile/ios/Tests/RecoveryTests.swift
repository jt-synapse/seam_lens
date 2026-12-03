import XCTest
@testable import SeamLens

private final class ScriptedHTTP: URLProtocol {
    static var handler: (URLRequest) -> (Int, [String: String], Data) = { _ in (500, [:], Data()) }
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        let (status, headers, data) = Self.handler(request)
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: status,
            httpVersion: "HTTP/1.1", headerFields: headers)!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: data)
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}

private final class SlowRefinementHTTP: URLProtocol {
    static var firstQuery: (() -> Void)?
    static var didCancel: (() -> Void)?
    static var sequence = 0
    private var delayed: DispatchWorkItem?

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        let query = request.url?.path.hasSuffix("/query") == true
        if query { Self.sequence += 1 }
        let first = query && Self.sequence == 1
        let name = query && !first ? "refined" : "search"
        let work = DispatchWorkItem { [weak self] in
            guard let self else { return }
            let url = Bundle(for: RecoveryTests.self).url(forResource: name, withExtension: "json")!
            let data = try! Data(contentsOf: url)
            client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: 200,
                httpVersion: "HTTP/1.1", headerFields: nil)!, cacheStoragePolicy: .notAllowed)
            client?.urlProtocol(self, didLoad: data)
            client?.urlProtocolDidFinishLoading(self)
        }
        if first {
            delayed = work
            Self.firstQuery?()
            DispatchQueue.main.asyncAfter(deadline: .now() + 3, execute: work)
        } else { work.perform() }
    }

    override func stopLoading() {
        if let delayed {
            delayed.cancel()
            Self.didCancel?()
        }
    }
}

@MainActor
final class RecoveryTests: XCTestCase {
    private func settle(_ model: Discovery) async throws {
        for _ in 0..<200 where model.loading { try await Task.sleep(for: .milliseconds(10)) }
        XCTAssertFalse(model.loading)
    }

    func testNewerRefinementCancelsSlowerQueryAndOwnsDisplayedResults() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [SlowRefinementHTTP.self]
        let api = SearchAPI(fixture: false, origin: URL(string: "https://staging.example"), session: URLSession(configuration: config))
        let model = Discovery(api: api)
        let issued = expectation(description: "Earlier refinement started")
        let cancelled = expectation(description: "Earlier request was cancelled")
        SlowRefinementHTTP.sequence = 0
        SlowRefinementHTTP.firstQuery = { issued.fulfill() }
        SlowRefinementHTTP.didCancel = { cancelled.fulfill() }
        defer {
            SlowRefinementHTTP.firstQuery = nil
            SlowRefinementHTTP.didCancel = nil
        }
        model.search(.sample("square-neck-puff-midi"))
        try await settle(model)
        model.refine(focus: .sleeves, filters: Filters())
        await fulfillment(of: [issued], timeout: 2)
        var changed = Filters()
        changed.userBustIn = 42
        model.refine(focus: .bodice, filters: changed)
        try await settle(model)
        await fulfillment(of: [cancelled], timeout: 2)
        XCTAssertEqual(model.appliedFocus, .bodice)
        XCTAssertEqual(model.filters, changed)
        XCTAssertEqual(model.result?.results.count, 2)
        XCTAssertNil(model.message)
    }

    func testSessionRecoversOnceAndHoldsPriorSuccessfulSelection() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [ScriptedHTTP.self]
        let api = SearchAPI(fixture: false, origin: URL(string: "https://staging.example"), session: URLSession(configuration: config))
        func fixture(_ name: String) throws -> Data {
            try Data(contentsOf: XCTUnwrap(Bundle(for: RecoveryTests.self).url(forResource: name, withExtension: "json")))
        }
        let result = try fixture("search"), expired = try fixture("expired")
        var analyses = 0
        ScriptedHTTP.handler = { request in
            if request.url?.path.hasSuffix("/analyze") == true {
                analyses += 1
                return (200, [:], result)
            }
            return (404, [:], expired)
        }
        let model = Discovery(api: api)
        model.search(.sample("square-neck-puff-midi"))
        try await settle(model)
        model.refine(focus: .bodice, filters: Filters())
        try await settle(model)
        XCTAssertEqual(model.appliedFocus, .bodice)
        model.refine(focus: .sleeves, filters: Filters())
        try await settle(model)
        XCTAssertEqual(analyses, 2)
        XCTAssertEqual(model.focus, .bodice)
        XCTAssertEqual(model.appliedFocus, .bodice)
        XCTAssertNotNil(model.message)
        XCTAssertFalse(try XCTUnwrap(model.result).results.isEmpty)
    }

    func testGalleryHonorsRetryAfterAndWithdrawnSampleRefreshes() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [ScriptedHTTP.self]
        let api = SearchAPI(fixture: false, origin: URL(string: "https://staging.example"), session: URLSession(configuration: config))
        let bundle = Bundle(for: Self.self)
        let gallery = try Data(contentsOf: XCTUnwrap(bundle.url(forResource: "gallery", withExtension: "json")))
        let limited = try Data(contentsOf: XCTUnwrap(bundle.url(forResource: "limited", withExtension: "json")))
        var galleryReads = 0
        ScriptedHTTP.handler = { req in
            if req.httpMethod == "GET" {
                galleryReads += 1
                switch galleryReads {
                case 1: return (200, [:], gallery)
                case 2: return (200, [:], Data("[]".utf8))
                default: return (429, ["Retry-After": "30"], limited)
                }
            }
            return (404, [:], Data(#"{"code":"ARCHETYPE_UNAVAILABLE","message":"This sample is no longer available."}"#.utf8))
        }
        let model = Discovery(api: api)
        await model.gallery()
        model.search(.sample(try XCTUnwrap(model.samples.first).slug))
        try await settle(model)
        XCTAssertEqual(galleryReads, 2)
        XCTAssertTrue(model.samples.isEmpty)
        await model.gallery()
        await model.gallery()
        XCTAssertEqual(galleryReads, 3)
        XCTAssertTrue(model.message?.contains("seconds") == true)
    }

    func testUnavailableDefaultRegionRetriesASampleOnlyOnce() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [ScriptedHTTP.self]
        let api = SearchAPI(fixture: false, origin: URL(string: "https://staging.example"), session: URLSession(configuration: config))
        let result = try Data(contentsOf: XCTUnwrap(Bundle(for: Self.self).url(forResource: "search", withExtension: "json")))
        let unavailable = Data(#"{"code":"REGION_UNAVAILABLE","message":"Choose another region.","availableFocusRegions":["bodice_neckline"]}"#.utf8)
        for failAgain in [true, false] {
            var calls = 0
            ScriptedHTTP.handler = { _ in
                calls += 1
                return calls == 1 || failAgain ? (422, [:], unavailable) : (200, [:], result)
            }
            let model = Discovery(api: api)
            model.search(.sample("skirt"), focus: .skirt)
            try await settle(model)
            XCTAssertEqual(calls, 2)
            XCTAssertEqual(model.showingResults, !failAgain)
            if !failAgain {
                XCTAssertEqual(model.focus, .bodice)
                XCTAssertEqual(model.appliedFocus, .bodice)
                XCTAssertEqual(model.available, [.bodice])
            }
        }
    }

    func testRateLimitRespectsRetryAfter() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [ScriptedHTTP.self]
        let api = SearchAPI(fixture: false, origin: URL(string: "https://staging.example"), session: URLSession(configuration: config))
        let bytes = try Data(contentsOf: XCTUnwrap(Bundle(for: RecoveryTests.self).url(forResource: "limited", withExtension: "json")))
        var attempts = 0
        ScriptedHTTP.handler = { _ in
            attempts += 1
            return (429, ["Retry-After": "30"], bytes)
        }
        let model = Discovery(api: api)
        model.search(.sample("square-neck-puff-midi"))
        try await settle(model)
        model.search(.sample("square-neck-puff-midi"))
        XCTAssertEqual(attempts, 1)
        XCTAssertFalse(model.loading)
        XCTAssertTrue(model.message?.contains("seconds") == true)
    }
}
