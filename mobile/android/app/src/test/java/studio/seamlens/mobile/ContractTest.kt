package studio.seamlens.mobile

import kotlinx.serialization.decodeFromString
import org.junit.Assert.*
import org.junit.Test

class ContractTest {
    private fun fixture(name: String) = requireNotNull(javaClass.getResourceAsStream("/$name.json"))
        .bufferedReader().use { it.readText() }

    @Test fun bothClientsConsumeTheGalleryAndRankedViews() {
        val gallery = wire.decodeFromString<List<Sample>>(fixture("gallery"))
        assertEquals("square-neck-puff-midi", gallery.first().slug)
        val full = wire.decodeFromString<SearchResult>(fixture("search"))
        val bodice = wire.decodeFromString<SearchResult>(fixture("refined"))
        assertEquals(full.querySessionId, bodice.querySessionId)
        assertEquals(2, bodice.results.size)
        val url = makerAddress("https://demo.example", full.results.first(), full.querySessionId, "full_silhouette", 1)
        assertEquals(full.results.first().matchedSizeBandId, url.queryParameter("band"))
        assertEquals(full.results.first().viewId, url.queryParameter("v"))
        assertEquals("1", url.queryParameter("pos"))
    }

    @Test fun optionalFieldsAndRecoverableFailuresDecode() {
        val partial = wire.decodeFromString<SearchResult>(fixture("partial"))
        assertTrue(partial.results.any { it.priceCents == null && it.hipRangeIn.contains(null) })
        assertEquals("userBustIn", wire.decodeFromString<SearchResult>(fixture("empty")).relaxationHints.first().facet)
        for ((file, code) in mapOf("limited" to "RATE_LIMITED", "expired" to "SESSION_EXPIRED", "budget" to "BUDGET_EXCEEDED")) {
            assertEquals(code, wire.decodeFromString<ErrorBody>(fixture(file)).code)
        }
    }
}
