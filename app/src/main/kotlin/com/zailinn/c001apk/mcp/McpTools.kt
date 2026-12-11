package com.zailinn.c001apk.mcp

import com.zailinn.c001apk.core.model.Datum
import com.zailinn.c001apk.core.model.LoadResult
import com.zailinn.c001apk.core.model.cursorLastId
import com.zailinn.c001apk.core.net.HttpsUpgrade
import com.zailinn.c001apk.core.net.CoolapkRepository
import com.zailinn.c001apk.core.net.Page
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

internal data class McpTool(val name: String, val description: String, val schema: JsonObject)

/** Read-only MCP tools backed by the same repository used by the app UI. */
internal class McpTools(private val repository: CoolapkRepository) {
    val definitions = listOf(
        McpTool(
            "get_post",
            "获取动态正文、作者、时间和图片链接；默认精简字段，可用 raw=true 获取完整原始字段。动态 ID 可从酷安链接 /feed/<id> 中取得。",
            schema(
                required = listOf("post_id"),
                "post_id" to identifierProperty("动态 ID；支持字符串或数字"),
                "raw" to booleanProperty("保留服务端完整字段；默认 false，仅返回便于阅读的常用字段"),
            ),
        ),
        McpTool(
            "get_comments",
            "分页读取动态评论，包含评论正文、作者、时间和图片链接。使用 next_page 继续读取。",
            schema(
                required = listOf("post_id"),
                "post_id" to identifierProperty("动态 ID；支持字符串或数字"),
                "page" to intProperty("页码，从 1 开始；后续页使用返回的 next_page", minimum = 1, default = 1),
                "last_item" to stringProperty("可选分页游标；优先使用上一页返回的 next_cursor"),
                "raw" to booleanProperty("保留服务端完整字段；默认 false，仅返回便于阅读的常用字段"),
            ),
        ),
        McpTool(
            "get_user",
            "获取指定用户的公开资料。uid 是用户 ID，不是昵称；支持字符串或数字。",
            schema(
                required = listOf("uid"),
                "uid" to identifierProperty("用户 ID；支持字符串或数字"),
                "raw" to booleanProperty("保留服务端完整字段；默认 false，仅返回便于阅读的常用字段"),
            ),
        ),
        McpTool(
            "list_user_posts",
            "分页列出指定用户发布的动态，不包含匿名内容。",
            schema(
                required = listOf("uid"),
                "uid" to identifierProperty("用户 ID；支持字符串或数字"),
                "page" to intProperty("页码，从 1 开始", minimum = 1, default = 1),
                "last_item" to stringProperty("可选分页游标；优先使用上一页返回的 next_cursor"),
                "raw" to booleanProperty("保留服务端完整字段；默认 false，仅返回便于阅读的常用字段"),
            ),
        ),
        McpTool(
            "get_topic",
            "进入并读取话题资料。优先传话题名 tag；如果只有话题数字 ID，传 topic_id。",
            schema(
                required = emptyList(),
                "tag" to stringProperty("话题名，例如 Android"),
                "topic_id" to identifierProperty("话题数字 ID；与 tag 二选一，支持字符串或数字"),
                "raw" to booleanProperty("保留服务端完整字段；默认 false，仅返回便于阅读的常用字段"),
            ),
        ),
        McpTool(
            "list_topic_posts",
            "读取指定话题下最新发布的动态。topic_id 接受话题数字 ID 或话题名，可先调用 get_topic。",
            schema(
                required = listOf("topic_id"),
                "topic_id" to identifierProperty("话题 ID 或名称；支持字符串或数字"),
                "page" to intProperty("页码，从 1 开始", minimum = 1, default = 1),
                "last_item" to stringProperty("可选分页游标；优先使用上一页返回的 next_cursor"),
                "raw" to booleanProperty("保留服务端完整字段；默认 false，仅返回便于阅读的常用字段"),
            ),
        ),
        McpTool(
            "search_content",
            "全局搜索酷安内容；不提供 within_topic 时为全局搜索。可搜索动态、数码、话题、用户、应用和游戏；动态还可筛选文章、酷图、评论、问答等类型。",
            schema(
                required = listOf("query"),
                "query" to stringProperty("搜索关键词"),
                "category" to enumProperty(
                    "搜索类别；all 会跨动态、数码、话题、用户、应用和游戏搜索。app 等价于 apk，topic/tag 等价于 feedTopic。",
                    listOf("all", "feed", "product", "feedTopic", "topic", "tag", "user", "apk", "app", "game"),
                    "all",
                ),
                "feed_type" to enumProperty(
                    "动态类别筛选，仅 category=feed 时生效；支持文章 article、视频 video、酷图、评论和问答",
                    listOf("all", "feed", "feedArticle", "article", "video", "picture", "comment", "rating", "answer", "question", "vote"),
                    "all",
                ),
                "sort" to enumProperty(
                    "排序方式；未知值会使用 default",
                    listOf("default", "dateline", "hot", "reply"),
                    "default",
                ),
                "within_topic" to stringProperty("可选话题名或数字 ID；填写后仅在该话题范围内搜索"),
                "page" to intProperty("页码，从 1 开始", minimum = 1, default = 1),
                "raw" to booleanProperty("保留服务端完整字段；默认 false，仅返回便于阅读的常用字段"),
            ),
        ),
    )

