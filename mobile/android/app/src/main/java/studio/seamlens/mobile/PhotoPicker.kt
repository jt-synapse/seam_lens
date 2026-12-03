package studio.seamlens.mobile

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class PhotoCrop(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
)

private const val PREVIEW_EDGE = 2560
private const val UPLOAD_EDGE = 1280
private const val MAX_UPLOAD_BYTES = 4 * 1024 * 1024
private const val CAMERA_FILE_PREFIX = "seamlens-capture-"

// ImageDecoder opens cloud-backed content URIs through their provider and applies EXIF orientation.
internal fun readPhoto(context: Context, uri: Uri): Bitmap {
    val source = ImageDecoder.createSource(context.contentResolver, uri)
    return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        val width = info.size.width
        val height = info.size.height
        val scale = min(1.0, PREVIEW_EDGE.toDouble() / max(width, height))
        decoder.setTargetSize(max(1, (width * scale).roundToInt()), max(1, (height * scale).roundToInt()))
    }
}

internal fun encodePhoto(bitmap: Bitmap, crop: PhotoCrop): ByteArray {
    require(crop.left in 0f..1f && crop.right in 0f..1f && crop.right > crop.left)
    require(crop.top in 0f..1f && crop.bottom in 0f..1f && crop.bottom > crop.top)
    val left = floor(crop.left * bitmap.width).toInt().coerceAtMost(bitmap.width - 1)
    val top = floor(crop.top * bitmap.height).toInt().coerceAtMost(bitmap.height - 1)
    val right = ceil(crop.right * bitmap.width).toInt().coerceIn(left + 1, bitmap.width)
    val bottom = ceil(crop.bottom * bitmap.height).toInt().coerceIn(top + 1, bitmap.height)
    val width = right - left
    val height = bottom - top
    val scale = min(1.0, UPLOAD_EDGE.toDouble() / max(width, height))
    val output = Bitmap.createBitmap(
        max(1, (width * scale).roundToInt()), max(1, (height * scale).roundToInt()), Bitmap.Config.ARGB_8888,
    )
    try {
        val canvas = android.graphics.Canvas(output)
        canvas.drawColor(android.graphics.Color.WHITE)
        canvas.drawBitmap(bitmap, android.graphics.Rect(left, top, right, bottom),
            android.graphics.Rect(0, 0, output.width, output.height),
            android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        // Compress only decoded pixels. Source EXIF (including GPS) never enters the outgoing JPEG.
        val buffer = ByteArrayOutputStream()
        check(output.compress(Bitmap.CompressFormat.JPEG, 85, buffer) && buffer.size() in 1..MAX_UPLOAD_BYTES)
        return buffer.toByteArray()
    } finally {
        output.recycle()
    }
}

internal class CameraFiles {
    private val pending = mutableSetOf<File>()

    @Synchronized fun restore(directory: File, retained: String?) {
        retained?.let { pending.add(File(directory, it)) }
        directory.listFiles()?.filter {
            it.isFile && it.name.startsWith(CAMERA_FILE_PREFIX) && it !in pending
        }?.forEach { it.delete() }
    }

    @Synchronized fun create(directory: File): File {
        directory.mkdirs()
        return File.createTempFile(CAMERA_FILE_PREFIX, ".jpg", directory).also { pending.add(it) }
    }

    @Synchronized fun discard(file: File) {
        pending.remove(file)
        file.delete()
    }
}
private val cameraFiles = CameraFiles()

@Composable
fun PhotoInput(enabled: Boolean, onReady: (ByteArray, Boolean) -> Unit, onError: (String) -> Unit) {
    val context = LocalContext.current
    val cameraDir = remember(context) { File(context.cacheDir, "camera") }
    var cameraFile by rememberSaveable { mutableStateOf<String?>(null) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val currentOnReady by rememberUpdatedState(onReady)
    val currentOnError by rememberUpdatedState(onError)

    fun clearSelection() {
        selected = null
        cameraFile?.let { cameraFiles.discard(File(cameraDir, it)) }
        cameraFile = null
    }
    var cleaned by remember { mutableStateOf(false) }
    val capture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val pending = cameraFile
        if (success && pending != null) {
            selected = Uri.fromFile(File(cameraDir, pending)).toString()
        } else {
            clearSelection()
        }
    }
    val library = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) selected = uri.toString()
    }

    // Keep a camera destination across recreation while the external camera still holds it.
    // On cold start, reclaim abandoned captures from earlier launches.
    LaunchedEffect(cameraDir) {
        val retainedName = cameraFile
        withContext(Dispatchers.IO) { cameraFiles.restore(cameraDir, retainedName) }
        cleaned = true
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(enabled = enabled && cleaned && selected == null && cameraFile == null, onClick = {
            try {
                library.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            } catch (_: Exception) {
                currentOnError("The photo library could not open. Try taking a photo or choosing a sample.")
            }
        }) { Text("Choose photo") }
        OutlinedButton(enabled = enabled && cleaned && selected == null && cameraFile == null, onClick = {
            try {
                val file = cameraFiles.create(cameraDir)
                cameraFile = file.name
                val uri = FileProvider.getUriForFile(context, context.packageName + ".photos", file)
                capture.launch(uri)
            } catch (_: Exception) {
                clearSelection()
                currentOnError("The camera could not open. Choose a library photo or a sample instead.")
            }
        }) { Text("Take photo") }
    }
    selected?.let { value ->
        key(value) {
            var preview by remember { mutableStateOf<Bitmap?>(null) }
            LaunchedEffect(value) {
                try {
                    preview = withContext(Dispatchers.IO) { readPhoto(context, Uri.parse(value)) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    clearSelection()
                    currentOnError("This image could not be opened. Choose a downloaded photo or take another.")
                }
            }
            PhotoPreviewDialog(preview, enabled, onDismiss = ::clearSelection, onReady = { bytes, cropped ->
                clearSelection()
                currentOnReady(bytes, cropped)
            }, onError = currentOnError)
        }
    }
}

