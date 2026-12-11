package com.zailinn.c001apk.mcp

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.encodeToString
import java.io.DataInputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

internal const val MCP_PORT = 8765

/** Stateless, read-only Streamable HTTP MCP endpoint for trusted local networks. */
internal class McpHttpServer(private val tools: McpTools) {
    @Volatile private var listener: ServerSocket? = null
    @Volatile private var acceptThread: Thread? = null
    @Volatile private var workers: ThreadPoolExecutor? = null
    private val clients = ConcurrentHashMap.newKeySet<Socket>()

    @Synchronized
    @Throws(IOException::class)
    fun start() {
        if (listener?.isClosed == false) return
        val socket = ServerSocket().apply {
            reuseAddress = false
            bind(InetSocketAddress("0.0.0.0", MCP_PORT))
        }
        val pool = ThreadPoolExecutor(
            2,
            4,
            30,
            TimeUnit.SECONDS,
            ArrayBlockingQueue(16),
            McpThreadFactory("mcp-client"),
            ThreadPoolExecutor.AbortPolicy(),
        )
        listener = socket
        workers = pool
        acceptThread = McpThreadFactory("mcp-accept").newThread { accept(socket, pool) }.apply { start() }
    }

    @Synchronized
    fun stop() {
        val socket = listener
        listener = null
        socket?.let { runCatching { it.close() } }
        clients.toList().forEach { runCatching { it.close() } }
        clients.clear()
        workers?.shutdownNow()
        workers = null
        acceptThread = null
    }

    private fun accept(socket: ServerSocket, pool: ThreadPoolExecutor) {
        while (!socket.isClosed) {
            try {
                val client = socket.accept().apply {
                    soTimeout = SOCKET_TIMEOUT_MS
                    tcpNoDelay = true
                }
                clients += client
                try {
                    pool.execute {
                        try {
                            client.use(::handle)
                        } finally {
                            clients -= client
                        }
                    }
                } catch (_: java.util.concurrent.RejectedExecutionException) {
                    clients -= client
                    client.close()
                }
            } catch (_: SocketException) {
                if (!socket.isClosed) Log.e(TAG, "MCP listener socket failed")
                return
            } catch (e: IOException) {
                if (!socket.isClosed) Log.e(TAG, "MCP listener failed", e)
                return
            }
        }
    }

    private fun handle(socket: Socket) {
        val input = BufferedInputStream(socket.getInputStream())
        val output = BufferedOutputStream(socket.getOutputStream())
        try {
            val headerBytes = readHeaders(input)
            if (headerBytes == null) return
            val lines = headerBytes.toString(Charsets.ISO_8859_1).split("\r\n")
            val request = lines.firstOrNull()?.split(' ').orEmpty()
            val headers = lines.drop(1).mapNotNull { line ->
                val separator = line.indexOf(':')
                if (separator <= 0) null else line.substring(0, separator).trim().lowercase() to line.substring(separator + 1).trim()
            }.toMap()
            if (request.size != 3 || request[2] != "HTTP/1.1") {
                respond(output, 400, "Bad Request")
                return
            }
            val remote = socket.inetAddress
            if (!remote.isSiteLocalAddress && !remote.isLinkLocalAddress && !remote.isLoopbackAddress) {
                respond(output, 403, "LAN clients only")
                return
            }
            if (request[0] != "POST" || request[1].substringBefore('?') != ENDPOINT) {
                respond(output, 404, "Not Found")
                return
            }
            if (!headers["content-type"].orEmpty().startsWith("application/json", ignoreCase = true)) {
                respond(output, 415, "Unsupported Media Type")
                return
            }
            if (headers["transfer-encoding"] != null) {
                respond(output, 400, "Chunked requests are not supported")
                return
            }
            val length = headers["content-length"]?.toIntOrNull()
            if (length == null || length !in 1..MAX_REQUEST_BYTES) {
                respond(output, 413, "Request body must be between 1 byte and 1 MiB")
                return
            }
            val body = ByteArray(length)
            try {
                DataInputStream(input).readFully(body)
            } catch (_: IOException) {
                respond(output, 400, "Incomplete Request")
                return
            }
            val rpc = try {
                Json.parseToJsonElement(body.toString(Charsets.UTF_8)).jsonObject
            } catch (_: Exception) {
                respond(output, 400, "Invalid JSON")
                return
            }
            val protocol = headers["mcp-protocol-version"]
            val result = runBlocking { dispatch(rpc) }
            if (result == null) {
                respond(output, 202, "Accepted", extraHeaders = mcpHeaders(protocol))
            } else {
                respond(output, 200, "OK", Json.encodeToString(JsonObject.serializer(), result), mcpHeaders(protocol))
            }
        } catch (_: java.net.SocketTimeoutException) {
            respond(output, 408, "Request Timeout")
        } catch (e: IOException) {
            if (!socket.isClosed) Log.w(TAG, "MCP client connection ended", e)
        } catch (e: Exception) {
            Log.e(TAG, "MCP request failed", e)
            respond(output, 500, "Internal Server Error")
        }
    }