    suspend fun call(name: String, arguments: JsonObject): JsonObject {
        return when (name) {
            "get_post" -> {
                val id = arguments.requiredIdentifier("post_id")
                when (val result = repository.feedDetail(id, verify = false)) {
                    is LoadResult.Success -> success(render(result.value, arguments.raw()))
                    LoadResult.Empty -> successMessage("未找到该动态")
                    is LoadResult.Error -> failure(result.message)
                    LoadResult.Loading -> failure("动态仍在加载")
                }
            }
            "get_comments" -> {
                val id = arguments.requiredIdentifier("post_id")
                val pageNumber = arguments.page()
                val raw = arguments.raw()
                val post = repository.feedDetail(id, verify = false)
                if (post is LoadResult.Success && post.value.int("replynum") == 0) {
                    return emptyListResult(pageNumber)
                }
                val result = repository.feedRepliesWithoutPrompt(
                    id,
                    "lastupdate_desc",
                    Page(pageNumber, lastItem = arguments.optionalIdentifier("last_item")),
                ).result
                listResult(result, pageNumber, raw)
            }
            "get_user" -> {
                val uid = arguments.requiredIdentifier("uid")
                when (val result = repository.userSpace(uid, skipCaptcha = true)) {
                    is LoadResult.Error -> failure(
                        if ("错误码 -10001" in result.message) "用户不存在（错误码 -10001）" else result.message,
                    )
                    else -> dataResult(result, arguments.raw())
                }
            }
            "list_user_posts" -> {
                val pageNumber = arguments.page()
                listResult(
                    repository.userFeed(
                        arguments.requiredIdentifier("uid"),
                        Page(pageNumber, lastItem = arguments.optionalIdentifier("last_item")),
                        includeTop = false,
                        skipCaptcha = true,
                    ),
                    pageNumber,
                    arguments.raw(),
                )
            }
            "get_topic" -> {
                val tag = arguments.optionalString("tag")
                val id = arguments.optionalIdentifier("topic_id")
                if (tag.isNullOrBlank() && id.isNullOrBlank()) {
                    failure("必须提供 tag 或 topic_id")
                } else if (tag.isNullOrBlank()) {
                    dataResult(repository.topicDetailById(id!!, skipCaptcha = true), arguments.raw())
                } else {
                    dataResult(repository.topicDetail(tag, null, skipCaptcha = true), arguments.raw())
                }
            }
            "list_topic_posts" -> {
                val pageNumber = arguments.page()
                listResult(
                    repository.topicFeed(
                        arguments.requiredIdentifier("topic_id"),
                        Page(pageNumber, lastItem = arguments.optionalIdentifier("last_item")),
                        skipCaptcha = true,
                    ),
                    pageNumber,
                    arguments.raw(),
                )
            }
            "search_content" -> search(arguments)
            else -> failure("未知工具：$name")
        }
    }

