package studio.seamlens.mobile

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import java.text.NumberFormat
import java.util.Currency
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xff305749),
                secondary = Color(0xff87523f), background = Color(0xfffbf8f1),
                surface = Color(0xfffbf8f1), surfaceContainerLow = Color(0xfff4eee3))) {
                Discovery()
            }
        }
    }
}

@Composable
private fun Discovery() {
    val model = viewModel<DiscoveryModel> {
        val fixture = BuildConfig.FLAVOR == "fixture"
        val api = if (fixture) FixtureSearch(requireNotNull(this[APPLICATION_KEY]).assets)
            else RemoteSearch(BuildConfig.API_ORIGIN)
        DiscoveryModel(createSavedStateHandle(), api, fixture)
    }
    val state by model.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var editor by rememberSaveable { mutableStateOf(false) }
    var linkDialog by rememberSaveable { mutableStateOf(false) }
    var preview by remember { mutableStateOf<Card?>(null) }
    val result = state.result
    val canSearch = state.waitSeconds == 0L
    BackHandler(enabled = result != null) { model.back() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.safeDrawingPadding().fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween) {
                Text("SeamLens", fontFamily = FontFamily.Serif, style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.primary)
                if (result != null) TextButton(onClick = { model.back() }) { Text("New search") }
            }
            HorizontalDivider()
            if (state.loading || state.loadingGallery && result == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            key(result != null) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    state.message?.let { Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error) }
                    if (state.waitSeconds > 0) Text("Try again in ${state.waitSeconds} seconds.")
                    if (result == null) {
                        Heading("From a photo to a pattern.")
                        Text("Find dresses and tops that share the cut, neckline and sleeves you love.")
                        if (model.fixture) Text("Offline demo · Searches use sample matches.",
                            style = MaterialTheme.typography.labelLarge)
                        PhotoInput(canSearch && !state.loading, { bytes, cropped -> model.start(Source.Photo(bytes, cropped)) }, model::report)
                        OutlinedButton(onClick = { linkDialog = true }, enabled = canSearch && !state.loading) { Text("Use an image link") }
                        HorizontalDivider()
                        Heading("Sample silhouettes", small = true)
                        state.galleryError?.let { Text(it); TextButton(onClick = model::gallery, enabled = canSearch) { Text("Retry gallery") } }
                        if (state.gallery.isEmpty() && !state.loadingGallery && state.galleryError == null) Text("No sample silhouettes available.")
                        state.gallery.forEach { sample ->
                            ElevatedCard(onClick = { model.start(Source.Silhouette(sample.slug), sample.defaultFocusRegion) },
                                enabled = canSearch && !state.loading, modifier = Modifier.fillMaxWidth()) {
                                PatternImage(sample.imageUrl, sample.title, model.fixture, ContentScale.Fit)
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(sample.title, fontFamily = FontFamily.Serif, style = MaterialTheme.typography.titleLarge)
                                    Text(sample.caption)
                                }
                            }
                        }
                    } else {
                        Heading("Pattern matches")
                        Text("Compare construction details and technical drawings.")
                        FlowChoices {
                            focusLabels.filterKeys { state.availableRegions?.contains(it) != false &&
                                (!model.fixture || it in setOf("full_silhouette", "bodice_neckline")) }.forEach { (id, title) ->
                                FilterChip(selected = state.focus == id, enabled = canSearch,
                                    onClick = { model.refine(focus = id) }, label = { Text(title) })
                            }
                        }
                        OutlinedButton(onClick = { editor = true }, enabled = canSearch) { Text("Project filters") }
                        if (result.queryStatus != "ok") Text(if (result.queryStatus == "unsupported_category_v1")
                            "Full-garment search currently covers dresses and tops." else "Only part of the garment is visible.")
                        result.warnings.forEach { Text(it.replace('_', ' ').replaceFirstChar(Char::uppercase)) }
                        if (result.results.isEmpty()) Text("No patterns match these details.")
                        result.relaxationHints.forEach { hint -> TextButton(onClick = {
                            model.refine(filters = state.filters.relaxing(hint.facet))
                        }, enabled = canSearch) { Text(hint.label) } }
                        result.results.forEachIndexed { index, card ->
                            key(card.viewId) {
                                PatternCard(card, model.fixture) {
                                    if (model.fixture) preview = card else {
                                        val url = makerAddress(BuildConfig.API_ORIGIN, card, result.querySessionId, state.appliedFocus, index + 1)
                                        try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url.toString()))) }
                                        catch (_: ActivityNotFoundException) { model.report("No browser is available to open the maker’s site.") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (editor) FilterDialog(state.filters, { editor = false }) { editor = false; model.refine(filters = it) }
    if (linkDialog) LinkDialog(model.fixture, { linkDialog = false }) { linkDialog = false; model.start(Source.Link(it)) }
    preview?.let { card -> AlertDialog(onDismissRequest = { preview = null }, title = { Text(card.makerName) },
        text = { Text("${card.title}\n${card.viewLabel}\n${card.designerSizeLabel}\n\nThis sample maker is part of the offline demo.") },
        confirmButton = { TextButton(onClick = { preview = null }) { Text("Back to results") } }) }
}

@Composable private fun Heading(title: String, small: Boolean = false) =
    Text(title, fontFamily = FontFamily.Serif, style = if (small) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.headlineLarge,
        modifier = Modifier.semantics { heading() })

@Composable private fun PatternImage(path: String, description: String, fixture: Boolean, scale: ContentScale) {
    val src = if (fixture) "file:///android_asset/" + path.trimStart('/') else BuildConfig.API_ORIGIN.toHttpUrlOrNull()?.resolve(path)?.toString()
    var error by remember(src) { mutableStateOf(false) }
    if (error) Text("Image unavailable", Modifier.padding(12.dp)) else
        AsyncImage(model = src, contentDescription = description, contentScale = scale,
            modifier = Modifier.fillMaxWidth().height(180.dp).background(Color(0xfff1ece0)),
            onError = { error = true })
}

@Composable private fun PatternCard(card: Card, fixture: Boolean, visit: () -> Unit) {
    var selected by rememberSaveable(card.viewId) { mutableStateOf("Cover") }
    val images = listOfNotNull("Cover" to card.coverImageUrl, card.flatFrontImageUrl?.let { "Front" to it },
        card.flatBackImageUrl?.let { "Back" to it }).toMap()
    OutlinedCard(Modifier.fillMaxWidth()) {
        PatternImage(images[selected] ?: card.coverImageUrl, "${card.title}, $selected", fixture, ContentScale.Fit)
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (images.size > 1) FlowChoices {
                images.keys.forEach { FilterChip(selected = selected == it, onClick = { selected = it }, label = { Text(it) }) }
            }
            Text(card.makerName, style = MaterialTheme.typography.labelLarge)
            Heading(card.title, small = true)
            Text(card.viewLabel)
            card.priceCents?.let { cents ->
                val price = runCatching { NumberFormat.getCurrencyInstance().apply { currency = Currency.getInstance(card.currency) }.format(cents / 100.0) }.getOrNull()
                if (price != null) Text(price)
            }
            Text(card.designerSizeLabel)
            val bust = range(card.bustRangeIn)
            val hip = range(card.hipRangeIn)
            Text(listOfNotNull(bust?.let { "Bust $it" }, hip?.let { "Hip $it" }).joinToString(" · "))
            Text(listOf(card.substrateType.replaceFirstChar(Char::uppercase), skillLabels[card.skillLevel] ?: card.skillLevel,
                card.formats.joinToString(", ") { formatLabels[it] ?: it }).filter(String::isNotBlank).joinToString(" · "))
            if (card.matchedChips.isNotEmpty()) Text("Matched · " + card.matchedChips.joinToString(", ") { it.label })
            if (card.diffChips.isNotEmpty()) Text("Differences · " + card.diffChips.joinToString(", ") { it.label.removePrefix("Diff: ") })
            Button(onClick = visit) { Text("View pattern at ${card.makerName}") }
        }
    }
}

