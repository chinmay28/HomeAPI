package io.github.chinmay28.homeapi.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The value rules. The first two tests are internal/api/compat_test.go's
 * TestValueEncodingContract and TestInputValueDecoding, case for case; the
 * rest are frontend/src/api.test.js's for isJSONText, formatJSONText,
 * readableValue and previewValue.
 */
class EntryValueTest {
    @Test
    fun valueEncodingContract() {
        val wrapped = listOf("San Jose", "72", "true", "", "  hello  ")
        for (stored in wrapped) {
            assertEquals(stored, "{\"data\":${Json.quote(stored)}}", EntryValue.toApiValue(stored))
        }
        val embedded = listOf("""{"lat":37.3,"lon":-121.9}""", """["a","b","c"]""", """{"a":{"b":1}}""")
        for (stored in embedded) {
            assertEquals(stored, stored, EntryValue.toApiValue(stored))
        }
        // Surrounding whitespace is not part of the embedded value.
        assertEquals("""{"a":1}""", EntryValue.toApiValue("  {\"a\": 1}\n"))
        // Something that only looks like JSON is text.
        assertEquals("""{"data":"{\"a\":"}""", EntryValue.toApiValue("{\"a\":"))
    }

    @Test
    fun inputValueDecoding() {
        assertEquals("San Jose", EntryValue.fromApiValue("\"San Jose\""))
        assertEquals("", EntryValue.fromApiValue("\"\""))
        assertEquals("""{"lat":37.3}""", EntryValue.fromApiValue("""{"lat":37.3}"""))
        assertEquals("""["a","b"]""", EntryValue.fromApiValue("""["a","b"]"""))
        assertEquals("72", EntryValue.fromApiValue("\"72\""))
        assertEquals("", EntryValue.fromApiValue(null))
    }

    @Test
    fun isJsonRecognisesObjectsAndArraysOnly() {
        assertTrue(EntryValue.isJson("""{"a":1}"""))
        assertTrue(EntryValue.isJson("[1,2]"))
        assertTrue(EntryValue.isJson("{\n  \"a\": 1\n}"))
        assertFalse(EntryValue.isJson("San Jose"))
        assertFalse(EntryValue.isJson("42")) // a bare number is stored as text
        assertFalse(EntryValue.isJson("{\"a\":"))
        assertFalse(EntryValue.isJson(""))
    }

    @Test
    fun formatJson() {
        assertEquals("{\n  \"a\": 1\n}", EntryValue.formatJson("""{"a":1}"""))
        assertNull(EntryValue.formatJson("San Jose"))
    }

    @Test
    fun readable() {
        val stored = "{\n    \"lat\": 37.3,\n    \"lon\": -121.9\n}"
        assertEquals(stored, EntryValue.readable(stored))
        assertEquals("{\n  \"lat\": 37.3\n}", EntryValue.readable("""{"lat":37.3}"""))
        assertEquals("milk\neggs", EntryValue.readable("milk\neggs"))
    }

    @Test
    fun preview() {
        assertEquals("{ \"a\": 1 }", EntryValue.preview("{\n  \"a\": 1\n}"))
        assertEquals("San Jose", EntryValue.preview("San Jose"))
    }
}