    private suspend fun search(arguments: JsonObject): JsonObject {
        val query = arguments.requiredString("query")
        val requestedCategory = arguments.optionalString("category") ?: "all"
        val category = SEARCH_CATEGORY_ALIASES[requestedCategory] ?: requestedCategory
        val feedType = arguments.optionalString("feed_type") ?: "all"
        val requestedSort = arguments.optionalString("sort") ?: "default"
        val sort = requestedSort.takeIf { it in SEARCH_SORTS } ?: "default"
        require(category in SEARCH_CATEGORIES) { "不支持的搜索类别：$category" }
        require(feedType in SEARCH_FEED_TYPES) { "不支持的动态类别：$feedType" }
        val topic = arguments.optionalString("within_topic").orEmpty()
        val page = arguments.page()
        val topicTitle = if (topic.isBlank()) "" else if (topic.all(Char::isDigit)) {
            when (val result = repository.topicDetailById(topic, skipCaptcha = true)) {
                is LoadResult.Success -> result.value.title.orEmpty()
                is LoadResult.Error -> return failure(result.message)
                LoadResult.Empty -> return failure("没有找到话题：$topic")
                LoadResult.Loading -> return failure("话题仍在加载")
            }
        } else topic
        val pageType = topicTitle.takeIf { it.isNotBlank() }?.let { "tag" }
        val pageParam = topicTitle.takeIf { it.isNotBlank() }
        val categories = if (category == "all") {
            listOf("feed", "product", "feedTopic", "user", "apk", "game")
        } else {
            listOf(category)
        }
        val results = mutableListOf<Pair<String, LoadResult<List<Datum>>>>()
        for (type in categories) {
            val typeFilter = if (type == "feed") feedType else "all"
            results += type to repository.search(
                type,
                typeFilter,
                sort,
                query,
                0,
                pageType,
                pageParam,
                Page(page),
                skipCaptcha = true,
            )
        }
        val errors = results.filter { it.second is LoadResult.Error }
        val raw = arguments.raw()
        val items = results.flatMap { (type, result) ->
            (result as? LoadResult.Success)?.value.orEmpty().map { item ->
                render(item, raw).toMutableMap().apply { put("search_category", JsonPrimitive(type)) }.let(::JsonObject)
            }
        }
        if (items.isEmpty() && errors.size == results.size) {
            return failure(errors.joinToString("; ") { "${it.first}: ${(it.second as LoadResult.Error).message}" })
        }
        return success(buildJsonObject {
            put("query", query)
            put("scope", if (topic.isBlank()) "global" else "topic")
            put("within_topic", topicTitle)
            put("page", page)
            put("items", JsonArray(items))
            put("categories", buildJsonArray { categories.forEach { add(JsonPrimitive(it)) } })
            if (errors.isNotEmpty()) {
                put("partial_errors", buildJsonArray {
                    errors.forEach { (type, result) ->
                        add(buildJsonObject {
                            put("category", type)
                            put("message", (result as LoadResult.Error).message)
                        })
                    }
                })
            }
        })
    }

    private fun dataResult(result: LoadResult<Datum>, raw: Boolean = false): JsonObject = when (result) {
        is LoadResult.Success -> success(render(result.value, raw))
        LoadResult.Empty -> successMessage("没有找到内容")
        is LoadResult.Error -> failure(result.message)
        LoadResult.Loading -> failure("内容仍在加载")
    }

    private fun listResult(result: LoadResult<List<Datum>>, page: Int, raw: Boolean = false): JsonObject = when (result) {
        is LoadResult.Success -> {
            val rows = result.value
            success(buildJsonObject {
                put("page", page)
                put("items", JsonArray(rows.map { render(it, raw) }))
                put("count", rows.size)
                put("next_page", if (rows.isEmpty()) JsonNull else JsonPrimitive(page + 1))
                put("next_cursor", rows.cursorLastId?.let { JsonPrimitive(it) } ?: JsonNull)
            })
        }
        LoadResult.Empty -> success(buildJsonObject {
            put("page", page)
            put("items", JsonArray(emptyList()))
            put("count", 0)
            put("next_page", JsonNull)
            put("next_cursor", JsonNull)
        })
        is LoadResult.Error -> failure(result.message)
        LoadResult.Loading -> failure("内容仍在加载")
    }

    private fun emptyListResult(page: Int) = success(buildJsonObject {
        put("page", page)
        put("items", JsonArray(emptyList()))
        put("count", 0)
        put("next_page", JsonNull)
        put("next_cursor", JsonNull)
    })

    private fun withImages(datum: Datum): JsonObject {
        val images = buildList {
            addAll(datum.mediaImages.map { it.sourceUrl })
            if (isEmpty()) addAll(datum.picArr.mapNotNull(::secureImageUrl))
            listOf("pic", "message_cover", "cover", "imageUrl", "image_url", "userAvatar", "logo", "icon").forEach { key ->
                datum.string(key)?.let(::secureImageUrl)?.let(::add)
            }
        }.distinct()
        return JsonObject(datum.json.toMutableMap().apply {
            put("image_urls", JsonArray(images.map { JsonPrimitive(it) }))
        })
    }

    private fun render(datum: Datum, raw: Boolean): JsonObject {
        val value = withImages(datum)
        return if (raw) value else compact(value)
    }

    private fun compact(value: JsonObject): JsonObject = JsonObject(value.mapNotNull { (key, element) ->
        if (key !in COMPACT_FIELDS) return@mapNotNull null
        key to when (element) {
            is JsonObject -> compact(element)
            is JsonArray -> JsonArray(element.map { item ->
                if (item is JsonObject) compact(item) else item
            })
            else -> element
        }
    }.toMap())

    private fun success(value: JsonElement) = toolResult(value, isError = false)
    private fun successMessage(value: String) = success(buildJsonObject { put("message", value) })
    private fun failure(message: String) = toolResult(buildJsonObject { put("error", message) }, isError = true)