private fun range(values: List<Double?>): String? {
    val low = values.firstOrNull()
    val high = values.lastOrNull()
    fun print(value: Double) = NumberFormat.getNumberInstance().format(value)
    return when {
        low != null && high != null -> "${print(low)}–${print(high)}″"
        low != null -> "from ${print(low)}″"
        high != null -> "up to ${print(high)}″"
        else -> null
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun FlowChoices(content: @Composable FlowRowScope.() -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), content = content)
}

@Composable private fun LinkDialog(fixture: Boolean, close: () -> Unit, search: (String) -> Unit) {
    var link by remember { mutableStateOf("") }
    val valid = link.trim().toHttpUrlOrNull()?.let { it.isHttps && it.username.isEmpty() && it.password.isEmpty() } == true
    AlertDialog(onDismissRequest = close, title = { Text("Search an image link") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(link, { link = it }, label = { Text("Direct HTTPS image URL") }, singleLine = true,
                isError = link.isNotBlank() && !valid)
            if (link.isNotBlank() && !valid) Text("Use a public HTTPS image link without a username or password.")
            Text(if (fixture) "This demo uses sample matches and keeps the link on your phone."
                else "SeamLens retrieves the linked photo and uses Google Gemini to analyze its garment construction.")
        }
    }, confirmButton = { Button(onClick = { search(link.trim()) }, enabled = valid) { Text(if (fixture) "Show sample matches" else "Agree and search") } },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } })
}

