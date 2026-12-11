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
import kotlinx.serialization.json.int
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
                    """{"code":-5,"message":"话题不存在","data":null}"""
                "/v6/feed/searchTag" ->
                    """{"data":[{"id":"10190","entityId":"10190","entityType":"topic","title":"酷安","tabList":[{"title":"讨论","url":"#/topic/tagFeedList?id=10190&title=酷安&sortField=dateline_desc"}]}]}"""
                "/v6/topic/tagFeedList" ->
                    """{"data":[]}"""
                "/v6/page/dataList" ->
                    """{"data":[{"id":"91","entityType":"feed","username":"作者","dateline_text":"刚刚","message":"${"x".repeat(600)}","picArr":["https://image.coolapk.com/p.jpg"],"replynum":2,"likenum":3,"message_status":"ok","is_html_article":1,"device_title":"device","targetRow":{"id":"large"},"replyRows":[{"message":"不应出现在动态摘要中"}]},{"id":"ad","entityType":"card","entityTemplate":"sponsorCard","title":"广告"}]}"""
                else -> """{"data":[]}"""
            }
        }
        val topic = call(harness.server, "get_topic", """{"topic_id":10190}""")
        assertFalse(topic["isError"]!!.jsonPrimitive.content.toBoolean())
        assertEquals("酷安", topic["structuredContent"]!!.jsonObject["title"]!!.jsonPrimitive.content)
        val detailRequest = harness.requests.first()
        assertEquals("/v6/topic/newTagDetail", detailRequest.url.encodedPath)
        assertEquals("10190", detailRequest.url.queryParameter("tag"))
        assertTrue(harness.requests.any { it.url.encodedPath == "/v6/feed/searchTag" && it.url.queryParameter("q") == "10190" })

        val posts = call(
            harness.server,
            "list_topic_posts",
            """{"topic_id":10190,"page":2,"last_item":"91"}""",
        )
        val post = posts["structuredContent"]!!.jsonObject["items"]!!.jsonArray.single().jsonObject
        assertEquals(1, posts["structuredContent"]!!.jsonObject["count"]!!.jsonPrimitive.content.toInt())
        assertEquals(3, posts["structuredContent"]!!.jsonObject["next_page"]!!.jsonPrimitive.content.toInt())
        assertEquals("91", posts["structuredContent"]!!.jsonObject["next_cursor"]!!.jsonPrimitive.content)
        val message = post["message"]!!.jsonPrimitive.content
        assertEquals(201, message.codePointCount(0, message.length))
        assertTrue(message.endsWith("…"))
        assertTrue("replyRows" !in post)
        assertTrue("device_title" !in post)
        assertTrue("targetRow" !in post)
        assertEquals("作者", post["username"]!!.jsonPrimitive.content)
        assertTrue(
            post.keys.all {
                it in setOf("id", "entityId", "entityType", "title", "message", "username", "displayUsername",
                    "dateline_text", "likenum", "replynum", "image_urls", "url")
            },
        )
        assertEquals(
            "https://image.coolapk.com/p.jpg",
            post["image_urls"]!!.jsonArray.single().jsonPrimitive.content,
        )
        assertEquals("/v6/page/dataList", harness.requests.last().url.encodedPath)
        val listUrl = harness.requests.last().url.queryParameter("url").orEmpty()
        assertTrue(listUrl.contains("tagFeedList"))
        assertTrue(listUrl.contains("id=10190"))
        assertEquals("2", harness.requests.last().url.queryParameter("page"))
        assertEquals("91", harness.requests.last().url.queryParameter("lastItem"))
        val namedFeedRequest = harness.requests.first {
            it.url.encodedPath == "/v6/topic/tagFeedList" && it.url.queryParameter("tag") == "酷安"
        }
        assertEquals("酷安", namedFeedRequest.url.queryParameter("tag"))
        assertEquals("dateline_desc", namedFeedRequest.url.queryParameter("listType"))
    }

    @Test
    fun searchMapsAliasesResolvesTopicIdsAndDefaultsUnknownSort() = runBlocking {
        val harness = server { request ->
            if (request.url.encodedPath.endsWith("/tagDetail") || request.url.encodedPath.endsWith("/newTagDetail")) {
                """{"code":-5,"message":"话题不存在","data":null}"""
            } else if (request.url.encodedPath.endsWith("/searchTag")) {
                """{"data":[{"id":"5754","entityType":"topic","title":"小米18"}]}"""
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

        val selectedTopic = call(
            harness.server,
            "get_topic",
            """{"tag":"小米18","entity_type":"topic"}""",
        )
        assertEquals(
            "topic",
            selectedTopic["structuredContent"]!!.jsonObject["entityType"]!!.jsonPrimitive.content,
        )

        call(
            harness.server,
            "search_content",
            """{"query":"测试","category":"feed","feed_type":"article"}""",
        )
        assertEquals("feedArticle", harness.requests.last().url.queryParameter("feedType"))
        call(
            harness.server,
            "search_content",
            """{"query":"测试","category":"feed","feed_type":"video"}""",
        )
        assertEquals("video", harness.requests.last().url.queryParameter("feedType"))
    }

    @Test
    fun topicIdNotFoundAndProductIdsAreReportedInsteadOfLookingLikeEmptyTopics() = runBlocking {
        val harness = server { request ->
            when {
                request.url.encodedPath.endsWith("/newTagDetail") ||
                    request.url.encodedPath.endsWith("/tagDetail") ->
                    """{"code":-5,"message":"话题不存在","data":null}"""
                request.url.encodedPath.endsWith("/product/detail") ->
                    """{"data":{"id":"5754","entityType":"product","title":"小米18"}}"""
                else -> """{"data":[]}"""
            }
        }
        val result = call(harness.server, "list_topic_posts", """{"topic_id":"5754"}""")
        assertTrue(result["isError"]!!.jsonPrimitive.content.toBoolean())
        assertTrue(
            result["structuredContent"]!!.jsonObject["error"]!!.jsonPrimitive.content
                .contains("不是话题"),
        )
    }

    @Test
    fun topicIdCanReuseTheIdResolvedFromItsName() = runBlocking {
        val harness = server { request ->
            if (request.url.encodedPath.endsWith("/newTagDetail")) {
                """{"data":{"id":"142748","entityType":"topic","title":"小米18点评有礼","tabList":[]}}"""
            } else {
                """{"data":[]}"""
            }
        }
        val byName = call(harness.server, "get_topic", """{"tag":"小米18点评有礼"}""")
        assertEquals(
            "142748",
            byName["structuredContent"]!!.jsonObject["id"]!!.jsonPrimitive.content,
        )
        val byId = call(harness.server, "get_topic", """{"topic_id":"142748"}""")
        assertEquals(
            "小米18点评有礼",
            byId["structuredContent"]!!.jsonObject["title"]!!.jsonPrimitive.content,
        )
        assertTrue(harness.requests.any {
            it.url.encodedPath.endsWith("/newTagDetail") && it.url.queryParameter("tag") == "小米18点评有礼"
        })
    }

    @Test
    fun topicIdRejectsNamesAndNeverReturnsANameSearchWithAnotherId() = runBlocking {
        val harness = server { request ->
            when (request.url.encodedPath) {
                "/v6/topic/newTagDetail" ->
                    """{"data":{"id":"12026","entityType":"topic","title":"123456"}}"""
                "/v6/topic/tagDetail" ->
                    """{"code":-5,"message":"话题不存在","data":null}"""
                "/v6/feed/searchTag" ->
                    """{"data":[{"id":"12026","entityType":"topic","title":"123456"}]}"""
                "/v6/product/detail" -> """{"data":null}"""
                else -> """{"data":[]}"""
            }
        }
        val nonNumeric = call(harness.server, "get_topic", """{"topic_id":"小米18"}""")
        assertTrue(nonNumeric["isError"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(0, harness.requests.size)

        val mismatch = call(harness.server, "get_topic", """{"topic_id":"123456"}""")
        assertTrue(mismatch["isError"]!!.jsonPrimitive.content.toBoolean())
        assertTrue("id" !in mismatch["structuredContent"]!!.jsonObject)
        assertTrue(
            mismatch["structuredContent"]!!.jsonObject["error"]!!.jsonPrimitive.content
                .contains("返回了其他 ID"),
        )

        val numericTopicSearch = call(
            harness.server,
            "search_content",
            """{"query":"123456","category":"topic"}""",
        )
        assertTrue(numericTopicSearch["isError"]!!.jsonPrimitive.content.toBoolean())
        assertTrue("items" !in numericTopicSearch["structuredContent"]!!.jsonObject)
    }

    @Test
    fun topicLookupPreservesTemporaryErrorsInsteadOfReturningMissing() = runBlocking {
        val harness = server { request ->
            when (request.url.encodedPath) {
                "/v6/topic/newTagDetail" ->
                    """{"code":-5,"message":"话题不存在","data":null}"""
                "/v6/topic/tagDetail" ->
                    """{"code":-3,"message":"话题暂不可用","data":null}"""
                "/v6/product/detail" ->
                    """{"code":-5,"message":"产品不存在","data":null}"""
                else -> """{"data":[]}"""
            }
        }
        val result = call(harness.server, "get_topic", """{"topic_id":"108439"}""")
        assertTrue(result["isError"]!!.jsonPrimitive.content.toBoolean())
        assertTrue(
            result["structuredContent"]!!.jsonObject["error"]!!.jsonPrimitive.content
                .contains("错误码 -3"),
        )
    }

    @Test
    fun topicNameLookupDoesNotReturnAResultWithAnotherTitle() = runBlocking {
        val harness = server { request ->
            when (request.url.encodedPath) {
                "/v6/topic/newTagDetail" ->
                    """{"data":{"id":"15066","entityType":"topic","title":"旅行志"}}"""
                "/v6/feed/searchTag" ->
                    """{"data":[{"id":"15066","entityType":"topic","title":"旅行志"}]}"""
                else -> """{"data":[]}"""
            }
        }
        val result = call(harness.server, "get_topic", """{"tag":"旅行"}""")
        assertTrue("id" !in result["structuredContent"]!!.jsonObject)
        assertTrue("title" !in result["structuredContent"]!!.jsonObject)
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

    @Test
    fun topicIdIsResolvedByNameHarvestedFromItsOwnFeeds() = runBlocking {
        val harness = server { request ->
            when {
                request.url.encodedPath == "/v6/topic/newTagDetail" &&
                    request.url.queryParameter("tag") == "108439" ->
                    """{"code":-5,"message":"话题不存在","data":null}"""
                request.url.encodedPath == "/v6/topic/tagDetail" ->
                    """{"code":-5,"message":"话题不存在","data":null}"""
                request.url.encodedPath == "/v6/feed/searchTag" ->
                    """{"data":[]}"""
                request.url.encodedPath == "/v6/product/detail" ->
                    """{"code":-5,"message":"产品不存在","data":null}"""
                request.url.encodedPath == "/v6/topic/tagFeedList" && request.url.queryParameter("id") == "108439" ->
                    """{"data":[{"id":"1","entityType":"feed","turl":"/t/%E6%91%84%E5%BD%B1"}]}"""
                request.url.encodedPath == "/v6/topic/tagFeedList" && request.url.queryParameter("tag") == "摄影" ->
                    """{"data":[]}"""
                request.url.encodedPath == "/v6/topic/newTagDetail" && request.url.queryParameter("tag") == "摄影" ->
                    """{"data":{"id":"108439","entityType":"topic","title":"摄影"}}"""
                else -> """{"data":[]}"""
            }
        }
        val result = call(harness.server, "get_topic", """{"topic_id":"108439"}""")
        assertFalse(result["isError"]!!.jsonPrimitive.content.toBoolean())
        assertEquals("摄影", result["structuredContent"]!!.jsonObject["title"]!!.jsonPrimitive.content)
        assertTrue(harness.requests.any {
            it.url.encodedPath == "/v6/topic/tagFeedList" && it.url.queryParameter("id") == "108439"
        })
    }

    @Test
    fun topicFailuresSayWhetherTheCallerShouldRetry() = runBlocking {
        val harness = server { request ->
            when (request.url.encodedPath) {
                "/v6/topic/newTagDetail" -> """{"code":-3,"message":"话题暂不可用","data":null}"""
                "/v6/topic/tagDetail" -> """{"code":-3,"message":"话题暂不可用","data":null}"""
                else -> """{"data":[]}"""
            }
        }
        val result = call(harness.server, "get_topic", """{"topic_id":"108439"}""")
        assertTrue(result["isError"]!!.jsonPrimitive.content.toBoolean())
        val structured = result["structuredContent"]!!.jsonObject
        assertTrue(structured["retryable"]!!.jsonPrimitive.content.toBoolean())
        assertEquals("unavailable", structured["reason"]!!.jsonPrimitive.content)
    }

    @Test
    fun missingTopicIsNotRetryableAndAmbiguitySaysSo() = runBlocking {
        val missing = server { request ->
            when (request.url.encodedPath) {
                "/v6/topic/newTagDetail" -> """{"code":-5,"message":"话题不存在","data":null}"""
                else -> """{"data":[]}"""
            }
        }
        val notFound = call(missing.server, "get_topic", """{"topic_id":"123456"}""")
        val notFoundBody = notFound["structuredContent"]!!.jsonObject
        assertFalse(notFoundBody["retryable"]!!.jsonPrimitive.content.toBoolean())
        assertEquals("not_found", notFoundBody["reason"]!!.jsonPrimitive.content)

        val ambiguous = server { request ->
            when (request.url.encodedPath) {
                "/v6/topic/newTagDetail" ->
                    """{"data":{"id":"12026","entityType":"topic","title":"123456"}}"""
                "/v6/topic/tagDetail" -> """{"code":-5,"message":"话题不存在","data":null}"""
                "/v6/feed/searchTag" ->
                    """{"data":[{"id":"12026","entityType":"topic","title":"123456"}]}"""
                else -> """{"data":[]}"""
            }
        }
        val guessed = call(ambiguous.server, "get_topic", """{"topic_id":"123456"}""")
        val guessedBody = guessed["structuredContent"]!!.jsonObject
        assertEquals("ambiguous", guessedBody["reason"]!!.jsonPrimitive.content)
        assertFalse(guessedBody["retryable"]!!.jsonPrimitive.content.toBoolean())
    }

    @Test
    fun autoTopicLookupListsSameNamedCandidates() = runBlocking {
        val harness = server { request ->
            when (request.url.encodedPath) {
                "/v6/topic/newTagDetail" ->
                    """{"data":{"id":"5754","entityType":"product","title":"小米18"}}"""
                "/v6/feed/searchTag" ->
                    """{"data":[{"id":"5754","entityType":"product","title":"小米18"},{"id":"29199","entityType":"topic","title":"小米18"}]}"""
                else -> """{"data":[]}"""
            }
        }
        val result = call(harness.server, "get_topic", """{"tag":"小米18"}""")
        assertFalse(result["isError"]!!.jsonPrimitive.content.toBoolean())
        val structured = result["structuredContent"]!!.jsonObject
        assertEquals("5754", structured["resolved_id"]!!.jsonPrimitive.content)
        val candidates = structured["candidates"]!!.jsonArray.map { it.jsonObject }
        assertEquals(setOf("5754", "29199"), candidates.map { it["id"]!!.jsonPrimitive.content }.toSet())
        assertTrue(candidates.any { it["entity_type"]!!.jsonPrimitive.content == "topic" })
    }

    @Test
    fun countersAreNumbersAndUnknownArgumentsAreRejected() = runBlocking {
        val harness = server { request ->
            when (request.url.encodedPath) {
                "/v6/topic/newTagDetail" ->
                    """{"data":{"id":"10190","entityType":"topic","title":"酷安"}}"""
                "/v6/topic/tagFeedList" ->
                    """{"data":[{"id":"91","entityType":"feed","message":"正文","likenum":"3","replynum":"2"}]}"""
                else -> """{"data":[]}"""
            }
        }
        val posts = call(harness.server, "list_topic_posts", """{"topic_id":"10190"}""")
        val post = posts["structuredContent"]!!.jsonObject["items"]!!.jsonArray.single().jsonObject
        assertEquals(3, post["likenum"]!!.jsonPrimitive.int)
        assertEquals(2, post["replynum"]!!.jsonPrimitive.int)

        // Only the calls made from here on matter: the earlier lookup already asked for names.
        val beforeAccepted = harness.requests.size
        val accepted = call(harness.server, "list_topic_posts", """{"topic_id":"10190","title":"酷安"}""")
        assertFalse(accepted["isError"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(
            1,
            accepted["structuredContent"]!!.jsonObject["items"]!!.jsonArray.size,
        )
        // The name given by the caller skips the id lookup entirely.
        assertTrue(
            harness.requests.drop(beforeAccepted).none { it.url.encodedPath == "/v6/topic/newTagDetail" },
        )

        val rejected = call(harness.server, "list_topic_posts", """{"topic_id":"10190","tags":"酷安"}""")
        assertTrue(rejected["isError"]!!.jsonPrimitive.content.toBoolean())
        assertTrue(rejected["content"]!!.jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content.contains("不支持的参数"))
    }

    @Test
    fun lastCommentPageReportsNoNextPageInsteadOfAnEmptyFollowUp() = runBlocking {
        val harness = server { request ->
            when (request.url.encodedPath) {
                "/v6/feed/detail" ->
                    """{"data":{"id":"91","entityType":"feed","replynum":2,"commentnum":2}}"""
                "/v6/feed/replyList" ->
                    if (request.url.queryParameter("page") == "1") {
                        """{"data":[{"id":"2","entityType":"feed_reply","message":"甲"},{"id":"1","entityType":"feed_reply","message":"乙"}]}"""
                    } else {
                        """{"data":[]}"""
                    }
                else -> """{"data":[]}"""
            }
        }
        val result = call(harness.server, "get_comments", """{"post_id":"91"}""")
        val structured = result["structuredContent"]!!.jsonObject
        assertEquals(2, structured["count"]!!.jsonPrimitive.int)
        assertTrue(structured["next_page"] === JsonNull)
        assertEquals("1", structured["next_cursor"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("/v6/feed/detail", "/v6/feed/replyList", "/v6/feed/replyList"),
            harness.requests.map { it.url.encodedPath },
        )
    }

    @Test
    fun commentPageWithMoreToComeDoesNotProbeTheNextPage() = runBlocking {
        val replies = (1..20).joinToString(",") { """{"id":"$it","entityType":"feed_reply","message":"评论$it"}""" }
        val harness = server { request ->
            when (request.url.encodedPath) {
                "/v6/feed/detail" ->
                    """{"data":{"id":"91","entityType":"feed","replynum":200,"commentnum":200}}"""
                "/v6/feed/replyList" -> """{"data":[$replies]}"""
                else -> """{"data":[]}"""
            }
        }
        val result = call(harness.server, "get_comments", """{"post_id":"91"}""")
        assertEquals(2, result["structuredContent"]!!.jsonObject["next_page"]!!.jsonPrimitive.int)
        assertEquals(
            listOf("/v6/feed/detail", "/v6/feed/replyList"),
            harness.requests.map { it.url.encodedPath },
        )
    }

    @Test
    fun topicPostsAcceptATitleThatMatchesButRejectAMisspeltOne() = runBlocking {
        val harness = server { request ->
            when {
                request.url.encodedPath == "/v6/topic/newTagDetail" &&
                    request.url.queryParameter("tag") == "10190" ->
                    """{"data":{"id":"10190","entityId":"10190","entityType":"topic","title":"酷安"}}"""
                request.url.encodedPath == "/v6/topic/tagFeedList" &&
                    request.url.queryParameter("tag") == "酷安" ->
                    // `tid` is the topic id offset by 3_000_000_000.
                    """{"data":[{"id":"91","entityType":"feed","message":"正文","tid":"3000010190","ttitle":"酷安"}]}"""
                else -> """{"data":[]}"""
            }
        }
        val accepted = call(harness.server, "list_topic_posts", """{"topic_id":"10190","title":"酷安"}""")
        assertFalse(accepted["isError"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(
            1,
            accepted["structuredContent"]!!.jsonObject["items"]!!.jsonArray.size,
        )

        // A misspelt name must be reported as a parameter error, not as an
        // empty topic: the two mean very different things to the caller.
        val misspelt = call(harness.server, "list_topic_posts", """{"topic_id":"10190","title":"随便写个错名字"}""")
        assertTrue(misspelt["isError"]!!.jsonPrimitive.content.toBoolean())
        val body = misspelt["structuredContent"]!!.jsonObject
        assertEquals("title_mismatch", body["reason"]!!.jsonPrimitive.content)
        assertEquals("酷安", body["resolved_title"]!!.jsonPrimitive.content)
        assertFalse(body["retryable"]!!.jsonPrimitive.content.toBoolean())
    }

    @Test
    fun aTitleHintCannotAnswerForAnotherTopicsId() = runBlocking {
        // 14715's name is used for id 10190: the feeds exist, but their `tid`
        // proves they belong to another topic, so the answer must not be used.
        val harness = server { request ->
            when {
                request.url.encodedPath == "/v6/topic/newTagDetail" &&
                    request.url.queryParameter("tag") == "10190" ->
                    """{"data":{"id":"10190","entityId":"10190","entityType":"topic","title":"酷安"}}"""
                request.url.encodedPath == "/v6/topic/tagFeedList" &&
                    request.url.queryParameter("tag") == "酷安夜话" ->
                    """{"data":[{"id":"91","entityType":"feed","message":"正文","tid":"3000014715"}]}"""
                request.url.encodedPath == "/v6/topic/tagFeedList" &&
                    request.url.queryParameter("tag") == "酷安" ->
                    """{"data":[]}"""
                else -> """{"data":[]}"""
            }
        }
        val result = call(harness.server, "list_topic_posts", """{"topic_id":"10190","title":"酷安夜话"}""")
        val body = result["structuredContent"]!!.jsonObject
        assertEquals("title_mismatch", body["reason"]!!.jsonPrimitive.content)
        assertEquals("酷安", body["resolved_title"]!!.jsonPrimitive.content)
    }

    @Test
    fun fieldsSelectsAnExplicitProjectionAndKeepsOnlyTheFirstImage() = runBlocking {
        val harness = server { request ->
            when (request.url.encodedPath) {
                "/v6/topic/newTagDetail" ->
                    """{"data":{"id":"10190","entityType":"topic","title":"酷安"}}"""
                "/v6/topic/tagFeedList" ->
                    """{"data":[{"id":"91","entityType":"feed","message":"正文","username":"作者","likenum":"3","picArr":["https://image.coolapk.com/a.jpg","https://image.coolapk.com/b.jpg"]}]}"""
                else -> """{"data":[]}"""
            }
        }
        val posts = call(harness.server, "list_topic_posts", """{"topic_id":"10190","fields":["id","likenum","image_urls"]}""")
        val post = posts["structuredContent"]!!.jsonObject["items"]!!.jsonArray.single().jsonObject
        assertEquals(setOf("id", "likenum", "image_urls"), post.keys)
        assertEquals(1, post["image_urls"]!!.jsonArray.size)

        val invalid = call(harness.server, "list_topic_posts", """{"topic_id":"10190","fields":["nope"]}""")
        assertTrue(invalid["isError"]!!.jsonPrimitive.content.toBoolean())
    }
}
