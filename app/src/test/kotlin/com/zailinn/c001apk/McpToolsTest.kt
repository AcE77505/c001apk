package com.zailinn.c001apk

import com.zailinn.c001apk.core.net.CoolapkClient
import com.zailinn.c001apk.core.net.CoolapkHeaders
import com.zailinn.c001apk.core.net.CoolapkRepository
import com.zailinn.c001apk.core.net.SessionState
import com.zailinn.c001apk.core.protocol.ProtocolParams
import com.zailinn.c001apk.mcp.McpHttpServer
import com.zailinn.c001apk.mcp.McpTools
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpToolsTest {
    private data class Harness(val server: McpHttpServer, val requests: MutableList<Request>)

    private fun server(response: (Request) -> String = { """{"data":[]}""" }): Harness {
        val requests = mutableListOf<Request>()
        val session = SessionState()
        val transport = Interceptor { chain ->
            val request = chain.request()
            requests += request
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(response(request).toResponseBody("application/json".toMediaType()))
                .build()
        }
        val client = CoolapkClient(
            session,
            CoolapkHeaders(session, { ProtocolParams.generate() }),
            transport = transport,
        )
        return Harness(McpHttpServer(McpTools(CoolapkRepository(client))), requests)
    }

    private suspend fun call(server: McpHttpServer, name: String, arguments: String): JsonObject =
        server.dispatch(
            Json.parseToJsonElement(
                """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"$name","arguments":$arguments}}""",
            ).jsonObject,
        )!!["result"]!!.jsonObject

    @Test
    fun initializesAndListsDescriptiveReadOnlyTools() = runBlocking {
        val server = server().server
        val initialized = server.dispatch(
            Json.parseToJsonElement(
                """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26"}}""",
            ).jsonObject,
        )!!
        assertEquals(
            "2025-03-26",
            initialized["result"]!!.jsonObject["protocolVersion"]!!.jsonPrimitive.content,
        )

        val listed = server.dispatch(
            Json.parseToJsonElement("""{"jsonrpc":"2.0","id":2,"method":"tools/list"}""").jsonObject,
        )!!
        val definitions = listed["result"]!!.jsonObject["tools"]!!.jsonArray
        val names = definitions.map { it.jsonObject["name"]!!.jsonPrimitive.content }.toSet()
        assertEquals(
            setOf("get_post", "get_comments", "get_user", "list_user_posts", "get_topic", "list_topic_posts", "search_content"),
            names,
        )
        val search = definitions.single { it.jsonObject["name"]!!.jsonPrimitive.content == "search_content" }.jsonObject
        val properties = search["inputSchema"]!!.jsonObject["properties"]!!.jsonObject
        val category = properties["category"]!!.jsonObject
        val feedTypes = properties["feed_type"]!!.jsonObject["enum"]!!.jsonArray
            .map { it.jsonPrimitive.content }
        assertTrue(category["enum"] is JsonArray)
        assertTrue("article" in feedTypes)
        assertTrue("video" in feedTypes)
    }

    @Test
    fun postToolReturnsOriginalContentAndExplicitImageLinks() = runBlocking {
        val harness = server {
            """{"data":{"id":"91","entityType":"feed","message":"正文","picArr":["https://image.coolapk.com/a.jpg"],"irrelevant_blob":"large raw data"}}"""
        }
        val result = call(harness.server, "get_post", """{"post_id":"91"}""")
        assertFalse(result["isError"]!!.jsonPrimitive.content.toBoolean())
        val structured = result["structuredContent"]!!.jsonObject
        assertEquals("正文", structured["message"]!!.jsonPrimitive.content)
        assertEquals(
            "https://image.coolapk.com/a.jpg",
            structured["image_urls"]!!.jsonArray.single().jsonPrimitive.content,
        )
        assertTrue("irrelevant_blob" !in structured)
        val raw = call(harness.server, "get_post", """{"post_id":"91","raw":true}""")
        assertEquals(
            "large raw data",
            raw["structuredContent"]!!.jsonObject["irrelevant_blob"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun topicIdUsesTopicEndpointsAndPostsUseDirectPaginatedEndpoint() = runBlocking {
        val harness = server { request ->
            when (request.url.encodedPath) {
                "/v6/topic/newTagDetail" ->
                    """{"code":-5,"message":"话题不存在","data":null}"""
                "/v6/topic/tagDetail" ->
                    """{"data":{"id":"10190","entityType":"topic","title":"酷安"}}"""
                "/v6/topic/tagFeedList" ->
                    """{"data":[{"id":"91","entityType":"feed","message":"话题动态"}]}"""
                else -> """{"data":[]}"""
            }
        }
        val topic = call(harness.server, "get_topic", """{"topic_id":10190}""")
        assertFalse(topic["isError"]!!.jsonPrimitive.content.toBoolean())
        assertEquals("酷安", topic["structuredContent"]!!.jsonObject["title"]!!.jsonPrimitive.content)
        val detailRequest = harness.requests.first()
        assertEquals("/v6/topic/newTagDetail", detailRequest.url.encodedPath)
        assertEquals("10190", detailRequest.url.queryParameter("tag"))
        val fallbackRequest = harness.requests[1]
        assertEquals("/v6/topic/tagDetail", fallbackRequest.url.encodedPath)
        assertEquals("10190", fallbackRequest.url.queryParameter("tag"))

        val posts = call(
            harness.server,
            "list_topic_posts",
            """{"topic_id":10190,"page":2,"last_item":"91"}""",
        )
        assertEquals(1, posts["structuredContent"]!!.jsonObject["count"]!!.jsonPrimitive.content.toInt())
        val feedRequest = harness.requests.last()
        assertEquals("/v6/topic/tagFeedList", feedRequest.url.encodedPath)
        assertEquals("10190", feedRequest.url.queryParameter("tag"))
        assertEquals("dateline_desc", feedRequest.url.queryParameter("listType"))
        assertEquals("2", feedRequest.url.queryParameter("page"))
        assertEquals("91", feedRequest.url.queryParameter("lastItem"))
    }

    @Test
    fun searchMapsAliasesResolvesTopicIdsAndDefaultsUnknownSort() = runBlocking {
        val harness = server { request ->
            if (request.url.encodedPath.endsWith("/tagDetail")) {
                """{"data":{"id":"5754","entityType":"topic","title":"小米18"}}"""
            } else if (request.url.encodedPath.endsWith("/newTagDetail")) {
                """{"code":-5,"message":"话题不存在","data":null}"""
            } else {
                """{"data":[]}"""
            }
        }
        val appSearch = call(
            harness.server,
            "search_content",
            """{"query":"相机","category":"app","sort":"abc"}""",
        )
        assertFalse(appSearch["isError"]!!.jsonPrimitive.content.toBoolean())
        assertEquals("apk", harness.requests.last().url.queryParameter("type"))
        assertEquals("default", harness.requests.last().url.queryParameter("sort"))

        val topicSearch = call(
            harness.server,
            "search_content",
            """{"query":"影像","category":"topic","within_topic":5754}""",
        )
        assertFalse(topicSearch["isError"]!!.jsonPrimitive.content.toBoolean())
        assertEquals("/v6/search", harness.requests.last().url.encodedPath)
        assertEquals("feedTopic", harness.requests.last().url.queryParameter("type"))
        assertEquals("tag", harness.requests.last().url.queryParameter("pageType"))
        assertEquals("小米18", harness.requests.last().url.queryParameter("pageParam"))

        call(
            harness.server,
            "search_content",
            """{"query":"测试","category":"feed","feed_type":"article"}""",
        )
        assertEquals("article", harness.requests.last().url.queryParameter("feedType"))
        call(
            harness.server,
            "search_content",
            """{"query":"测试","category":"feed","feed_type":"video"}""",
        )
        assertEquals("video", harness.requests.last().url.queryParameter("feedType"))
    }

    @Test
    fun numericUserIdsAreAcceptedAndShortMissingIdsAreReportedConsistently() = runBlocking {
        val harness = server { request ->
            if (request.url.encodedPath.endsWith("/user/space") && request.url.queryParameter("uid") == "10000") {
                """{"error":-10001,"message":"请求错误","data":null}"""
            } else {
                """{"data":{"uid":"999999999","username":"测试用户"}}"""
            }
        }
        val user = call(harness.server, "get_user", """{"uid":999999999}""")
        assertFalse(user["isError"]!!.jsonPrimitive.content.toBoolean())
        assertEquals("999999999", harness.requests.last().url.queryParameter("uid"))

        val missing = call(harness.server, "get_user", """{"uid":10000}""")
        assertTrue(missing["isError"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(
            "用户不存在（错误码 -10001）",
            missing["structuredContent"]!!.jsonObject["error"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun commentlessPostReturnsNoNextPageWithoutRequestingComments() = runBlocking {
        val harness = server {
            """{"data":{"id":"91","entityType":"feed","replynum":0}}"""
        }
        val result = call(harness.server, "get_comments", """{"post_id":91}""")
        val structured = result["structuredContent"]!!.jsonObject
        assertEquals(0, structured["count"]!!.jsonPrimitive.content.toInt())
        assertTrue(structured["items"]!!.jsonArray.isEmpty())
        assertTrue(structured["next_page"] === JsonNull)
        assertEquals(1, harness.requests.size)
        assertEquals("/v6/feed/detail", harness.requests.single().url.encodedPath)
    }
}
