package io.github.chinmay28.homeapi.core

import java.io.File

/** The server's own test fixtures, read from the repository the app is built in. */
object Fixtures {
    fun repoFile(path: String): File? =
        generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, path) }
            .firstOrNull { it.isFile }

    /** internal/db/testdata/mattn-go-sqlite3.json, or null outside the repository. */
    fun mattn(): Json.Obj? = repoFile("internal/db/testdata/mattn-go-sqlite3.json")?.let { Json.parse(it.readText()) as Json.Obj }
}
