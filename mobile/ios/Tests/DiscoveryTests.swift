import XCTest
import UIKit
import ImageIO
@testable import SeamLens

final class DiscoveryTests: XCTestCase {
    func testSharedContractDecodes() throws {
        let api = SearchAPI(fixture: true, origin: nil, bundle: Bundle(for: Self.self))
        let samples: [Sample] = try api.load("gallery")
        XCTAssertEqual(samples.first?.slug, "square-neck-puff-midi")
        let search: SearchResult = try api.load("search")
        let refined: SearchResult = try api.load("refined")
        XCTAssertEqual(search.querySessionId, refined.querySessionId)
        XCTAssertGreaterThan(refined.results.count, search.results.count)
        let partial: SearchResult = try api.load("partial")
        XCTAssertNil(partial.results.last?.priceCents)
        let empty: SearchResult = try api.load("empty")
        XCTAssertTrue(empty.results.isEmpty)
        XCTAssertFalse(empty.relaxationHints.isEmpty)
        for (file, code) in [("expired","SESSION_EXPIRED"),("limited","RATE_LIMITED"),("budget","BUDGET_EXCEEDED")] {
            let error: ServiceFailure = try api.load(file)
            XCTAssertEqual(error.code, code)
        }
    }

    func testMakerLinkUsesWinningEditionAndOneBasedPosition() throws {
        let api = SearchAPI(fixture: true, origin: URL(string: "https://seamlens.example"), bundle: Bundle(for: Self.self))
        let result: SearchResult = try api.load("search")
        let card = try XCTUnwrap(result.results.first)
        let url = try XCTUnwrap(api.makerURL(card, session: result.querySessionId, focus: .bodice, rank: 3))
        XCTAssertEqual(url.path, "/go/" + card.patternId)
        let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems
        XCTAssertEqual(query?.first { $0.name == "band" }?.value, card.matchedSizeBandId)
        XCTAssertEqual(query?.first { $0.name == "pos" }?.value, "3")
        XCTAssertEqual(query?.first { $0.name == "region" }?.value, "bodice_neckline")
    }

    func testOriginMustBeHTTPSExceptStagingLoopback() {
        XCTAssertNotNil(SearchAPI.validatedOrigin("https://catalog.example/", staging: false))
        XCTAssertNotNil(SearchAPI.validatedOrigin("http://127.0.0.1:3100", staging: true))
        for invalid in ["http://127.0.0.1:3100", "https://catalog.example/path", "https://catalog.example/?q=x",
                        "https://catalog.example/#a", "https://user@catalog.example", "file:///tmp/example"] {
            XCTAssertNil(SearchAPI.validatedOrigin(invalid, staging: false))
        }
    }

    func testDirectPhotoLinkRequiresHTTPSAndNoCredentials() {
        XCTAssertEqual(SearchAPI.directImageLink("  https://images.example/one.jpg?size=1200  "), "https://images.example/one.jpg?size=1200")
        for value in ["http://images.example/a.jpg", "https:///a.jpg", "https://member@images.example/p.jpg",
                      "https://user:pass@images.example/p.jpg", "file:///tmp/p.jpg", "a.jpg"] {
            XCTAssertNil(SearchAPI.directImageLink(value))
        }
    }

    func testCropAndFiltersAreEncodedOnce() throws {
        var filters = Filters()
        filters.userBustIn = 44
        let bytes = try SearchAPI.multipart(bytes: Data("jpeg".utf8), cropped: true, focus: .bodice,
                                              filters: filters, boundary: "TestBoundary")
        let text = String(decoding: bytes, as: UTF8.self)
        XCTAssertTrue(text.contains("name=\"cropApplied\"\r\n\r\ntrue"))
        XCTAssertFalse(text.contains("cropBox"))
        XCTAssertTrue(text.contains("bodice_neckline"))
        XCTAssertTrue(text.contains("\"userBustIn\":44"))
        XCTAssertEqual(text.components(separatedBy: "name=\"file\"").count, 2)
        XCTAssertTrue(text.hasSuffix("--TestBoundary--\r\n"))
    }

