# MCP 工具第三轮实测与修改建议（2026-12-11 下午）

本轮针对 `copilot/add-mcp-support` 分支上的只读 MCP 工具做回归 + 缺陷定位。相比 `mcp-tool-retest-2026-12-11.md`（首轮）与 `mcp-tool-retest-2026-12-11-round2.md`（第二轮），本轮结论是：**第二轮修掉的三处缺陷已稳定，但「数字 `topic_id`」这一条从「报不存在」变成了「报 ID 不匹配」，本质仍未修复，且更容易被误读成参数错误。**

## 一、实测结果

### 通过项

| 用例 | 结果 |
|---|---|
| `get_post("75546636")` | 通过，正文/作者/时间/图片完整 |
| `get_comments("75551783")` | 通过，含 `replyRows` 嵌套回复，`next_cursor` 正常 |
| `get_user("17777454")` | 通过 |
| `list_user_posts("17777454", page=1)` | 通过，20 条，`next_cursor` 正常 |
| `get_topic(tag="鸿蒙NEXT")` | 通过，113206，带 `tabList`/`follow_num` |
| `get_topic(tag="数码日常")` | 通过，126930 |
| `get_topic(tag="相机")` | 通过，17210 |
| `get_topic(tag="小米18", entity_type="topic")` | 通过，29199（同名 product 5754 被正确跳过） |
| `list_topic_posts("113206")` page 1 / 2 | 通过，19 条 / 17 条，`next_cursor` 首尾相接 |
| `list_topic_posts("142748")` | 通过，20 条（点评流） |
| `list_topic_posts("5754")` | 通过拒绝：`ID 5754 对应的不是话题（实体类型：product）` |
| `search_content(within_topic="113206")` | 通过，`within_topic` 已回填为话题名「鸿蒙NEXT」 |
| `search_content(feed_type="article")` | 通过，返回 `feedArticle` 动态 |
| `search_content(feed_type="bogus")` | 通过，正确拒绝 |
| `list_topic_posts(topic_id="abc")` | 通过，`topic_id 必须是数字 ID` |
| `get_topic()` 空参数 | 通过，`必须提供 tag 或 topic_id` |

第二轮遗留的两项（`list_topic_posts` 恒空、`feed_type="article"` 静默为空）本轮未再复现，可视为已修复；`raw=true` 与紧凑裁剪也都在生效。

### 失败项（核心问题）

| 用例 | 结果 |
|---|---|
| `get_topic(tag="旅行")` → 得 14358，随即 `get_topic(topic_id="14358")` | **失败**：`查询话题 ID 14358 时接口返回了其他 ID，已拒绝该结果` |
| `get_topic(topic_id="29199")` 冷调用 | **失败**：同上「返回了其他 ID」 |
| `get_topic(topic_id="12840")` 冷调用 | **失败**：同上 |
| `get_topic(topic_id="108439")` 冷调用 | **失败**：同上 |
| `list_topic_posts("108439")` | **失败**：同上 |
| `search_content(category="topic", query="108439")` | **失败**：`feedTopic: 查询话题 ID 108439 时接口返回了其他 ID…` |
| `search_content(category="topic", query="14358")` | **失败**：同上 |
| `get_topic(topic_id="123456")` | 失败：返回了别 ID（该 ID 确实不存在，报错正确） |
| **反例**：`get_topic(tag="小米18", entity_type="topic")` 命中 29199 之后，再 `list_topic_posts("29199")` | **通过** |

## 二、根因（代码定位）

`app/src/main/kotlin/com/zailinn/c001apk/mcp/McpTools.kt`

```kotlin
private suspend fun topicById(id: String): LoadResult<Datum> {
    val cached = synchronized(topicCache) { topicCache[id] }
    if (cached != null) { … return LoadResult.Success(cached) }
    return repository.topicDetailById(id, skipCaptcha = true).also {
        if (it is LoadResult.Success) rememberTopic(it.value)
    }
}
```

`core/src/main/kotlin/com/zailinn/c001apk/core/net/CoolapkRepository.kt` 的 `topicDetailById(id)` 回退链：

```
1. topicDetail(tag = id)        // /v6/topic/newTagDetail?tag=<id>  —— 把数字当话题名
2. dataFromUrl("/v6/topic/tagDetail", tag = id)   // 同上，只是老接口
3. topicSearch(id)              // /v6/feed/searchTag?q=<id>，按关键词搜
4. topicDetail(id = id)         // /v6/product/detail?id=<id>      —— 这是 product，不是 topic
```

四跳里**没有任何一跳是按「话题数字 ID 直取」**。因此：

