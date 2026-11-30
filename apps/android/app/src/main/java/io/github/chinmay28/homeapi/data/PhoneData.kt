package io.github.chinmay28.homeapi.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import io.github.chinmay28.homeapi.core.HomeApi
import io.github.chinmay28.homeapi.core.LegacyImport
import java.io.File
import java.time.Instant

/**
 * HomeAPI on this phone: the one database and the one [HomeApi] over it,
 * shared by the native screens and the widget.
 */
object PhoneData {
    @Volatile
    private var api: HomeApi? = null

    /** Opens the database on first use (call off the main thread). */
    fun api(context: Context): HomeApi = api ?: synchronized(this) {
        api ?: run {
            val app = context.applicationContext
            val store = RoomEntryStore(HomeApiDatabase.open(app))
            carryOverFullStack(app, store)
            HomeApi(store).also { api = it }
        }
    }

    /** The old full-stack mode's database: the `homeapi` server's own file. */
    fun legacyFile(context: Context) = File(context.filesDir, "homeapi/homeapi.db")

    private const val PREFS = "phone_data"
    private const val KEY_LEGACY_DONE = "legacy_imported"

    /**
     * The first time the native mode opens, the entries the old full-stack
     * server kept on this phone are copied in (see [LegacyImport]). The old
     * file stays where it is.
     */
    private fun carryOverFullStack(context: Context, store: RoomEntryStore) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val file = legacyFile(context)
        val done = prefs.getBoolean(KEY_LEGACY_DONE, false)
        if (!LegacyImport.shouldRun(done, file.isFile, store.count(io.github.chinmay28.homeapi.core.EntryFilter()) == 0)) {
            if (!done && file.isFile) prefs.edit().putBoolean(KEY_LEGACY_DONE, true).apply()
            return
        }
        try {
            val rows = ArrayList<LegacyImport.Row>()
            // Read-write only so SQLite can read a WAL the server left behind;
            // nothing is written to the rows.
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                db.rawQuery(
                    "SELECT id, category, key, value, CAST(created_at AS TEXT), CAST(updated_at AS TEXT) FROM entries ORDER BY id",
                    null,
                ).use { c ->
                    while (c.moveToNext()) {
                        rows += LegacyImport.Row(c.getLong(0), c.getString(1) ?: "", c.getString(2) ?: "", c.getString(3) ?: "", c.getString(4), c.getString(5))
                    }
                }
            }
            val n = LegacyImport.copy(store, rows, Instant.now())
            Log.i("HomeAPI", "carried $n entries over from ${file.path}")
            prefs.edit().putBoolean(KEY_LEGACY_DONE, true).apply()
        } catch (e: Exception) {
            // Left for the next start rather than marked done: the file is still there.
            Log.w("HomeAPI", "could not read ${file.path}", e)
        }
    }
}