@Composable private fun FilterDialog(current: Filters, close: () -> Unit, apply: (Filters) -> Unit) {
    var substrate by rememberSaveable { mutableStateOf(current.substrate) }
    var bust by rememberSaveable { mutableStateOf(current.userBustIn?.toString().orEmpty()) }
    var hip by rememberSaveable { mutableStateOf(current.userHipIn?.toString().orEmpty()) }
    var formats by rememberSaveable { mutableStateOf(ArrayList(current.formats)) }
    var skills by rememberSaveable { mutableStateOf(ArrayList(current.skills)) }
    fun toggle(values: List<String>, value: String) = ArrayList(if (value in values) values - value else values + value)
    fun valid(value: String) = value.isBlank() || value.toDoubleOrNull()?.let { it.isFinite() && it > 0 } == true
    AlertDialog(onDismissRequest = close, title = { Text("Project filters") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Fabric")
            FlowChoices { listOf("woven", "knit").forEach {
                FilterChip(selected = substrate == it, onClick = { substrate = if (substrate == it) null else it },
                    label = { Text(it.replaceFirstChar(Char::uppercase)) })
            } }
            OutlinedTextField(bust, { bust = it }, singleLine = true, isError = !valid(bust), label = { Text("Full bust (inches)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            OutlinedTextField(hip, { hip = it }, singleLine = true, isError = !valid(hip), label = { Text("Hip (inches)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            Text("Delivery format")
            FlowChoices { formatLabels.forEach { (id, label) ->
                FilterChip(selected = id in formats, onClick = { formats = toggle(formats, id) }, label = { Text(label) })
            } }
            Text("Skill level")
            FlowChoices { skillLabels.forEach { (id, label) ->
                FilterChip(selected = id in skills, onClick = { skills = toggle(skills, id) }, label = { Text(label) })
            } }
            TextButton(onClick = { substrate = null; bust = ""; hip = ""; formats = arrayListOf(); skills = arrayListOf() }) { Text("Clear filters") }
        }
    }, confirmButton = { Button(enabled = valid(bust) && valid(hip), onClick = {
        apply(Filters(substrate, bust.toDoubleOrNull(), hip.toDoubleOrNull(), formats, skills))
    }) { Text("Apply filters") } }, dismissButton = { TextButton(onClick = close) { Text("Cancel") } })
}
