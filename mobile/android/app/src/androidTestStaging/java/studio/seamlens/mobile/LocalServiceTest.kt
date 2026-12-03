package studio.seamlens.mobile

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalServiceTest {
    @Test fun galleryAnalysisAndRefinementUseTheRunningDemoService() = runBlocking {
        assumeTrue(BuildConfig.API_ORIGIN in setOf("http://127.0.0.1:3100", "http://10.0.2.2:3100"))
        val api = RemoteSearch(BuildConfig.API_ORIGIN)
        val sample = api.gallery().single { it.slug == "square-neck-puff-midi" }
        val full = api.analyze(Source.Silhouette(sample.slug), sample.defaultFocusRegion, Filters())
        assertEquals("Solène Square-Neck Midi Dress", full.results.first().title)
        val refined = api.refine(full.querySessionId, "bodice_neckline", Filters())
        assertEquals(full.querySessionId, refined.querySessionId)
        assertTrue(refined.results.isNotEmpty())
        android.util.Log.i("SeamLensParity", "full=" + full.results.joinToString(",") { it.viewId })
        android.util.Log.i("SeamLensParity", "bodice=" + refined.results.joinToString(",") { it.viewId })
        val first = refined.results.first()
        assertEquals(first.matchedSizeBandId, makerAddress(BuildConfig.API_ORIGIN, first, refined.querySessionId, "bodice_neckline", 1).queryParameter("band"))
    }
}