1. 第 1、2 跳拿 `<id>` 当话题名，服务端能搜到「标题恰好等于这串数字」或近似的话题就返回它 → 命中即 `id != 请求 id` → `mismatchedId = true`。
2. 第 3 跳 `searchTag(q=<id>)` 对纯数字关键词基本无结果或返回不相干话题。
3. 第 4 跳是 product 详情，对话题 ID 无意义。
4. 四跳全部 mismatch / 报错后，函数走到 `if (mismatchedId) LoadResult.Error("查询话题 ID … 时接口返回了其他 ID，已拒绝该结果")`。

于是「话题确实存在、但这个 ID 冷调永远拿不到」就成了常态。**唯一能让数字 ID 生效的路径是 `topicCache`**：先用 `tag` 查到同名话题并 `rememberTopic()`，再传 `topic_id` 才会命中缓存返回成功 —— 上面 29199 的热调用成功、14358/108439 冷调用失败，正是这条缓存链的对照实验。

第二轮新增的「ID 不匹配就拒绝」本身是正确的防御，但它把「解析不到」包装成了「参数/数据异常」，掩盖了真正缺失的按 ID 直取能力。

## 三、修改建议

### P0：给 `topicDetailById` 补一条真正的「按 ID」分支

新增一跳，放在第 1 跳之前（或作为最后一跳兜底），要求返回体 `entityId == id` 才接受：

1. 试 `/v6/topic/tagDetail?id=<id>`（现有 `topicDetail()` 只传 `tag`，接口可能同时支持 `id`，需真机验证一次）。
2. 若上述不可用，用 `/v6/topic/tagFeedList?id=<id>&type=feed&page=1` 取该话题最新一条动态，从 `message` 内的 `/t/<urlencoded tag>` 链接还原话题名，再走 `topicDetail(tag=名称)` 取详情，最后用 `entityId == id` 校验。这条纯客户端兜底不依赖新接口，且 `tagFeedList` 的 `id` 参数在站点侧已存在（话题页 tab 的 `type=feed&id=…` 就是这么拼的）。

同时把「mismatch」从终态错误改成**继续尝试下一跳**，只在全部跳数用尽后才报歧义。

### P0：错误分类，区分「不存在 / 暂不可用 / 解析歧义」

当前三种情况混在一起，调用方无法判断是否该重试。建议返回值带 `retryable` 与 `reason`：

| 情况 | 现状 | 建议 |
|---|---|---|
| 接口 `-5` 且各跳均无同名结果 | `话题不存在` | 保持，`retryable=false` |
| 接口 `-3` | `话题暂不可用` | `retryable=true` |
| 各跳返回了别的话题 | `已拒绝该结果` | 改为 `resolved_candidate` 附候选 `{id,title}`，并明确「按名字解析到的是别的 ID」，`retryable=false` |

### P1：`get_topic(tag=…)` 的 `auto` 歧义要显式暴露

`tag="小米18"` 在 `auto` 下命中 product 5754，而同名话题 29199 存在且不是 product 的结果。建议 `auto` 返回体附 `candidates: [{id, title, entityType}]`（来自 `topicSearch`），让调用方不必猜 `entity_type`。

### P1：列表接口再瘦身

`list_topic_posts` 单页原始输出仍在 30 KB 量级（19 条 × 十几个字段 + 每条约 500 字正文），上游会被截断。建议：

1. `summary` 模式下 `message` 截断 500 → 200 字符；
2. `image_urls` 只留首图；
3. 增加可选 `fields` 参数，未指定时按 `SUMMARY_FIELDS` 输出。

### P2：字段类型归一

同一语义字段在不同工具里类型不一致，调用方要写两套解析：

- `likenum` / `replynum`：`list_topic_posts` 里是 number，`search_content` 里是 string；
- `id` / `entityId` / `dateline`：`get_topic` 的 tag 分支返回 number，`searchTag` 分支返回 string（见 29199 返回体 `"id":"29199"`、`"_queryTotal":21`）。

建议在 `render()` 里统一：数值字段统一 number（可解析时），缺失给 `null` 而不是省略。

### P2：`list_topic_posts` 的隐藏入参

`list_topic_posts` 的 schema 里没有 `title`，但多传不会报错（`additionalProperties=false` 未在服务端校验），本轮传入 `title` 被静默忽略。建议要么补 `title` 为可选（可省一次解析），要么在参数校验处显式拒绝未知字段。

## 四、修复优先级

1. **按 ID 直取分支 + mismatch 不再短路**（P0，决定 `get_topic(topic_id)` / `list_topic_posts` / `search_content(within_topic=<id>)` 三者能否稳定可用）；
2. **错误分类与 `retryable`**（P0，决定调用方能否自动重试）；
3. `auto` 歧义候选、列表瘦身（P1）；
4. 类型归一、未知参数校验（P2）。
