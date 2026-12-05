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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpToolsTest {
    private fun server(responseBody: String = """{"data":[]}"""): McpHttpServer {
        val session = SessionState()
        val transport = Interceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(responseBody.toResponseBody("application/json".toMediaType()))
                .build()
        }
        val client = CoolapkClient(
            session,
            CoolapkHeaders(session, { ProtocolParams.generate() }),
            transport = transport,
        )
        return McpHttpServer(McpTools(CoolapkRepository(client)))
    }

    @Test
    fun initializesAndListsDescriptiveReadOnlyTools() = runBlocking {
        val server = server()
        val initialized = server.dispatch(
            Json.parseToJsonElement(
                """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26"}}""",
            ).jsonObject,
        )!!
        assertEquals(
            "2025-03-26",
            initialized["result"]!!.jsonObject["protocolVersion"]!!.jsonPrimitive.content,
        )

        val listed = server.dispatch(Json.parseToJsonElement("""{"jsonrpc":"2.0","id":2,"method":"tools/list"}""").jsonObject)!!
        val definitions = listed["result"]!!.jsonObject["tools"]!!.jsonArray
        val names = definitions.map { it.jsonObject["name"]!!.jsonPrimitive.content }.toSet()
        assertEquals(
            setOf("get_post", "get_comments", "get_user", "list_user_posts", "get_topic", "list_topic_posts", "search_content"),
            names,
        )
        val search = definitions.single { it.jsonObject["name"]!!.jsonPrimitive.content == "search_content" }.jsonObject
        val category = search["inputSchema"]!!.jsonObject["properties"]!!.jsonObject["category"]!!.jsonObject
        assertTrue(category["enum"] is JsonArray)
    }

    @Test
    fun postToolReturnsOriginalContentAndExplicitImageLinks() = runBlocking {
        val server = server(
            """{"data":{"id":"91","entityType":"feed","message":"正文","picArr":["https://image.coolapk.com/a.jpg"]}}""",
        )
        val result = server.dispatch(
            Json.parseToJsonElement(
                """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"get_post","arguments":{"post_id":"91"}}}""",
            ).jsonObject,
        )!!["result"]!!.jsonObject
        assertFalse(result["isError"]!!.jsonPrimitive.content.toBoolean())
        val structured = result["structuredContent"]!!.jsonObject
        assertEquals("正文", structured["message"]!!.jsonPrimitive.content)
        assertEquals(
            "https://image.coolapk.com/a.jpg",
            structured["image_urls"]!!.jsonArray.single().jsonPrimitive.content,
        )
    }
}
