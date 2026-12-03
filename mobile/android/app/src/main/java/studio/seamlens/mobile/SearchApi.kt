package studio.seamlens.mobile

import android.content.res.AssetManager
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

val wire = Json { ignoreUnknownKeys = true }

@Serializable data class Sample(val slug: String, val title: String, val caption: String, val imageUrl: String, val defaultFocusRegion: String)
@Serializable data class Chip(val label: String)
@Serializable data class Card(
    val patternId: String, val viewId: String, val viewLabel: String, val title: String, val makerName: String,
    val coverImageUrl: String, val flatFrontImageUrl: String? = null, val flatBackImageUrl: String? = null,
    val matchedSizeBandId: String, val priceCents: Int? = null, val currency: String,
    val bustRangeIn: List<Double>, val hipRangeIn: List<Double?>, val designerSizeLabel: String,
    val substrateType: String, val formats: List<String>, val skillLevel: String,
    val matchedChips: List<Chip>, val diffChips: List<Chip>
)
@Serializable data class Hint(val facet: String, val label: String)
@Serializable data class SearchResult(
    val querySessionId: String, val queryStatus: String, val warnings: List<String>,
    val results: List<Card>, val relaxationHints: List<Hint>
)
@Serializable data class Filters(
    val substrate: String? = null, val userBustIn: Double? = null, val userHipIn: Double? = null,
    val formats: List<String> = emptyList(), val skills: List<String> = emptyList()
) {
    fun relaxing(facet: String) = when (facet) {
        "substrate" -> copy(substrate = null)
        "userBustIn" -> copy(userBustIn = null)
        "userHipIn" -> copy(userHipIn = null)
        "formats" -> copy(formats = emptyList())
        "skills" -> copy(skills = emptyList())
        else -> this
    }
}
@Serializable data class ErrorBody(val code: String, val message: String, val availableFocusRegions: List<String>? = null)
class SearchError(val body: ErrorBody, val retryAfter: Long = 0) : IOException(body.message)

sealed interface Source {
    data class Silhouette(val slug: String) : Source
    data class Link(val address: String) : Source
    class Photo(val bytes: ByteArray, val cropped: Boolean) : Source
}

fun makerAddress(origin: String, card: Card, session: String, focus: String, rank: Int): HttpUrl =
    origin.toHttpUrl().newBuilder().addPathSegment("go").addPathSegment(card.patternId)
        .addQueryParameter("band", card.matchedSizeBandId).addQueryParameter("v", card.viewId)
        .addQueryParameter("q", session).addQueryParameter("region", focus)
        .addQueryParameter("pos", rank.toString()).build()

interface SearchApi {
    suspend fun gallery(): List<Sample>
    suspend fun analyze(source: Source, focus: String, filters: Filters): SearchResult
    suspend fun refine(session: String, focus: String, filters: Filters): SearchResult
}

class RemoteSearch(private val origin: String) : SearchApi {
    private val client = OkHttpClient.Builder().callTimeout(45, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false).build()
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private suspend fun request(path: String, body: RequestBody? = null): String {
        if (origin.isBlank()) throw SearchError(ErrorBody("CONFIGURATION", "Configure the API origin for this build."))
        val builder = Request.Builder().url(origin + path)
        if (body != null) builder.post(body)
        val call = client.newCall(builder.build())
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) {
                    try {
                        val content = response.use {
                            val data = it.body?.string().orEmpty()
                            if (!it.isSuccessful) {
                                val details = runCatching { wire.decodeFromString<ErrorBody>(data) }.getOrDefault(
                                    ErrorBody("SEARCH_FAILED", "Search is unavailable. Try again.")
                                )
                                throw SearchError(details, it.header("Retry-After")?.toLongOrNull() ?: 0)
                            }
                            data
                        }
                        continuation.resume(content)
                    } catch (e: Exception) { continuation.resumeWithException(e) }
                }
            })
        }
    }

    override suspend fun gallery(): List<Sample> = wire.decodeFromString(request("/api/v1/archetypes"))
    override suspend fun analyze(source: Source, focus: String, filters: Filters): SearchResult {
        val body = when (source) {
            is Source.Photo -> MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("file", "garment.jpg", source.bytes.toRequestBody("image/jpeg".toMediaType()))
                .addFormDataPart("filters", wire.encodeToString(filters))
                .addFormDataPart("focusRegion", focus)
                .apply { if (source.cropped) addFormDataPart("cropApplied", "true") }.build()
            else -> buildJsonObject {
                when (source) {
                    is Source.Link -> put("imageUrl", source.address)
                    is Source.Silhouette -> put("archetypeSlug", source.slug)
                    else -> error("Unexpected input")
                }
                put("focusRegion", focus)
                put("filters", wire.encodeToJsonElement(filters))
            }.toString().toRequestBody(jsonType)
        }
        return wire.decodeFromString(request("/api/v1/search/analyze", body))
    }

    override suspend fun refine(session: String, focus: String, filters: Filters): SearchResult {
        val body = buildJsonObject {
            put("querySessionId", session)
            put("focusRegion", focus)
            put("filters", wire.encodeToJsonElement(filters))
        }.toString().toRequestBody(jsonType)
        return wire.decodeFromString(request("/api/v1/search/query", body))
    }
}

class FixtureSearch(private val assets: AssetManager) : SearchApi {
    private suspend inline fun <reified T> read(name: String): T = withContext(Dispatchers.IO) {
        assets.open("$name.json").bufferedReader().use { wire.decodeFromString(it.readText()) }
    }
    override suspend fun gallery(): List<Sample> = read("gallery")
    override suspend fun analyze(source: Source, focus: String, filters: Filters): SearchResult =
        refine("", focus, filters)

    override suspend fun refine(session: String, focus: String, filters: Filters): SearchResult {
        val sample = read<SearchResult>(if (focus == "bodice_neckline") "refined" else "search")
        val cards = sample.results.filter { card ->
            (filters.substrate == null || card.substrateType in listOf(filters.substrate, "both")) &&
                (filters.userBustIn == null || filters.userBustIn in card.bustRangeIn.first()..card.bustRangeIn.last()) &&
                (filters.userHipIn == null || card.hipRangeIn.filterNotNull().let {
                    it.isEmpty() || filters.userHipIn in it.first()..it.last()
                }) &&
                (filters.skills.isEmpty() || card.skillLevel in filters.skills) &&
                (filters.formats.isEmpty() || card.formats.any { it in filters.formats })
        }
        return sample.copy(results = cards)
    }
}

val focusLabels = linkedMapOf("full_silhouette" to "Full silhouette", "bodice_neckline" to "Bodice and neckline",
    "sleeves_armscye" to "Sleeves and armholes", "skirt_hemline" to "Skirt and hem")
val formatLabels = linkedMapOf("pdf_a4_letter" to "Home-print PDF", "pdf_a0" to "Copyshop PDF",
    "projector" to "Projector", "paper_envelope" to "Paper")
val skillLabels = linkedMapOf("confident_beginner" to "Confident beginner", "intermediate" to "Intermediate",
    "advanced_couture" to "Advanced couture")
