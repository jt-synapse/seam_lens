package studio.seamlens.mobile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString

data class Screen(
    val gallery: List<Sample> = emptyList(), val loadingGallery: Boolean = false,
    val galleryError: String? = null, val result: SearchResult? = null,
    val appliedFocus: String = "full_silhouette", val focus: String = "full_silhouette",
    val appliedFilters: Filters = Filters(), val filters: Filters = Filters(),
    val loading: Boolean = false, val message: String? = null,
    val availableRegions: List<String>? = null, val waitSeconds: Long = 0
)

class DiscoveryModel(
    private val saved: SavedStateHandle, private val api: SearchApi, val fixture: Boolean
) : ViewModel() {
    private val mutable = MutableStateFlow(Screen())
    val state = mutable.asStateFlow()
    private var work: Job? = null
    private var timer: Job? = null
    private var source: Source? = saved.get<String>("sample")?.let(Source::Silhouette)

    init {
        gallery()
        saved.get<String>("session")?.let { session ->
            val focus = saved.get<String>("focus") ?: "full_silhouette"
            val filters = saved.get<String>("filters")?.let { wire.decodeFromString<Filters>(it) } ?: Filters()
            fetch(null, session, focus, filters)
        }
    }

    fun gallery() {
        if (mutable.value.loadingGallery || mutable.value.waitSeconds > 0) return
        mutable.update { it.copy(loadingGallery = true, galleryError = null) }
        viewModelScope.launch {
            try {
                val entries = api.gallery()
                mutable.update { it.copy(gallery = entries, loadingGallery = false) }
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                if (error is SearchError && error.body.code == "RATE_LIMITED") cooldown(error.retryAfter)
                mutable.update { it.copy(loadingGallery = false, galleryError = (error as? SearchError)?.body?.message
                    ?: "Couldn’t load sample silhouettes. Check your connection and retry.") }
            }
        }
    }

    fun start(input: Source, focus: String = "full_silhouette") = fetch(input, null, focus, Filters())
    fun refine(focus: String = mutable.value.focus, filters: Filters = mutable.value.filters) {
        mutable.value.result?.let { fetch(null, it.querySessionId, focus, filters) }
    }

    fun back() {
        work?.cancel()
        source = null
        for (key in listOf("session", "sample", "focus", "filters", "recovered")) saved.remove<Any>(key)
        mutable.update { Screen(gallery = it.gallery, loadingGallery = it.loadingGallery,
            galleryError = it.galleryError, waitSeconds = it.waitSeconds) }
    }
    fun report(message: String?) { mutable.update { it.copy(message = message) } }

    private fun cooldown(seconds: Long) {
        timer?.cancel()
        timer = viewModelScope.launch {
            for (remaining in seconds.coerceIn(1, 86400) downTo 1) {
                mutable.update { it.copy(waitSeconds = remaining) }
                delay(1000)
            }
            mutable.update { it.copy(waitSeconds = 0) }
        }
    }

    private fun fetch(newSource: Source?, session: String?, focus: String, filters: Filters) {
        if (mutable.value.waitSeconds > 0) return
        work?.cancel()
        mutable.update { it.copy(loading = true, message = null, focus = focus, filters = filters) }
        work = viewModelScope.launch {
            try {
                var effectiveFocus = focus
                val response = if (newSource != null) try {
                    api.analyze(newSource, focus, filters)
                } catch (error: SearchError) {
                    val fallback = error.body.availableFocusRegions?.firstOrNull { it != focus && it in focusLabels }
                    if (newSource !is Source.Silhouette || error.body.code != "REGION_UNAVAILABLE" || fallback == null) throw error
                    effectiveFocus = fallback
                    api.analyze(newSource, fallback, filters)
                } else try {
                    api.refine(requireNotNull(session), focus, filters)
                } catch (error: SearchError) {
                    if (error.body.code != "SESSION_EXPIRED") throw error
                    val retained = source ?: throw error
                    if (saved.get<Boolean>("recovered") == true) throw error
                    saved["recovered"] = true
                    api.analyze(retained, focus, filters)
                }
                if (newSource != null) {
                    source = newSource
                    saved["recovered"] = false
                }
                saved["session"] = response.querySessionId
                saved["sample"] = (source as? Source.Silhouette)?.slug
                saved["focus"] = effectiveFocus
                saved["filters"] = wire.encodeToString(filters)
                mutable.update { it.copy(result = response, loading = false, focus = effectiveFocus, appliedFocus = effectiveFocus,
                    appliedFilters = filters, availableRegions = if (newSource == null) it.availableRegions else null) }
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) {
                val failure = error as? SearchError
                if (failure?.body?.code == "RATE_LIMITED") cooldown(failure.retryAfter)
                val message = when (failure?.body?.code) {
                    "SESSION_EXPIRED" -> "This session expired. Choose the photo or sample again."
                    "BUDGET_EXCEEDED" -> "Today’s photo analysis budget is used. Choose a sample or refine an existing search."
                    "ARCHETYPE_UNAVAILABLE" -> "This sample was withdrawn. Choose another silhouette."
                    else -> failure?.body?.message ?: "Search did not finish. Check the connection and try again."
                }
                if (failure?.body?.code == "ARCHETYPE_UNAVAILABLE") gallery()
                mutable.update { it.copy(loading = false, message = message, focus = it.appliedFocus,
                    filters = it.appliedFilters, availableRegions = failure?.body?.availableFocusRegions ?: it.availableRegions) }
            }
        }
    }
}
