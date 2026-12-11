# MCP 工具第二轮实测（2026-12-11 下午）

对部署版只读 MCP 工具做回归验证。相比首轮报告（`docs/mcp-tool-retest-2026-12-11.md`），部署版本已包含 `entity_type`、`raw`、`topicById` 缓存等新代码，因此本轮重点复核「首轮缺陷是否修复」与「`topic_id` 语义是否可靠」。

## 结论速览

| 用例 | 结果 |
|---|---|
| `get_topic(tag="鸿蒙NEXT")` | 通过，113206 |
| `get_topic(tag="旅行")` | 通过，但返回 **15066「旅行志」**（请求名 14358「旅行」）|
| `get_topic(tag="数码日常")` | 通过，126930 |
| `get_topic(tag="相机")` | 通过，17210 |
| `get_topic(tag="摄影")` 后 `topic_id="11438"` | 通过 |
| `get_topic(topic_id="113206")` | 通过 |
| `get_topic(topic_id="14358")` | **返回 15066，id 与请求不一致** |
| `get_topic(topic_id="123456")` | **返回 12026**（标题恰好为 123456） |
| `get_topic(topic_id="华为鸿蒙")` | 通过，49938（非数字也被当 tag 接受） |
| `get_topic(topic_id="小米18")` | 通过，29199 |
| `get_topic(topic_id="12840")` 冷调用 | **失败** `话题不存在（错误码 -5）` |
| `get_topic(tag="华为主题")` 后 `topic_id="12840"` | 通过（同一 ID，冷热结果相反） |
| `get_topic(topic_id="29199")` | 首次**失败 -5**，同会话稍后**成功** |
| `get_topic(topic_id="108439")` × 4 | 4 次全部失败 -5 |
| `get_topic(topic_id="142748")` | 通过（首轮同样入参失败） |
| `get_topic(topic_id="100000" / "999999999" / "143000")` | 失败 -5（符合预期） |
| `get_topic(topic_id="12345678")` | 失败 `话题暂不可用（错误码 -3）` |
| `get_topic(topic_id="5754" 等 product ID)` | 正确报错 `ID 5754 对应的不是话题（实体类型：product）` |
| `get_topic(topic_id="113206", raw=false/true)` | 通过，字段裁剪与原文开关生效 |
| `get_topic(tag="鸿蒙NEXT", entity_type="product")` | 返回 `没有找到内容`（可接受） |
| `get_topic(tag="鸿蒙NEXT", entity_type="bogus")` | 正确拒绝 `不支持的话题实体类型：bogus` |
| `list_topic_posts(142748)` | **通过**，2 条，`next_cursor` 正常 |
| `list_topic_posts(113206, page=1)` | **通过**，21 条，含 sponsorCard 卡位 |
| `list_topic_posts(113206, page=2)` | **通过**，17 条，游标衔接正常 |
| `search_content(feed_type="article")` | **通过**，返回 `feedArticle` 动态 |
| `search_content(category="topic", query="142748" / "108439")` | 返回空列表（不支持按数字 ID 搜话题） |

## 已修复（首轮缺陷二、三与返回体问题）

1. `list_topic_posts` 不再恒空：`142748`、`113206` 第 1/2 页均有数据，`next_page`/`next_cursor` 正确衔接。
2. `feed_type="article"` 已能出数（`feedTypeName=图文`、`entityTemplate=feedArticle`），非法值仍能报错。
3. `raw` 开关与紧凑字段已生效；`entity_type` 参数可用且校验严格。
4. 传入 product ID 时不再静默返回空，而是明确报实体类型。

## 缺陷一（仍未解决）：`topic_id` 并非按 ID 解析

`get_topic` 走 `topicById(id)` → `repository.topicDetailById(id)`，其回退链为：

```
newTagDetail(tag = id)   // 把数字当话题名
→ tagDetail(tag = id)    // 同上
→ searchTag(q = id)      // 当关键词搜
→ product/detail(id = id)
```

也就是说 `topic_id` 只是「把字符串塞进 tag 参数重试」，并没有直接按 ID 取话题的接口分支。直接后果：

- `topic_id="123456"` 返回 id 12026、标题为「123456」的话题，而不是 123456 号话题（后者不存在）。调用方无法察觉自己拿到的是别的话题。
- `topic_id="华为鸿蒙"`、`topic_id="小米18"` 这类**非数字**入参也能成功，说明参数语义已从「数字 ID」退化为「ID 或名字」，与 `tag` 重复。
- 服务端存在话题合并时，ID 会被静默改写成另一个 ID：`14358`（旅行）返回 15066（旅行志），返回体 `id` 与请求值不一致且无任何提示。

## 缺陷二（未解决，本轮主要问题）：冷查询不稳定，同参不同果

同一会话内同一 ID 多次调用结果不一致：

- `12840`：冷调用失败 -5 → 先用 `tag="华为主题"` 命中后，再传 `topic_id="12840"` 成功。
- `29199`：连续两次失败 -5 → 稍后再查成功。
- `108439`：连续 4 次全部失败 -5。
- `142748`：首轮失败，本轮成功。

原因可从代码推出：回退链上每一跳的 `-3`/`-5` 都被当成「不存在」，最终返回的错误码取决于最后一跳，且成功后会写入 `topicCache`，于是「热了才通」。后果是调用方无法区分「话题确实不存在」「话题 ID 解析不到」和「接口临时报错」，重试与否只能靠猜。

建议：把 `-3`（暂不可用）与 `-5`（不存在）分开处理；回退链任一跳出现临时性错误时整体判定为可重试错误，而不是降级成「不存在」；解析成功但 `id != 请求 id` 时在返回体里显式标注 `resolved_from`。

## 其他观察

1. **返回体依然过大**：`list_topic_posts` 单页原始输出 64 KB ~ 78 KB，上游被截断，调用方实际只看得到前几条。默认裁剪对 `items` 内的字段保留仍偏多（`message_status`、`is_html_article`、`targetRow`、`device_title`、`search_category` 等），建议列表接口默认只留 `id/title/message(截断)/username/dateline_text/likenum/replynum/image_urls/url`。
2. **首页混入非动态卡位**：`113206` 第 1 页含 2 条 `entityType=card`（`sponsorCard`）、第 2 页 1 条，`count` 把它们算进去了（21 条里含卡位），与「动态条数」语义不符。
3. **按 ID 搜话题不可用**：`search_content(category="topic", query="<数字ID>")` 恒空，话题只能靠名字搜到；若要支持「已知 ID 反查标题」，需要单独接口。
4. **`-3` 文案**：`话题暂不可用（错误码 -3）` 对 8 位不存在 ID 也会出现，容易与真正的临时故障混淆。
