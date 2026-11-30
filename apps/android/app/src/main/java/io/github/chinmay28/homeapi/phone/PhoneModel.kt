package io.github.chinmay28.homeapi.phone

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.chinmay28.homeapi.EntryWidgetProvider
import io.github.chinmay28.homeapi.core.FeaturedStats
import io.github.chinmay28.homeapi.core.HomeApi
import io.github.chinmay28.homeapi.data.PhoneData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What the native screens share: the phone's [HomeApi], run off the main
 * thread, and a revision that moves with every write so each screen reads
 * again. The decisions are all [HomeApi]'s; nothing is decided here.
 */
class PhoneModel(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Bumped after every write; screens key their reads on it. */
    var revision by mutableIntStateOf(0)
        private set

    suspend fun <T> read(block: HomeApi.() -> T): T = withContext(Dispatchers.IO) { PhoneData.api(app).block() }

    suspend fun <T> write(block: HomeApi.() -> T): T {
        val result = withContext(Dispatchers.IO) { PhoneData.api(app).block() }
        revision++
        // A widget may show what just changed.
        EntryWidgetProvider.refreshAll(app)
        return result
    }

    // --- per-device view settings, as the web GUI keeps them in localStorage ---

    var theme by mutableStateOf(runCatching { ThemePref.valueOf(prefs.getString(KEY_THEME, null) ?: "") }.getOrDefault(ThemePref.SYSTEM))
        private set

    fun chooseTheme(t: ThemePref) {
        theme = t
        prefs.edit().putString(KEY_THEME, t.name).apply()
    }

    var featured by mutableStateOf(FeaturedStats.read(prefs.getString(KEY_FEATURED, null)))
        private set

    fun feature(ids: List<String>) {
        featured = ids
        prefs.edit().putString(KEY_FEATURED, FeaturedStats.write(ids)).apply()
    }

    fun resetFeatured() {
        featured = FeaturedStats.DEFAULT
        prefs.edit().remove(KEY_FEATURED).apply()
    }

    private companion object {
        const val PREFS = "native_ui"
        const val KEY_THEME = "homeapi.theme"
        const val KEY_FEATURED = "homeapi.featuredStats"
    }
}
