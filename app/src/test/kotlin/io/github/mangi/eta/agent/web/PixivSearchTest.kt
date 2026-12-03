package io.github.mangi.eta.agent.web

import io.github.mangi.eta.agent.model.catalog.AgentToolCatalog
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PixivSearchTest {
    @Test
    fun mergesPopularWorksWithoutDuplicatesAndPreservesCardData() {
        val result = PixivSearch.parse("初音ミク", response(
            permanent = JSONArray().put(work("1").put("width", 1600).put("height", 1000))
                .put(work("2").put("xRestrict", 1)),
            recent = JSONArray().put(work("1")).put(work("3")).put(work("4").put("isMasked", true)),
            ordinary = JSONArray().put(work("3")).put(work("5")).put(work("6").put("xRestrict", 1)),
        ))
        assertTrue(result.popular)
        assertEquals(listOf("1", "3", "5"), result.works.map(ImageSearchWork::id))
        assertEquals("https://www.pixiv.net/artworks/1", result.works.first().artworkUrl)
        assertTrue(result.works.first().thumbnail.endsWith("_master1200.jpg"))
        assertEquals(1.6f, requireNotNull(result.works.first().aspectRatio), 0f)
        assertNull(result.works.last().aspectRatio)
        assertEquals(result, ImageSearchResult.decode(result.encode()))
    }

    @Test
    fun fallsBackToValidPublicImagesAndCapsThePayload() {
        val ordinary = JSONArray().put(work("100").put("url", "https://i.pximg.net.example.org/test.jpg"))
        repeat(28) { ordinary.put(work((it + 1).toString())) }
        val result = PixivSearch.parse("test", response(ordinary = ordinary))
        assertFalse(result.popular)
        assertEquals(24, result.works.size)
        assertEquals("1", result.works.first().id)
    }

    @Test(expected = JSONException::class)
    fun rejectsInvalidRemoteResponse() {
        PixivSearch.parse("test", JSONObject().put("error", true))
    }

    @Test
    fun genericImageSearchIsIndependentOfThePixivSwitchAndHostedWebSearch() {
        fun names(browser: Boolean, disabled: Set<String> = emptySet()): List<String> {
            val tools = AgentToolCatalog.build(terminalTools = false, browserTools = browser,
                localWebSearch = false, disabledTools = disabled)
            return (0 until tools.length()).map { tools.getJSONObject(it).getJSONObject("function").getString("name") }
        }
        assertTrue(ImageSearch.TOOL_NAME in names(true))
        assertFalse(ImageSearch.TOOL_NAME in names(false))
        assertTrue(ImageSearch.TOOL_NAME in names(true, setOf(PixivSearch.TOOL_NAME)))
        assertFalse(ImageSearch.TOOL_NAME in names(true, setOf(ImageSearch.TOOL_NAME)))
    }

    private fun work(id: String): JSONObject = JSONObject().put("id", id).put("title", "Title $id")
        .put("userName", "Artist").put("xRestrict", 0).put("illustType", 0).put("pageCount", 2)
        .put("url", "https://i.pximg.net/c/250x250_80_a2/img-master/img/${id}_p0_square1200.jpg")

    private fun response(
        permanent: JSONArray = JSONArray(),
        recent: JSONArray = JSONArray(),
        ordinary: JSONArray = JSONArray(),
    ) = JSONObject().put("body", JSONObject()
        .put("popular", JSONObject().put("permanent", permanent).put("recent", recent))
        .put("illust", JSONObject().put("data", ordinary)))
}
