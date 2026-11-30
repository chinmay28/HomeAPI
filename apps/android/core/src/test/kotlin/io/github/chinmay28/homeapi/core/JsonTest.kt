package io.github.chinmay28.homeapi.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class JsonTest {
    @Test
    fun acceptsWhatGoAccepts() {
        for (ok in listOf("{}", "[]", "{\"a\":1}", " [1, -2.5e3, true, false, null, \"x\\u00e9\\n\"] ", "{\"a\":{\"b\":[{}]}}", "0", "\"s\"")) {
            assertNotNull(ok, Json.parseOrNull(ok))
        }
    }

    @Test
    fun rejectsWhatOrgJsonWouldForgive() {
        for (bad in listOf("{'a':1}", "{a:1}", "[1,]", "{\"a\":1,}", "[01]", "[1.]", "[.5]", "[+1]", "{\"a\":1} x", "", "[\"\t\"]", "{\"a\"}", "[NaN]")) {
            assertNull(bad, Json.parseOrNull(bad))
        }
    }

    @Test
    fun keepsKeyOrderAndNumberSpelling() {
        val text = """{"z":1.50,"a":[1e2,{"m":null}]}"""
        assertEquals(text, Json.parse(text).compact())
        assertEquals("{\n  \"z\": 1.50,\n  \"a\": [\n    1e2,\n    {\n      \"m\": null\n    }\n  ]\n}", Json.parse(text).pretty())
    }

    @Test
    fun emptyContainersStayOnOneLine() {
        assertEquals("{\n  \"a\": [],\n  \"b\": {}\n}", Json.parse("""{"a":[],"b":{}}""").pretty())
    }

    @Test
    fun escapesLikeJsonStringify() {
        assertEquals("\"a\\\"b\\\\c\\nd\\u0001é</>\"", Json.quote("a\"b\\c\nd\u0001é</>"))
        assertEquals("a\"b\\c\nd\u0001é", (Json.parse(Json.quote("a\"b\\c\nd\u0001é")) as Json.Str).value)
    }

    @Test
    fun fieldsMatchAsGoMatchesThem() {
        val o = Json.parse("""{"Key":"loose","key":"exact"}""") as Json.Obj
        assertEquals(Json.Str("exact"), o["key"])
        assertEquals(Json.Str("loose"), (Json.parse("""{"KEY":"loose"}""") as Json.Obj)["key"])
    }
}
