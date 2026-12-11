# MCP 工具复测报告（2026-12-11）

对 `copilot/add-mcp-support` 分支上实现的只读 MCP 工具做第二轮验证，重点复核首轮发现的问题项。

## 结论速览

| 用例 | 结果 |
|---|---|
| `get_topic(tag="小米18")` | 通过，返回 product 5754 |
| `get_topic(tag="小米18点评有礼")` | 通过，返回 topic 142748 |
| `get_topic(topic_id="142748")` | **失败**，`话题不存在（错误码 -5）` |
| `get_topic(topic_id="29199")` | **失败**，`话题不存在（错误码 -5）` |
| `list_topic_posts(142748, page=1)` | **失败**，空列表 |
| `list_topic_posts(142748, page=2)` | **失败**，空列表 |
| `list_topic_posts(29199)` | **失败**，空列表 |
| `list_topic_posts(5754)`（product ID） | **失败**，空列表 |
| `search_content(within_topic="142748")` | **失败**，`话题不存在（错误码 -5）` |
| `search_content(within_topic="小米18")` | 通过，86 条 |
| `search_content(within_topic="小米18点评有礼")` | 通过 |
| `search_content(feed_type="feed")` | 通过，5000 条 |
| `search_content(feed_type="video")` | 通过，22 条 |
| `search_content(feed_type="rating")` | 通过，2181 条 |
| `search_content(feed_type="article")` | **失败**，空列表且不报错 |
| `search_content(feed_type="bogus_type_xyz")` | 通过，正确拒绝「不支持的动态类别」 |
| `get_post("75546636")` | 通过，字段完整 |
| `get_comments("75545257")` | 通过，含嵌套回复 |
| `get_user("999999999999")` | 通过，`用户不存在（错误码 -1）` |
| `get_post("1")` | 通过，`内容不存在或已被删除（错误码 -2）` |

## 缺陷一：数字 topic_id 全线不被识别（严重）

`get_topic` 与 `search_content` 的 `within_topic` 参数都只接受话题名，传数字 ID 一律返回 `话题不存在（错误码 -5）`。

判据：同一个 ID `142748` 由 `get_topic(tag="小米18点评有礼")` 成功解析得到，随即作为 `topic_id` 传入却报不存在。`29199` 同理，该话题在 `search_content(category="topic")` 的结果中可见。

推断：数字 ID 未能正确转换 / 走了另一条未实现的参数分支。

连带影响：`list_topic_posts` 唯一入参就是 `topic_id`，因此在缺陷一修复前该工具不可能返回任何数据。

## 缺陷二：`list_topic_posts` 恒定返回空

在 4 个不同 topic_id、第 1 页与第 2 页、以及传 product ID 的情况下，均返回：

```json
{"page":1,"items":[],"count":0,"next_page":null,"next_cursor":null}
```

无错误提示。失败静默是主要问题：调用方无法区分「该话题确实无内容」与「工具失效」。建议在数据源返回错误或解析失败时显式报错。

## 缺陷三：`feed_type="article"` 静默返回空

`video`、`rating`、`feed` 均能正常出数，`article` 单独返回空列表且不报错。

判据：`get_topic(5754)` 返回的 `tabList` 中明确存在 `article` 页，URL 为 `/page?url=%2Fproduct%2FfeedList%3F...%26type%3Darticle...`，说明站点侧支持该类型。已对齐的映射为 `video -> type=13`、`rating -> type=5`，`article` 对应的取值疑似填错或遗漏。

注意非法值（如 `bogus_type_xyz`）能正确报错，合法值反而静默为空，这一组合最容易误导调用方。

## 其他观察（非阻断）

1. **返回体过大**：单次调用原始响应 34 KB ~ 76 KB，上游会被截断，实际只能看到首条。建议在 MCP 层做字段裁剪（正文、作者、时间、图片、互动数、id 即可），原始字段改为可选开关。
2. **`get_comments` 的 `count` 语义**：`count` 为顶层评论条数，不含嵌套回复，与动态的 `replynum` 不一致，易误读。
3. **`get_topic` 的 tag 解析偏向 product**：`tag="小米18"` 命中机型 product 5754，而同名话题是 29199。这使「`get_topic` → `list_topic_posts`」的串联用法天然中断，建议支持按实体类型过滤或返回匹配候选。

## 建议修复优先级

1. 数字 `topic_id` 解析（缺陷一），为 `list_topic_posts` 可用性的前置条件；
2. `list_topic_posts` 的空结果与错误区分（缺陷二）；
3. `feed_type="article"` 的类型映射（缺陷三）；
4. 列表类返回增加字段裁剪或 `raw=false` 开关。
