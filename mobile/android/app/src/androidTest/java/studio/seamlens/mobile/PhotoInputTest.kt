package studio.seamlens.mobile

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.ExifInterface
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhotoInputTest {
    @Test fun coldStartReclaimsOrphansAndPreservesPendingAndRestoredCaptures() {
        val directory = java.nio.file.Files.createTempDirectory(
            InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.toPath(), "test-captures").toFile()
        try {
            val oldProcess = CameraFiles()
            val orphan = oldProcess.create(directory)
            val inCamera = oldProcess.create(directory)
            val otherFile = File(directory, "untouched.txt").apply { writeText("keep") }
            val newProcess = CameraFiles()
            newProcess.restore(directory, inCamera.name)
            assertFalse(orphan.exists())
            assertTrue(inCamera.exists())
            val concurrent = newProcess.create(directory)
            newProcess.restore(directory, null)
            assertTrue(inCamera.exists())
            assertTrue(concurrent.exists())
            assertTrue(otherFile.exists())
            newProcess.discard(inCamera)
            assertFalse(inCamera.exists())
        } finally { directory.deleteRecursively() }
    }

    @Test fun orientationCropAndOutputUseTheSamePixelsAndDropMetadata() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("oriented-", ".jpg", context.cacheDir)
        try {
            val original = Bitmap.createBitmap(3200, 1600, Bitmap.Config.ARGB_8888)
            original.eraseColor(Color.RED)
            Canvas(original).drawRect(1600f, 0f, 3200f, 1600f, Paint().apply { color = Color.BLUE })
            file.outputStream().use { assertTrue(original.compress(Bitmap.CompressFormat.JPEG, 94, it)) }
            original.recycle()
            ExifInterface(file).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                setAttribute(ExifInterface.TAG_MAKE, "PRIVATE_TEST_METADATA")
                saveAttributes()
            }

            val preview = readPhoto(context, Uri.fromFile(file))
            assertTrue(preview.width < preview.height)
            assertTrue(preview.height <= 2560)
            val bytes = encodePhoto(preview, PhotoCrop(top = 0.5f))
            val image = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            assertEquals(image.width, image.height)
            assertTrue(image.width <= 1280)
            val pixel = image.getPixel(image.width / 2, image.height / 2)
            assertTrue(Color.blue(pixel) > 220 && Color.red(pixel) < 30)
            assertTrue(bytes.size <= 4 * 1024 * 1024)
            assertNull(ExifInterface(bytes.inputStream()).getAttribute(ExifInterface.TAG_MAKE))
        } finally {
            file.delete()
        }
    }

    @Test fun fullFramePreservesAspectRatioAndHandlesTinyImages() {
        val tiny = Bitmap.createBitmap(1, 2, Bitmap.Config.ARGB_8888)
        val bytes = encodePhoto(tiny, PhotoCrop())
        val image = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        assertEquals(1, image.width)
        assertEquals(2, image.height)
    }
}

@RunWith(AndroidJUnit4::class)
class PhotoConsentTest {
    @get:Rule val compose = createComposeRule()

    @Test fun cancellingReviewDoesNotSubmitAPhoto() {
        var cancelled = false
        var submitted = false
        val preview = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        compose.setContent {
            PhotoPreviewDialog(preview, enabled = true, onDismiss = { cancelled = true },
                onReady = { _, _ -> submitted = true }, onError = { fail(it) }, usesLiveAnalysis = true)
        }
        compose.onNodeWithText("Google Gemini", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Cancel").performScrollTo().performClick()
        compose.runOnIdle {
            assertTrue(cancelled)
            assertFalse(submitted)
        }
    }

    @Test fun agreeingSubmitsReencodedPhotoOnce() {
        var submissions = 0
        val preview = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        compose.setContent {
            PhotoPreviewDialog(preview, enabled = true, onDismiss = {},
                onReady = { bytes, cropped ->
                    assertTrue(bytes.isNotEmpty())
                    assertFalse(cropped)
                    submissions++
                }, onError = { fail(it) }, usesLiveAnalysis = true)
        }
        compose.onNodeWithText("Agree and search").performScrollTo().performClick()
        compose.waitUntil(5000) { submissions == 1 }
        compose.runOnIdle { assertEquals(1, submissions) }
    }
}