    func testStagingSampleUsesOneSession() async throws {
        let api = SearchAPI.configured()
        try XCTSkipIf(api.fixture, "The fixture scheme runs offline.")
        let samples = try await api.gallery()
        let sample = try XCTUnwrap(samples.first { $0.slug == "square-neck-puff-midi" })
        let search = try await api.analyze(.sample(sample.slug), focus: .full, filters: Filters())
        XCTAssertFalse(search.results.isEmpty)
        let refined = try await api.refine(session: search.querySessionId, focus: .bodice, filters: Filters())
        XCTAssertEqual(refined.querySessionId, search.querySessionId)
        if api.origin?.host == "127.0.0.1" {
            print("SEAMLENS_PARITY full_silhouette " + search.results.map(\.viewId).joined(separator: ","))
            print("SEAMLENS_PARITY bodice_neckline " + refined.results.map(\.viewId).joined(separator: ","))
        }
        let selected = try XCTUnwrap(refined.results.first)
        XCTAssertNotNil(api.makerURL(selected, session: search.querySessionId, focus: .bodice, rank: 1))
    }

    func testStagingPreparedPhotoAndFocusUseSameSession() async throws {
        let api = SearchAPI.configured()
        try XCTSkipUnless(api.origin?.host == "127.0.0.1", "Only the synthetic loopback demo runs this upload check.")
        let local = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "square-neck-puff-midi", withExtension: "webp"))
        let preview = try PhotoPreparation.preview(file: local)
        let jpeg = try PhotoPreparation.jpeg(preview, crop: CGRect(x: 0, y: 0, width: 0.85, height: 1))
        let analyzed = try await api.analyze(.photo(jpeg, cropped: true), focus: .full, filters: Filters())
        let refined = try await api.refine(session: analyzed.querySessionId, focus: .bodice, filters: Filters())
        XCTAssertEqual(refined.querySessionId, analyzed.querySessionId)
        XCTAssertFalse(refined.results.isEmpty)
    }

    func testPhotoIsCroppedAndGPSRemoved() throws {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let image = UIGraphicsImageRenderer(size: CGSize(width: 2000, height: 1000), format: format).image { ctx in
            UIColor.blue.setFill()
            ctx.fill(CGRect(x: 0, y: 0, width: 2000, height: 1000))
        }
        let raw = NSMutableData()
        let target = try XCTUnwrap(CGImageDestinationCreateWithData(raw, "public.jpeg" as CFString, 1, nil))
        let gps = [kCGImagePropertyGPSLatitude: 42.0, kCGImagePropertyGPSLatitudeRef: "N"] as CFDictionary
        CGImageDestinationAddImage(target, try XCTUnwrap(image.cgImage), [kCGImagePropertyGPSDictionary: gps,
            kCGImagePropertyOrientation: 6] as CFDictionary)
        XCTAssertTrue(CGImageDestinationFinalize(target))
        let prepared = try PhotoPreparation.preview(raw as Data)
        XCTAssertEqual(prepared.width, 1000)
        XCTAssertEqual(prepared.height, 2000)
        let data = try PhotoPreparation.jpeg(prepared, crop: CGRect(x: 0, y: 0.5, width: 1, height: 0.5))
        let source = try XCTUnwrap(CGImageSourceCreateWithData(data as CFData, nil))
        let props = try XCTUnwrap(CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any])
        XCTAssertNil(props[kCGImagePropertyGPSDictionary])
        XCTAssertEqual(props[kCGImagePropertyPixelWidth] as? Int, props[kCGImagePropertyPixelHeight] as? Int)
        XCTAssertLessThanOrEqual(data.count, 4 * 1024 * 1024)
    }
}
