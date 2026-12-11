package com.zailinn.c001apk.mcp

import com.zailinn.c001apk.core.model.Datum
import com.zailinn.c001apk.core.model.DatumPage
import com.zailinn.c001apk.core.model.LoadResult
import com.zailinn.c001apk.core.model.cursorLastId
import com.zailinn.c001apk.core.net.ApiFailureKind
import com.zailinn.c001apk.core.net.CoolapkRepository
import com.zailinn.c001apk.core.net.HttpsUpgrade
import com.zailinn.c001apk.core.net.Page
import com.zailinn.c001apk.core.net.ReplySource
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
    private val topicCache = linkedMapOf<String, Datum>()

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
            "分页读取动态评论，包含评论正文、作者、时间和图片链接。使用 next_page 继续读取，next_page 为 null 表示评论已取完。",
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
            "读取话题资料。优先传话题名 tag；如果只有话题数字 ID，传 topic_id。同名话题与数码产品有歧义时可指定 entity_type。",
            schema(
                required = emptyList(),
                "tag" to stringProperty("话题名，例如 Android"),
                "topic_id" to identifierProperty("话题数字 ID；与 tag 二选一，支持字符串或数字"),
                "entity_type" to enumProperty("同名结果的实体类型；auto 返回接口首个匹配项", listOf("topic", "product", "auto"), "auto"),
                "raw" to booleanProperty("保留服务端完整字段；默认 false，仅返回便于阅读的常用字段"),
            ),
        ),
        McpTool(
            "list_topic_posts",
            "读取指定话题下最新发布的动态。topic_id 必须是数字 ID；只有话题名称时先调用 get_topic 的 tag 解析出 ID，" +
                "也可以把已知名称作为可选 title 一起传入，省去一次解析；title 与 topic_id 不符会报 title_mismatch。字段裁剪用可选 fields，" +
                "raw=true 时保留服务端完整字段。",
            schema(
                required = listOf("topic_id"),
                "topic_id" to identifierProperty("话题数字 ID；支持字符串或数字"),
                "title" to stringProperty("可选话题名称；与 topic_id 一致时可省去一次 ID 解析，不符会直接报 title_mismatch 而不是返回空列表"),
                "page" to intProperty("页码，从 1 开始", minimum = 1, default = 1),
                "last_item" to stringProperty("可选分页游标；优先使用上一页返回的 next_cursor"),
                "fields" to fieldsProperty(),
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
                "within_topic" to identifierProperty("可选话题名或数字 ID；填写后仅在该话题范围内搜索"),
                "page" to intProperty("页码，从 1 开始", minimum = 1, default = 1),
                "raw" to booleanProperty("保留服务端完整字段；默认 false，仅返回便于阅读的常用字段"),
            ),
        ),
    )

    suspend fun call(name: String, arguments: JsonObject): JsonObject {
        definitions.firstOrNull { it.name == name }?.let { tool ->
            val known = (tool.schema["properties"] as? JsonObject)?.keys.orEmpty()
            val unknown = arguments.keys - known
            require(unknown.isEmpty()) { "不支持的参数：${unknown.joinToString("、")}；可用参数：${known.joinToString("、")}" }
        }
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
                val topLevel = if (post is LoadResult.Success) post.value.int("commentnum") else null
                val cursor = arguments.optionalIdentifier("last_item")
                val reply = repository.feedRepliesWithoutPrompt(
                    id,
                    "lastupdate_desc",
                    Page(pageNumber, lastItem = cursor),
                )
                val result = reply.result
                val rows = (result as? LoadResult.Success)?.value.orEmpty()
                // webReplies only embeds the hot replies of the public page: no further pages.
                val lastPage = when {
                    reply.source == ReplySource.Web -> true
                    rows.isEmpty() -> true
                    // The reply API has no total, so an empty page after this one is the
                    // only proof of the end. Probe only when this page plausibly is the
                    // tail, judging by the feed's top-level comment count.
                    topLevel != null && topLevel - (pageNumber - 1) * REPLY_PAGE_HINT - rows.size <= TAIL_SLACK ->
                        repository.feedRepliesWithoutPrompt(
                            id,
                            "lastupdate_desc",
                            Page(pageNumber + 1, lastItem = rows.cursorLastId ?: cursor),
                        ).result.let { next ->
                            next == LoadResult.Empty || (next is LoadResult.Success && next.value.isEmpty())
                        }
                    else -> false
                }
                listResult(result, pageNumber, raw, lastPage = lastPage)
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
                    summary = true,
                )
            }
            "get_topic" -> {
                val tag = arguments.optionalString("tag")
                val id = arguments.optionalIdentifier("topic_id")
                if (tag.isNullOrBlank() && id.isNullOrBlank()) {
                    failure("必须提供 tag 或 topic_id")
                } else if (tag.isNullOrBlank()) {
                    if (!id!!.matches(Regex("^[0-9]+$"))) {
                        failure("topic_id 必须是数字 ID；话题名称请使用 tag")
                    } else {
                        val result = topicById(id)
                        when {
                            result is LoadResult.Success && result.value.entityType != "topic" ->
                                failure("ID $id 对应的不是话题（实体类型：${result.value.entityType ?: "未知"}）")
                            result is LoadResult.Error ->
                                topicFailure(result.message, result.kind, result.errorCode)
                            else -> dataResult(result, arguments.raw())
                        }
                    }
                } else {
                    val entityType = arguments.optionalString("entity_type") ?: "auto"
                    require(entityType in TOPIC_ENTITY_TYPES) { "不支持的话题实体类型：$entityType" }
                    val resolved = topicByTag(tag, entityType)
                    if (entityType == "auto" && resolved is LoadResult.Success) {
                        topicResultWithCandidates(resolved, tag, arguments.raw())
                    } else if (resolved is LoadResult.Error) {
                        topicFailure(resolved.message, resolved.kind, resolved.errorCode)
                    } else {
                        dataResult(resolved, arguments.raw())
                    }
                }
            }
            "list_topic_posts" -> listTopicPosts(arguments)
            "search_content" -> search(arguments)
            else -> failure("未知工具：$name")
        }
    }

    private suspend fun search(arguments: JsonObject): JsonObject {
        val query = arguments.requiredString("query")
        val requestedCategory = arguments.optionalString("category") ?: "all"
        val category = SEARCH_CATEGORY_ALIASES[requestedCategory] ?: requestedCategory
        val requestedFeedType = arguments.optionalString("feed_type") ?: "all"
        val feedType = SEARCH_FEED_TYPE_ALIASES[requestedFeedType] ?: requestedFeedType
        val requestedSort = arguments.optionalString("sort") ?: "default"
        val sort = requestedSort.takeIf { it in SEARCH_SORTS } ?: "default"
        require(category in SEARCH_CATEGORIES) { "不支持的搜索类别：$category" }
        require(feedType in SEARCH_FEED_TYPES) { "不支持的动态类别：$feedType" }
        val topic = arguments.optionalIdentifier("within_topic").orEmpty()
        val page = arguments.page()
        val topicTitle = if (topic.isBlank()) "" else if (topic.all(Char::isDigit)) {
            when (val result = topicById(topic)) {
                is LoadResult.Success -> {
                    if (result.value.entityType != "topic") return failure("ID $topic 对应的不是话题")
                    result.value.title.orEmpty()
                }
                is LoadResult.Error -> return topicFailure(result.message, result.kind, result.errorCode)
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
            val result = if (type == "feedTopic" && query.matches(Regex("^[0-9]+$"))) {
                when (val topicResult = topicById(query)) {
                    is LoadResult.Success ->
                        if (topicResult.value.entityType == "topic") LoadResult.Success(listOf(topicResult.value))
                        else LoadResult.Empty
                    is LoadResult.Error -> topicResult
                    LoadResult.Empty -> LoadResult.Empty
                    LoadResult.Loading -> LoadResult.Loading
                }
            } else {
                repository.search(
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
            results += type to result
        }
        val errors = results.filter { it.second is LoadResult.Error }
        val raw = arguments.raw()
        val items = results.flatMap { (type, result) ->
            (result as? LoadResult.Success)?.value.orEmpty().map { item ->
                if (type == "feedTopic") rememberTopic(item)
                render(item, raw, summary = true).toMutableMap()
                    .apply { put("search_category", JsonPrimitive(type)) }.let(::JsonObject)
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

    /**
     * The first match under `auto` may be a product while a same-named topic
     * exists. The answer keeps that match but lists the alternatives, so the
     * caller does not have to retry with entity_type to learn them.
     */
    private suspend fun topicResultWithCandidates(result: LoadResult.Success<Datum>, tag: String, raw: Boolean): JsonObject {
        val rendered = render(result.value, raw)
        val sameNamed = (repository.topicSearch(tag, skipCaptcha = true) as? LoadResult.Success)
            ?.value.orEmpty()
            .filter { it.title.equals(tag, ignoreCase = true) }
        val candidates = sameNamed
            .mapNotNull { item ->
                val id = item.id ?: item.entityId ?: return@mapNotNull null
                buildJsonObject {
                    put("id", id)
                    item.title?.let { put("title", it) }
                    item.entityType?.let { put("entity_type", it) }
                }
            }
        // Ambiguous when a same-named rival exists, or when the first match is
        // not even a topic while a topic of that name does exist.
        val ambiguous = candidates.size > 1 ||
            (result.value.entityType != "topic" && sameNamed.any { it.entityType == "topic" })
        if (!ambiguous) return success(rendered)
        return success(
            buildJsonObject {
                rendered.forEach { (key, value) -> put(key, value) }
                put("resolved_id", result.value.id ?: result.value.entityId ?: "")
                put("candidates", JsonArray(candidates))
            },
        )
    }

    private suspend fun topicByTag(tag: String, entityType: String): LoadResult<Datum> {
        val result = repository.topicDetail(tag, null, skipCaptcha = true)
        val exactName = (result as? LoadResult.Success)?.value?.title.equals(tag, ignoreCase = true)
        if (entityType == "auto" &&
            (result !is LoadResult.Success || result.value.entityType != "topic" || exactName)
        ) return result.also { if (it is LoadResult.Success) rememberTopic(it.value) }
        if (result is LoadResult.Success && result.value.entityType == entityType && exactName) {
            rememberTopic(result.value)
            return result
        }
        if (entityType == "product") return if (result is LoadResult.Success) LoadResult.Empty else result
        val matches = repository.topicSearch(tag, skipCaptcha = true)
        if (matches is LoadResult.Success) {
            val topic = matches.value.firstOrNull { it.entityType == "topic" && it.title.equals(tag, ignoreCase = true) }
            if (topic != null) {
                rememberTopic(topic)
                return LoadResult.Success(topic)
            }
            return if (result is LoadResult.Error) result else LoadResult.Empty
        }
        return when {
            result is LoadResult.Error -> result
            matches is LoadResult.Error -> matches
            else -> LoadResult.Empty
        }
    }

    private suspend fun listTopicPosts(arguments: JsonObject): JsonObject {
        val topicId = arguments.requiredIdentifier("topic_id")
        if (!topicId.matches(Regex("^[0-9]+$"))) {
            return failure("topic_id 必须是数字 ID")
        }
        val page = arguments.page()
        val cursor = arguments.optionalIdentifier("last_item")
        val raw = arguments.raw()
        val fields = arguments.fields()
        // A known name skips the id lookup; without one the id is resolved first.
        val hint = arguments.optionalString("title")?.takeIf(String::isNotBlank)
        var topic: Datum? = null
        val pageRequest = Page(page, lastItem = cursor)
        val results = mutableListOf<LoadResult<List<Datum>>>()
        var hintFeed: LoadResult<List<Datum>>? = null

        // The caller's own name is tried first: when it is right, no id lookup
        // is needed at all.
        if (hint != null) {
            val asked = repository.topicFeed(hint, pageRequest, skipCaptcha = true, applyContentFilter = false)
            results += asked
            if (asked is LoadResult.Success && asked.value.isNotEmpty()) {
                // Posts carry their topic in `tid` (id + 3_000_000_000), so the
                // feeds of another topic must not answer for this id.
                if (asked.value.all { it.belongsToTopic(topicId) }) {
                    return topicPostListResult(asked, page, raw, fields)
                }
            } else {
                hintFeed = asked
            }
        }

        // The name must match the id: a misspelt title would otherwise come back
        // as an empty list, which reads as "this topic has no posts" rather than
        // as the wrong parameter it is.
        when (val resolved = topicById(topicId)) {
            is LoadResult.Success -> {
                if (resolved.value.entityType != "topic") {
                    return failure("ID $topicId 对应的不是话题（实体类型：${resolved.value.entityType ?: "未知"}）")
                }
                topic = resolved.value
            }
            LoadResult.Empty -> return topicFailure("没有找到话题 ID：$topicId", null, null, reason = "not_found")
            is LoadResult.Error -> return topicFailure(resolved.message, resolved.kind, resolved.errorCode)
            LoadResult.Loading -> return failure("话题仍在加载")
        }

        val title = topic?.title?.takeIf(String::isNotBlank) ?: hint
            ?: return failure("话题 ID $topicId 没有可用名称，无法读取动态")
        if (hint != null && !hint.equals(title, ignoreCase = true)) {
            return failure(
                buildJsonObject {
                    put("error", "title 与 topic_id 不符：ID $topicId 对应的话题是「$title」，不是「$hint」")
                    put("reason", "title_mismatch")
                    put("retryable", false)
                    put("topic_id", topicId)
                    put("resolved_title", title)
                },
            )
        }

        // Reuse the caller's own name request when it already asked this name.
        val reuse = hintFeed?.takeIf { hint?.equals(title, ignoreCase = true) == true }
        val direct: LoadResult<List<Datum>> = reuse ?: repository
            .topicFeed(title, pageRequest, skipCaptcha = true, applyContentFilter = false)
            .also { results += it }
        if (direct is LoadResult.Success && direct.value.isNotEmpty()) {
            return topicPostListResult(direct, page, raw, fields)
        }

        if (topicId != title) {
            results += repository.topicFeed(topicId, pageRequest, skipCaptcha = true, applyContentFilter = false)
            val byId = results.last()
            if (byId is LoadResult.Success && byId.value.isNotEmpty()) {
                return topicPostListResult(byId, page, raw, fields)
            }
        }

        val tab = topic?.list("tabList").orEmpty().firstOrNull { it.url?.contains("tagFeedList") == true }
        val tabUrl = tab?.url
        if (!tabUrl.isNullOrBlank()) {
            results += repository.dataList(
                tabUrl,
                tab.title.orEmpty().ifBlank { title },
                pageRequest,
                skipCaptcha = true,
                applyContentFilter = false,
            )
            val pageData = results.last()
            if (pageData is LoadResult.Success && pageData.value.isNotEmpty()) {
                return topicPostListResult(pageData, page, raw, fields)
            }
        }

        val errors = results.filterIsInstance<LoadResult.Error>()
        return if (errors.size == results.size) {
            failure(errors.joinToString("; ") { it.message })
        } else {
            listResult(LoadResult.Empty, page, raw)
        }
    }

    private suspend fun topicById(id: String): LoadResult<Datum> {
        if (!id.matches(Regex("^[0-9]+$"))) return LoadResult.Error("话题 ID 必须是数字")
        val cached = synchronized(topicCache) { topicCache[id] }
        if (cached != null) {
            val title = cached.title?.takeIf(String::isNotBlank)
            if (title != null && cached.list("tabList").isEmpty()) {
                val detail = repository.topicDetail(title, null, skipCaptcha = true)
                if (detail is LoadResult.Success &&
                    detail.value.entityType == "topic" &&
                    (detail.value.id == id || detail.value.entityId == id)
                ) {
                    rememberTopic(detail.value)
                    return LoadResult.Success(detail.value)
                }
            }
            return LoadResult.Success(cached)
        }
        return repository.topicDetailById(id, skipCaptcha = true).also {
            if (it is LoadResult.Success) rememberTopic(it.value)
        }
    }

    /** True when a feed's `tid` belongs to [topicId] (or is unattached, `0`). */
    private fun Datum.belongsToTopic(topicId: String): Boolean {
        val tid = string("tid")?.toLongOrNull() ?: return true
        if (tid == 0L) return true
        val wanted = topicId.toLongOrNull() ?: return true
        return tid - TOPIC_TID_OFFSET == wanted
    }

    private fun rememberTopic(topic: Datum) {
        if (topic.entityType != "topic") return
        val id = topic.id ?: topic.entityId ?: return
        synchronized(topicCache) {
            topicCache[id] = topic
            if (topicCache.size > MAX_CACHED_TOPICS) {
                topicCache.remove(topicCache.keys.first())
            }
        }
    }

    private fun dataResult(result: LoadResult<Datum>, raw: Boolean = false): JsonObject = when (result) {
        is LoadResult.Success -> success(render(result.value, raw))
        LoadResult.Empty -> successMessage("没有找到内容")
        is LoadResult.Error -> topicFailure(result.message, result.kind, result.errorCode)
        LoadResult.Loading -> failure("内容仍在加载")
    }

    private fun listResult(
        result: LoadResult<List<Datum>>,
        page: Int,
        raw: Boolean = false,
        summary: Boolean = false,
        continueOnEmpty: Boolean = false,
        fields: Set<String>? = null,
        lastPage: Boolean = false,
    ): JsonObject = when (result) {
        is LoadResult.Success -> {
            val rows = result.value
            val more = when {
                lastPage -> false
                rows.isNotEmpty() -> true
                continueOnEmpty -> true
                else -> false
            }
            success(buildJsonObject {
                put("page", page)
                put("items", JsonArray(rows.map { render(it, raw, summary, fields) }))
                put("count", rows.size)
                put("next_page", if (more) JsonPrimitive(page + 1) else JsonNull)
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

    private fun topicPostListResult(
        result: LoadResult.Success<List<Datum>>,
        page: Int,
        raw: Boolean,
        fields: Set<String>? = null,
    ): JsonObject {
        val items = result.value.filterNot { it.entityType == "card" }
        val filtered = DatumPage(items, items.firstOrNull()?.id, items.lastOrNull()?.id)
        return listResult(
            LoadResult.Success(filtered, result.isPublic),
            page,
            raw,
            summary = true,
            continueOnEmpty = true,
            fields = fields,
        )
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

    private fun render(
        datum: Datum,
        raw: Boolean,
        summary: Boolean = false,
        fields: Set<String>? = null,
    ): JsonObject {
        val value = withImages(datum)
        if (raw) return value
        val compact = normalized(compact(value))
        if (!summary) return compact
        val wanted = fields ?: SUMMARY_FIELDS
        return JsonObject(compact.mapNotNull { (key, element) ->
            if (key !in wanted) return@mapNotNull null
            if (key == "image_urls") {
                val first = (element as? JsonArray)?.firstOrNull() ?: return@mapNotNull null
                return@mapNotNull key to JsonArray(listOf(first))
            }
            val maximum = when (key) {
                "message" -> SUMMARY_MESSAGE_CHARS
                else -> return@mapNotNull key to element
            }
            val text = (element as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?: return@mapNotNull key to element
            key to JsonPrimitive(text.excerpt(maximum))
        }.toMap())
    }

    private fun String.excerpt(maxCodePoints: Int): String =
        if (codePointCount(0, length) <= maxCodePoints) this
        else substring(0, offsetByCodePoints(0, maxCodePoints)) + "…"

    /**
     * The same field arrives as a string in one endpoint and a number in
     * another, so counters are normalised to numbers once here instead of
     * making every caller parse two shapes.
     */
    private fun normalized(value: JsonObject): JsonObject = JsonObject(value.mapValues { (key, element) ->
        if (key in NUMERIC_FIELDS) numeric(element) else element
    })

    private fun numeric(element: JsonElement): JsonElement {
        val text = (element as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return element
        if (!text.matches(Regex("^[0-9]+$"))) return element
        return text.toLongOrNull()?.let(::JsonPrimitive) ?: element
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

    /**
     * A failed topic lookup, split by what the caller can do about it:
     * a topic that is missing stays missing, a temporary server code deserves a
     * retry, and an id that resolved to another topic is a naming ambiguity.
     */
    private fun topicFailure(
        message: String,
        kind: ApiFailureKind?,
        errorCode: String? = null,
        reason: String = topicReason(message, errorCode),
    ) = failure(
        buildJsonObject {
            put("error", message)
            put("reason", reason)
            put("retryable", topicRetryable(kind, errorCode))
            if (errorCode != null) put("error_code", errorCode)
        },
    )

    private fun topicReason(message: String, errorCode: String?): String {
        val code = errorCode?.substringBefore(" · ")
        return when {
            code == "-3" || message.contains("暂不可用") -> "unavailable"
            message.contains("返回了其他 ID") -> "ambiguous"
            code == "-5" || message.contains("不存在") -> "not_found"
            else -> "failed"
        }
    }

    private fun topicRetryable(kind: ApiFailureKind?, errorCode: String?): Boolean {
        val code = errorCode?.substringBefore(" · ")
        if (code == "-5") return false
        if (code == "-3") return true
        return kind != null && kind != ApiFailureKind.Business
    }

    private fun success(value: JsonElement) = toolResult(value, isError = false)
    private fun successMessage(value: String) = success(buildJsonObject { put("message", value) })
    private fun failure(message: String) = failure(buildJsonObject { put("error", message) })

    private fun failure(payload: JsonObject) = toolResult(payload, isError = true)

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

    private fun fieldsProperty() = buildJsonObject {
        put("type", "array")
        put("description", "可选，指定返回的字段名；不传则返回默认摘要字段。summary 模式下正文会被截断，图片仅保留首张")
        put("items", buildJsonObject { put("type", "string") })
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

    /** An optional projection; unknown names are rejected rather than silently ignored. */
    private fun JsonObject.fields(): Set<String>? {
        val value = get("fields") ?: return null
        val array = value as? JsonArray ?: throw IllegalArgumentException("fields 必须是字符串数组")
        val names = array.map {
            (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content
                ?: throw IllegalArgumentException("fields 必须是字符串数组")
        }
        val unknown = names.filterNot { it in AVAILABLE_FIELDS }
        require(unknown.isEmpty()) { "不支持的字段：${unknown.joinToString("、")}；可用字段：${AVAILABLE_FIELDS.joinToString("、")}" }
        require(names.isNotEmpty()) { "fields 不能为空；不传则返回默认摘要字段" }
        return names.toSet()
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
        val SEARCH_FEED_TYPE_ALIASES = mapOf("article" to "feedArticle")
        val TOPIC_ENTITY_TYPES = setOf("topic", "product", "auto")
        const val MAX_CACHED_TOPICS = 256
        /** A feed's `tid` is its topic id plus this offset (10190 -> 3000010190). */
        const val TOPIC_TID_OFFSET = 3_000_000_000L
        const val SUMMARY_MESSAGE_CHARS = 200
        /** The reply API's page size, used to guess whether a page is the last one. */
        const val REPLY_PAGE_HINT = 20
        /** Slack for replies the feed counts but the list does not return. */
        const val TAIL_SLACK = 5
        /** Counters that some endpoints send as a string. */
        val NUMERIC_FIELDS = setOf(
            "id", "entityId", "dateline", "lastupdate", "likenum", "replynum", "favnum",
            "forwardnum", "share_num", "commentnum", "follow_num", "fannum", "followingnum",
            "viewnum", "level", "experience",
        )
        /** Everything a caller may ask for in `fields`. */
        val AVAILABLE_FIELDS = setOf(
            "id", "entityId", "entityType", "title", "message_title", "message", "description",
            "username", "displayUsername", "userAvatar", "dateline", "dateline_text", "url",
            "likenum", "replynum", "favnum", "forwardnum", "share_num", "commentnum",
            "image_urls", "pic", "picArr", "ttitle", "turl", "device_title", "replynum_txt",
        )
        val SUMMARY_FIELDS = setOf(
            "id", "entityId", "entityType", "title", "message", "username", "displayUsername",
            "dateline_text", "likenum", "replynum", "image_urls", "url",
        )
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