@Composable
internal fun PhotoPreviewDialog(
    preview: Bitmap?, enabled: Boolean, onDismiss: () -> Unit,
    onReady: (ByteArray, Boolean) -> Unit, onError: (String) -> Unit,
    usesLiveAnalysis: Boolean = BuildConfig.FLAVOR != "fixture",
) {
    var cropEnabled by rememberSaveable { mutableStateOf(false) }
    var left by rememberSaveable { mutableFloatStateOf(0f) }
    var top by rememberSaveable { mutableFloatStateOf(0f) }
    var right by rememberSaveable { mutableFloatStateOf(1f) }
    var bottom by rememberSaveable { mutableFloatStateOf(1f) }
    var preparing by remember { mutableStateOf(false) }
    val crop = if (cropEnabled) PhotoCrop(left, top, right, bottom) else PhotoCrop()
    val currentOnReady by rememberUpdatedState(onReady)
    val currentOnError by rememberUpdatedState(onError)
    LaunchedEffect(preparing) {
        val source = preview
        if (preparing && source != null) {
            try {
                val bytes = withContext(Dispatchers.Default) { encodePhoto(source, crop) }
                currentOnReady(bytes, crop != PhotoCrop())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                preparing = false
                currentOnError("This photo could not be prepared. Try a smaller image or adjust the crop.")
            }
        }
    }
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Review your photo", style = MaterialTheme.typography.titleLarge)
                if (preview == null) {
                    CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
                } else {
                    PhotoPreview(preview, crop)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(cropEnabled, { cropEnabled = it }, enabled = !preparing,
                            modifier = Modifier.semantics { contentDescription = "Crop to garment" })
                        Text("Crop to garment")
                    }
                    if (cropEnabled) {
                        CropEdge("Left", left, !preparing) { left = min(it, right - .05f) }
                        CropEdge("Top", top, !preparing) { top = min(it, bottom - .05f) }
                        CropEdge("Right", right, !preparing) { right = max(it, left + .05f) }
                        CropEdge("Bottom", bottom, !preparing) { bottom = max(it, top + .05f) }
                    }
                    Text(if (usesLiveAnalysis) "SeamLens sends this photo to its server and uses Google Gemini to analyze the garment. Choose Cancel to keep it on your phone."
                        else "This demo processes the photo on your phone and displays sample matches.")
                    Button(onClick = { preparing = true }, enabled = enabled && !preparing,
                        modifier = Modifier.fillMaxWidth()) {
                        Text(if (usesLiveAnalysis) "Agree and search" else "Show sample matches")
                    }
                }
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("Cancel") }
            }
        }
    }
}

@Composable
private fun CropEdge(label: String, value: Float, enabled: Boolean, change: (Float) -> Unit) {
    Text("$label edge", style = MaterialTheme.typography.labelMedium)
    Slider(value = value, onValueChange = change, enabled = enabled,
        modifier = Modifier.semantics { contentDescription = "$label crop edge" })
}

@Composable
private fun PhotoPreview(preview: Bitmap, crop: PhotoCrop) {
    Image(preview.asImageBitmap(), contentDescription = "Garment preview with selected crop", contentScale = ContentScale.Fit,
        modifier = Modifier.fillMaxWidth().height(200.dp).drawWithContent {
            drawContent()
            val scale = min(size.width / preview.width, size.height / preview.height)
            val width = preview.width * scale
            val height = preview.height * scale
            val x = (size.width - width) / 2
            val y = (size.height - height) / 2
            val left = x + crop.left * width
            val top = y + crop.top * height
            val selectedWidth = (crop.right - crop.left) * width
            val selectedHeight = (crop.bottom - crop.top) * height
            val shade = Color.Black.copy(alpha = .55f)
            drawRect(shade, Offset(x, y), Size(width, crop.top * height))
            drawRect(shade, Offset(x, top + selectedHeight), Size(width, (1 - crop.bottom) * height))
            drawRect(shade, Offset(x, top), Size(crop.left * width, selectedHeight))
            drawRect(shade, Offset(left + selectedWidth, top), Size((1 - crop.right) * width, selectedHeight))
            drawRect(Color.White, Offset(left, top), Size(selectedWidth, selectedHeight), style = Stroke(2.dp.toPx()))
        })
}
