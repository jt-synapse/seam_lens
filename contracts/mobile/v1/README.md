# Mobile discovery API v1

These JSON files are synthetic HTTP response bodies shared by the native clients. The integration test calls the Next.js route handlers against a migrated, seeded in-memory PostgreSQL database. Stable fixture identifiers let both clients verify the same session, pattern view and size edition. Live requests use the identifiers returned by their own deployment.

## Requests and responses

| Request | Response body | What to show |
| --- | --- | --- |
| `GET /api/v1/archetypes` | [gallery.json](gallery.json) | Ordered public samples. An empty array is a successful empty gallery. |
| `POST /api/v1/search/analyze` with `{"archetypeSlug":"square-neck-puff-midi"}` | [search.json](search.json) | The Solène dress and the selected view. |
| `POST /api/v1/search/query` with the session ID and `"focusRegion":"bodice_neckline"` | [refined.json](refined.json) | Two ranked patterns, including a blouse. |
| The same query with a partially visible source | [partial.json](partial.json) | The visibility warning alongside the available matches. The blouse has null price, drawings and hip bounds. |
| A query with the session ID and `"filters":{"userBustIn":90}` | [empty.json](empty.json) | No matches and a suggestion to remove the bust filter. |
| Refinement after session expiry | [expired.json](expired.json) · HTTP 404 | Recover once if the source is still available. |
| Read window exhausted | [limited.json](limited.json) · HTTP 429 | Use the integer seconds in the HTTP `Retry-After` header. |
| Cold photo analysis after the daily budget is exhausted | [budget.json](budget.json) · HTTP 503 | Offer a sample, or refine an active session. |

A typical refinement sends the complete filters selected in the app. Measurements use inches. Preserve result order when presenting another focus.

```json
{
  "querySessionId": "10000000-0000-4000-8000-999999999999",
  "focusRegion": "bodice_neckline",
  "filters": {}
}
```

For a direct image URL, submit JSON containing `imageUrl` to the analyze route. For a device photo, submit multipart with one field named `file` containing JPEG, PNG or WebP bytes. Optional fields are `focusRegion` (raw string), `filters` (JSON) and either `cropApplied` or `cropBox` (JSON). When the device has already cropped the image, send `cropApplied=true`. The file limit is 4 MiB and the entire multipart request is limited to 4,500,000 bytes. The [server parser](../../../src/modules/search/public-http.ts) defines accepted inputs.

Resolve root-relative image paths against the API origin. Bundled media for these synthetic records lives in [public/catalog-media](../../../public/catalog-media). Trigger the maker redirect on a tap and include the selected band and view plus the current session, focus and one-based rank.

```text
GET /go/{patternId}?band={matchedSizeBandId}&v={viewId}&q={querySessionId}&region={focusRegion}&pos={rank}
```

## Verify the fixtures

Run the following command from the repository root. The test exercises sample withdrawal, nullable fields, HTTP status codes and retry headers as well as exact response bodies.

```sh
CI=1 bun run test tests/api/mobile-contract.test.ts
```

When deliberately revising the public contract, run `bun run test tests/api/mobile-contract.test.ts -u`, inspect the JSON diff and run both native client test suites. Keep older published clients compatible when adding fields or extending enums.