    private fun toolResult(value: JsonElement, isError: Boolean) = buildJsonObject {
        put("content", buildJsonArray {
            add(buildJsonObject {
                put("type", "text")
                put("text", value.toString())
            })
        })
        put("structuredContent", value)
        put("isError", isError)
    }

    private fun schema(required: List<String>, vararg properties: Pair<String, JsonObject>) = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject { properties.forEach { (name, value) -> put(name, value) } })
        put("required", JsonArray(required.map { JsonPrimitive(it) }))
        put("additionalProperties", false)
    }

    private fun stringProperty(description: String) = buildJsonObject {
        put("type", "string")
        put("description", description)
    }

    private fun booleanProperty(description: String) = buildJsonObject {
        put("type", "boolean")
        put("description", description)
        put("default", false)
    }

    private fun identifierProperty(description: String) = buildJsonObject {
        put("type", JsonArray(listOf(JsonPrimitive("string"), JsonPrimitive("integer"))))
        put("description", description)
    }

    private fun intProperty(description: String, minimum: Int, default: Int) = buildJsonObject {
        put("type", "integer")
        put("description", description)
        put("minimum", minimum)
        put("maximum", 1000)
        put("default", default)
    }

    private fun enumProperty(description: String, values: List<String>, default: String) = buildJsonObject {
        put("type", "string")
        put("description", description)
        put("enum", JsonArray(values.map { JsonPrimitive(it) }))
        put("default", default)
    }

    private fun JsonObject.string(key: String) =
        (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.optionalString(key: String): String? {
        if (!containsKey(key)) return null
        return string(key) ?: throw IllegalArgumentException("$key 必须是字符串")
    }

    private fun JsonObject.requiredString(key: String): String =
        string(key)?.takeIf(String::isNotBlank) ?: throw IllegalArgumentException("缺少必填参数：$key")

    private fun JsonObject.raw(): Boolean {
        val value = get("raw") ?: return false
        return (value as? JsonPrimitive)?.booleanOrNull
            ?: throw IllegalArgumentException("raw 必须是布尔值")
    }

    private fun JsonObject.requiredIdentifier(key: String): String =
        optionalIdentifier(key)?.takeIf(String::isNotBlank) ?: throw IllegalArgumentException("缺少必填参数：$key")

    private fun JsonObject.optionalIdentifier(key: String): String? {
        if (!containsKey(key)) return null
        val value = get(key) as? JsonPrimitive ?: throw IllegalArgumentException("$key 必须是字符串或数字")
        if (value.isString) return value.content.takeIf(String::isNotBlank)
        return value.content.takeIf { it.matches(Regex("^[0-9]+$")) }
            ?: throw IllegalArgumentException("$key 必须是字符串或数字")
    }

    private fun JsonObject.page(): Int {
        val value = when (val input = get("page")) {
            null -> 1
            is JsonPrimitive -> input.intOrNull ?: throw IllegalArgumentException("page 必须是整数")
            else -> throw IllegalArgumentException("page 必须是整数")
        }
        require(value in 1..1000) { "page 必须在 1 到 1000 之间" }
        return value
    }

    private fun secureImageUrl(value: String): String? =
        if (value.startsWith("//")) "https:$value" else HttpsUpgrade.url(value)

    private companion object {
        val SEARCH_CATEGORIES = setOf("all", "feed", "product", "feedTopic", "user", "apk", "game")
        val SEARCH_CATEGORY_ALIASES = mapOf("app" to "apk", "topic" to "feedTopic", "tag" to "feedTopic")
        val SEARCH_FEED_TYPES = setOf("all", "feed", "feedArticle", "article", "video", "picture", "comment", "rating", "answer", "question", "vote")
        val SEARCH_SORTS = setOf("default", "dateline", "hot", "reply")
        val COMPACT_FIELDS = setOf(
            "id", "entityId", "entityType", "entityTemplate", "type", "ftype", "feedType", "feedTypeName",
            "uid", "username", "displayUsername", "userAvatar", "title", "message_title", "message", "description",
            "intro", "url", "pic", "picArr", "image_urls", "dateline", "dateline_text", "lastupdate",
            "likenum", "replynum", "favnum", "forwardnum", "share_num", "commentnum", "commentnum_txt",
            "feed_comment_num_txt", "follow_num", "follow_num_txt", "fannum", "followingnum", "hot_num_txt",
            "viewnum", "star_average_score", "star_total_count", "level", "experience", "regdate", "verify_title",
            "verify_status", "device_title", "ttitle", "turl",
            "message_status", "status", "is_anonymous", "is_html_article", "is_summary", "is_headline",
            "userInfo", "userAction", "replyRows", "relationRows", "targetRow", "tabList", "configRows",
            "selectedTab", "page_name", "pageName", "_queryTotal", "_queryViewTotal", "search_category",
        )
    }
}
