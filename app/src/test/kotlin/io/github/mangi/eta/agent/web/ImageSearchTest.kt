package io.github.mangi.eta.agent.web

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageSearchTest {
    @Test
    fun genericAndAnimeRequestsBothUseCommonsWhenPixivIsDisabled() {
        for (request in listOf("找大熊猫照片", "找二次元风格的大熊猫")) {
            val outcome = ImageSearch.execute(
                JSONObject().put("query", "大熊猫").put("commons_query", "giant panda"),
                pixivEnabled = false,
                pixivSearch = { error("Disabled Pixiv should never be called") },
                commonsSearch = { query, _ ->
                    assertEquals("giant panda", query)
                    listOf(commonsWork)
                },
                webSearch = { error("The image index already returned a picture") },
                requestText = request,
            )
            assertTrue(JSONObject(outcome.content).getBoolean("ok"))
            assertEquals(listOf(commonsWork), decode(outcome).works)
        }
    }

    @Test
    fun explicitPixivRemainsStrictAndProvidesAnOptionalOtherSitesLink() {
        val outcome = ImageSearch.execute(
            JSONObject().put("query", "pixiv: レム"), pixivEnabled = false,
            pixivSearch = { error("Disabled Pixiv should never be called") },
            commonsSearch = { _, _ -> error("This request was explicitly limited to Pixiv") },
            webSearch = { error("No automatic fallback") },
        )
        assertFalse(JSONObject(outcome.content).getBoolean("ok"))
        val result = decode(outcome)
        assertEquals("レム", result.query)
        assertEquals("pixiv_disabled", result.notice)
        assertNotNull(result.otherSourcesUrl)
    }

    @Test
    fun pixivPreferenceOnlyUsesTheOtherSourceForMissingResults() {
        val original = ImageSearchWork("123", "Miku", "Artist", "https://i.pximg.net/miku.jpg", 1)
        val args = JSONObject().put("query", "初音未来同人图")
            .put("pixiv_query", "初音ミク").put("max_results", 2)
        val outcome = ImageSearch.execute(
            args, pixivEnabled = true,
            pixivSearch = { tag ->
                assertEquals("初音ミク", tag)
                AgentModelClient.ToolResult("""{"ok":true}""", command = ImageSearchResult(tag, works = listOf(original)).encode())
            },
            commonsSearch = { _, limit ->
                assertEquals(1, limit)
                listOf(commonsWork)
            },
            webSearch = null,
        )
        assertEquals(listOf(original, commonsWork), decode(outcome).works)
    }

    @Test
    fun commonsStaysDefaultEvenIfModelTriesPixivForAnOrdinaryPhoto() {
        val outcome = ImageSearch.execute(
            JSONObject().put("query", "site:pixiv.net giant panda anime").put("source", "pixiv"),
            pixivEnabled = true,
            pixivSearch = { error("Model search terms cannot opt an ordinary request into Pixiv") },
            commonsSearch = { query, _ ->
                assertEquals("giant panda anime", query)
                listOf(commonsWork)
            },
            webSearch = null,
            requestText = "帮我搜几张大熊猫照片",
        )
        assertEquals(listOf(commonsWork), decode(outcome).works)
    }

    @Test
    fun theUsersAnimeAndPixivResourceTermsRouteToPixivFromDefaultToolArguments() {
        val work = ImageSearchWork("123", "Miku", "Artist", "https://i.pximg.net/miku.jpg", 1)
        for (request in listOf("找几张二次元图片", "搜1000users入り的初音插画", "请用P站搜一下", "请用Pixiv搜图")) {
            val outcome = ImageSearch.execute(
                JSONObject().put("query", "初音ミク").put("max_results", 1),
                pixivEnabled = true,
                pixivSearch = { tag ->
                    assertEquals("初音ミク", tag)
                    AgentModelClient.ToolResult("""{"ok":true}""",
                        command = ImageSearchResult(tag, works = listOf(work)).encode())
                },
                commonsSearch = { _, _ -> error("Pixiv had the requested result") },
                webSearch = null,
                requestText = request,
            )
            assertEquals(listOf(work), decode(outcome).works)
        }
    }

    @Test
    fun officialAndExplicitNoPixivRequestsUseCommonsWithPixivEnabled() {
        for (request in listOf("找二次元游戏的官方立绘", "不要用 Pixiv，找动漫同人插画")) {
            val outcome = ImageSearch.execute(
                JSONObject().put("query", "初音ミク").put("source", "pixiv"),
                pixivEnabled = true,
                pixivSearch = { error("The user asked for official material or excluded Pixiv") },
                commonsSearch = { _, _ -> listOf(commonsWork) },
                webSearch = null,
                requestText = request,
            )
            assertEquals(listOf(commonsWork), decode(outcome).works)
        }
    }

    @Test
    fun bareCharacterNamesUseCanonicalPixivTagsWithoutModelRoutingHints() {
        val cases = listOf(
            Triple("搜几张胡桃的图", "胡桃(原神)", "フータオ"),
            Triple("找胡桃图片", "胡桃（原神）", "フータオ"),
            Triple("找初音未来壁纸", "初音未来", "初音ミク"),
        )
        for ((request, query, tag) in cases) {
            val outcome = ImageSearch.execute(
                JSONObject().put("query", query).put("max_results", 1), pixivEnabled = true,
                pixivSearch = { actual ->
                    assertEquals(tag, actual)
                    pixivResult(actual, listOf(characterWork))
                },
                commonsSearch = { _, _ -> error("Pixiv already returned the requested work") },
                webSearch = null, requestText = request,
            )
            assertEquals(listOf(characterWork), decode(outcome).works)
            assertEquals("found", JSONObject(outcome.content).getString("pixiv_status"))
        }
    }

    @Test
    fun characterClassificationSupportsOtherNamesAndKeepsExplicitSourceRestrictions() {
        val args = JSONObject().put("subject_type", "acg_character").put("query", "甘雨").put("max_results", 1)
        val match = ImageSearch.execute(args, true, { pixivResult(it, listOf(characterWork)) },
            { _, _ -> error("Identified fictional characters should use Pixiv") }, null, "帮我找甘雨的图")
        assertEquals(listOf(characterWork), decode(match).works)

        for (request in listOf("帮我找胡桃官方立绘", "不要用P站，找胡桃的同人图", "帮我搜熊猫照片")) {
            val outcome = ImageSearch.execute(args, true, { error("Source restriction takes precedence") },
                { _, _ -> listOf(commonsWork) }, null, request)
            assertEquals(listOf(commonsWork), decode(outcome).works)
        }
        for (request in listOf("给我看胡桃木纹理", "找胡桃的果实图片")) {
            val outcome = ImageSearch.execute(JSONObject().put("query", request), true,
                { error("A walnut is unrelated to the character") }, { _, _ -> listOf(commonsWork) }, null, request)
            assertEquals(listOf(commonsWork), decode(outcome).works)
        }
    }

    @Test
    fun anEmptyQualifiedTagRetriesOnceWithoutDroppingTheFranchise() {
        val tags = mutableListOf<String>()
        val outcome = ImageSearch.execute(
            JSONObject().put("query", "甘雨(原神)").put("max_results", 1), pixivEnabled = true,
            pixivSearch = { tag ->
                tags += tag
                pixivResult(tag, if (tags.size == 2) listOf(characterWork) else emptyList())
            },
            commonsSearch = { _, _ -> error("The second Pixiv tag returned a work") },
            webSearch = null, requestText = "请用P站搜甘雨",
        )
        assertEquals(listOf("甘雨(原神)", "甘雨 原神"), tags)
        assertEquals(listOf(characterWork), decode(outcome).works)
    }

    @Test
    fun fallbackLinksReportWhetherPixivWasSkippedEmptyOrFailed() {
        val args = JSONObject().put("query", "胡桃").put("pixiv_query", "胡桃(原神)")
        val failure = AgentModelClient.ToolResult("""{"ok":false,"code":"PIXIV_INVALID_RESPONSE"}""")
        val search: (JSONObject) -> String = {
            """{"ok":true,"results":[{"title":"Images","url":"https://example.org/images"}]}"""
        }
        val cases = listOf(
            Triple("找一张树的图", "not_requested", { _: String -> error("Pixiv should not be called") }),
            Triple("找胡桃的图", "empty", { tag: String -> pixivResult(tag, emptyList()) }),
            Triple("找胡桃的图", "failed", { _: String -> failure }),
        )
        for ((request, status, pixiv) in cases) {
            val outcome = ImageSearch.execute(args, true, pixiv, { _, _ -> emptyList() }, search, request)
            val content = JSONObject(outcome.content)
            assertEquals("links", content.getString("code"))
            assertEquals(status, content.getString("pixiv_status"))
            assertEquals(if (status == "failed") "PIXIV_INVALID_RESPONSE" else "", content.optString("pixiv_error"))
        }
    }

    @Test
    fun sourceSpecificSearchReturnsOnlyMatchingSiteLinksAndNeverPixiv() {
        fun result(title: String, url: String) = JSONObject().put("title", title).put("url", url)
        val response = ImageSearch.execute(
            JSONObject().put("query", "official image site:example.org"),
            pixivEnabled = false,
            pixivSearch = { error("Pixiv should never be called") },
            commonsSearch = { _, _ -> error("Commons should never be called for another specified site") },
            webSearch = { args ->
                assertTrue(args.getString("query").contains("-site:pixiv.net"))
                JSONObject().put("ok", true).put("results", JSONArray()
                    .put(result("Official", "https://www.example.org/image"))
                    .put(result("Pixiv", "https://www.pixiv.net/artworks/432"))
                    .put(result("Other", "https://other.example/image"))).toString()
            },
        )
        assertEquals(listOf(ImageSearchLink("Official", "https://www.example.org/image")), decode(response).links)
    }

    @Test
    fun commonsResultsKeepVerifiedSourceAndThumbnailUrlsAndAttribution() {
        val file = JSONObject("""{
            "pageid":123,"title":"File:Giant panda.jpg","index":1,
            "imageinfo":[{"mime":"image/jpeg","thumburl":"https://thumb.wikimedia.org/example.jpg?utm_source=commons.wikimedia.org",
            "descriptionurl":"https://commons.wikimedia.org/wiki/File:Giant_panda.jpg","thumbwidth":500,"thumbheight":333,
            "extmetadata":{"Artist":{"value":"<a>Photographer</a>"},"LicenseShortName":{"value":"CC BY 4.0"}}}]
            }""")
        val result = ImageSearch.parseCommons(JSONObject().put("query", JSONObject().put("pages", JSONArray().put(file))), 1)
            .single()
        assertEquals("https://thumb.wikimedia.org/example.jpg", result.thumbnail)
        assertEquals("https://commons.wikimedia.org/wiki/File:Giant_panda.jpg", result.artworkUrl)
        assertEquals("Photographer", result.artist)
        assertEquals("CC BY 4.0", result.license)
    }

    private fun decode(outcome: AgentModelClient.ToolResult) = requireNotNull(ImageSearchResult.decode(outcome.command))

    private fun pixivResult(tag: String, works: List<ImageSearchWork>) =
        AgentModelClient.ToolResult("""{"ok":true}""", command = ImageSearchResult(tag, works = works).encode())

    private val characterWork = ImageSearchWork("123", "Character", "Artist", "https://i.pximg.net/123.jpg", 1)

    private val commonsWork = ImageSearchWork(
        "commons:1", "Giant panda", "", "https://thumb.wikimedia.org/panda.jpg", 1,
        sourceUrl = "https://commons.wikimedia.org/wiki/File:Panda.jpg",
    )
}
