package io.github.chinmay28.homeapi.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

/** The phone's own HomeAPI data: one table, in the app's private storage. */
@Database(entities = [EntryRow::class], version = 1, exportSchema = true)
abstract class HomeApiDatabase : RoomDatabase() {
    abstract fun entries(): EntryDao

    companion object {
        const val FILE = "homeapi-native.db"

        fun open(context: Context): HomeApiDatabase =
            Room.databaseBuilder(context.applicationContext, HomeApiDatabase::class.java, FILE).build()
    }
}
