package studio.seamlens.mobile

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DiscoveryTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun sampleOpensRankedCardAndRefines() {
        org.junit.Assume.assumeTrue(BuildConfig.FLAVOR == "fixture")
        val sample = hasText("Square-Neck Puff Midi", substring = true)
        compose.waitUntil(15000) { compose.onAllNodes(sample).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(sample).performScrollTo().performClick()
        val card = hasText("Solène Square-Neck Midi Dress")
        compose.waitUntil(15000) { compose.onAllNodes(card).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Bodice and neckline").performScrollTo().performClick()
        val second = hasText("Linden", substring = true)
        compose.waitUntil(15000) { compose.onAllNodes(second).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(second).performScrollTo().assertIsDisplayed()
    }
}
