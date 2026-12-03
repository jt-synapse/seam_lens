package studio.seamlens.mobile

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RecoveryTest {
    @Test fun unavailableSampleFocusFallsBackOnceAndGalleryCooldownBlocksRetries() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val result = wire.decodeFromString<SearchResult>(requireNotNull(javaClass.getResource("/search.json")).readText())
            val focusCalls = mutableListOf<String>()
            var galleryCalls = 0
            val api = object : SearchApi {
                override suspend fun gallery(): List<Sample> {
                    galleryCalls++
                    if (galleryCalls == 1) throw SearchError(ErrorBody("RATE_LIMITED", "Wait"), 5)
                    return emptyList()
                }
                override suspend fun analyze(source: Source, focus: String, filters: Filters): SearchResult {
                    focusCalls += focus
                    if (focus == "skirt_hemline") throw SearchError(ErrorBody("REGION_UNAVAILABLE", "Select a focus", listOf("sleeves_armscye")))
                    return result
                }
                override suspend fun refine(session: String, focus: String, filters: Filters) = result
            }
            val model = DiscoveryModel(SavedStateHandle(), api, false)
            runCurrent()
            model.gallery()
            runCurrent()
            assertEquals(1, galleryCalls)
            assertTrue(model.state.value.waitSeconds > 0)
            advanceUntilIdle()
            model.gallery()
            model.start(Source.Silhouette("sample"), "skirt_hemline")
            advanceUntilIdle()
            assertEquals(2, galleryCalls)
            assertEquals(listOf("skirt_hemline", "sleeves_armscye"), focusCalls)
            assertEquals("sleeves_armscye", model.state.value.appliedFocus)
        } finally { Dispatchers.resetMain() }
    }
    @Test fun expiredSessionGetsAtMostOneAutomaticAnalysisEvenAfterFailedRecovery() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val result = wire.decodeFromString<SearchResult>(requireNotNull(javaClass.getResource("/search.json")).readText())
            var calls = 0
            val api = object : SearchApi {
                override suspend fun gallery() = emptyList<Sample>()
                override suspend fun analyze(source: Source, focus: String, filters: Filters): SearchResult {
                    calls++
                    if (calls == 2) throw java.io.IOException("response lost")
                    return result
                }
                override suspend fun refine(session: String, focus: String, filters: Filters): SearchResult {
                    throw SearchError(ErrorBody("SESSION_EXPIRED", "Expired"))
                }
            }
            val model = DiscoveryModel(SavedStateHandle(), api, false)
            model.start(Source.Photo(byteArrayOf(1), false))
            advanceUntilIdle()
            repeat(2) { model.refine("bodice_neckline"); advanceUntilIdle() }
            assertEquals(2, calls)
            assertEquals(result, model.state.value.result)
            assertEquals("full_silhouette", model.state.value.appliedFocus)
            assertTrue(model.state.value.message.orEmpty().contains("expired"))
            model.start(Source.Silhouette("new-sample")); advanceUntilIdle()
            model.refine("bodice_neckline"); advanceUntilIdle()
            assertEquals(4, calls)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