    internal suspend fun dispatch(message: JsonObject): JsonObject? {
        val id = message["id"]
        if ((message["jsonrpc"] as? JsonPrimitive)?.content != "2.0") {
            return rpcError(id ?: JsonNull, -32600, "Invalid Request")
        }
        val methodValue = message["method"] as? JsonPrimitive
            ?: return rpcError(id ?: JsonNull, -32600, "Invalid Request")
        if (!methodValue.isString) return rpcError(id ?: JsonNull, -32600, "Invalid Request")
        val method = methodValue.content
        if (id == null) return null
        val params = message["params"] as? JsonObject ?: buildJsonObject { }
        return when (method) {
            "initialize" -> {
                val requested = (params["protocolVersion"] as? JsonPrimitive)
                    ?.takeIf { it.isString }?.content
                val protocol = requested?.takeIf { it in SUPPORTED_PROTOCOLS }
                    ?: return rpcError(id, -32602, "Unsupported protocol version")
                rpcResult(id, buildJsonObject {
                    put("protocolVersion", protocol)
                    put("capabilities", buildJsonObject { put("tools", buildJsonObject { put("listChanged", false) }) })
                    put("serverInfo", buildJsonObject {
                        put("name", "c001apk-mcp")
                        put("version", "1.0.0")
                    })
                    put("instructions", "只读访问酷安公开内容；需先调用 get_topic 获取话题，再调用 list_topic_posts。未提供 within_topic 的搜索为全局搜索。")
                })
            }
            "ping" -> rpcResult(id, buildJsonObject { })
            "tools/list" -> rpcResult(id, buildJsonObject {
                put("tools", buildJsonArray {
                    tools.definitions.forEach { tool ->
                        add(buildJsonObject {
                            put("name", tool.name)
                            put("description", tool.description)
                            put("inputSchema", tool.schema)
                        })
                    }
                })
            })
            "tools/call" -> {
                val name = (params["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    ?: return rpcError(id, -32602, "Missing tool name")
                val args = params["arguments"] as? JsonObject ?: buildJsonObject { }
                val result = try {
                    tools.call(name, args)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    buildJsonObject {
                        put("content", buildJsonArray {
                            add(buildJsonObject {
                                put("type", "text")
                                put("text", e.message ?: "工具调用失败")
                            })
                        })
                        put("isError", true)
                    }
                }
                rpcResult(id, result)
            }
            else -> rpcError(id, -32601, "Method not found: $method")
        }
    }

    private fun rpcResult(id: kotlinx.serialization.json.JsonElement, result: JsonObject) = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("result", result)
    }

    private fun rpcError(id: kotlinx.serialization.json.JsonElement, code: Int, message: String) = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("error", buildJsonObject {
            put("code", code)
            put("message", message)
        })
    }

    private fun readHeaders(input: BufferedInputStream): ByteArray? {
        val buffer = ByteArrayOutputStream()
        var state = 0
        while (buffer.size() < MAX_HEADER_BYTES) {
            val next = input.read()
            if (next == -1) return null
            buffer.write(next)
            state = when {
                state == 0 && next == '\r'.code -> 1
                state == 1 && next == '\n'.code -> 2
                state == 2 && next == '\r'.code -> 3
                state == 3 && next == '\n'.code -> return buffer.toByteArray().dropLast(4).toByteArray()
                next == '\r'.code -> 1
                else -> 0
            }
        }
        throw IOException("Request headers are too large")
    }

    private fun respond(
        output: BufferedOutputStream,
        status: Int,
        reason: String,
        body: String = "",
        extraHeaders: Map<String, String> = emptyMap(),
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        output.write("HTTP/1.1 $status $reason\r\n".toByteArray(Charsets.ISO_8859_1))
        output.write("Content-Type: application/json; charset=utf-8\r\n".toByteArray(Charsets.ISO_8859_1))
        output.write("Content-Length: ${bytes.size}\r\nConnection: close\r\nCache-Control: no-store\r\n".toByteArray(Charsets.ISO_8859_1))
        extraHeaders.forEach { (key, value) ->
            output.write("$key: $value\r\n".toByteArray(Charsets.ISO_8859_1))
        }
        output.write("\r\n".toByteArray(Charsets.ISO_8859_1))
        output.write(bytes)
        output.flush()
    }

    private fun mcpHeaders(protocol: String?) =
        protocol?.let { mapOf("MCP-Protocol-Version" to it) }.orEmpty()

    private class McpThreadFactory(private val prefix: String) : ThreadFactory {
        private val counter = AtomicInteger()
        override fun newThread(runnable: Runnable) =
            Thread(runnable, "$prefix-${counter.incrementAndGet()}").apply { isDaemon = true }
    }

    private companion object {
        const val TAG = "McpHttpServer"
        const val ENDPOINT = "/mcp"
        const val MAX_HEADER_BYTES = 16 * 1024
        const val MAX_REQUEST_BYTES = 1024 * 1024
        const val SOCKET_TIMEOUT_MS = 15_000
        val SUPPORTED_PROTOCOLS = setOf("2025-03-26", "2025-06-18", "2025-11-25")
    }
}
