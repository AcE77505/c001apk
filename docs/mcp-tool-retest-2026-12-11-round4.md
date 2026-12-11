# MCP 工具第四轮修复记录（2026-12-11 傍晚）

本轮针对第三轮报告（`mcp-tool-retest-2026-12-11-round3.md`）里未解决的核心缺陷做代码修复，并让 CI 重新编译通过。

## 一、要修的两个问题

1. **`list_topic_posts` 传 `title` 变成必填，不传必失败**：第三轮把 `title` 做成「命中即用、不命中回退」，实际实现里 `hint != null` 分支一旦查到空就整条链路短路，导致不传 `title` 时校验链拿话题 id 去和 `tid` 严格相等，必然拒绝。
2. **`title` 拼错静默返回空**：`{"items":[],"count":0}` 让调用方误判成「该话题没内容」，而不是「参数写错了」。

## 二、根因

实测 `raw=true` 的输出已经给出确证：

- 酷安话题「酷安」：`"tid": 3000010190, "ttitle": "酷安"` ← 真实 topic id 是 **10190**
- SnowDock 话题：`"tid": 3000142535, "turl": "/t/SnowDock"` ← 真实 topic id 是 **142535**

即 **`tid` = 话题 id + 3,000,000,000**。原校验拿 `tid` 与 `topic_id` 做严格相等，二者永远不等，所以「ID 不匹配」是必然而非偶发。

## 三、改动

### `core/.../net/CoolapkRepository.kt`

- 新增常量 `TOPIC_TID_OFFSET = 3_000_000_000L`，并给出真实样例注释。
- `topicDetailById` 的 `matchesId` 改为容忍该偏移：`id` / `entityId` / `tid` 任一命中即视为同一话题。
- `topicNameFromFeed` 重写：
  - 只接受**确实属于该话题**的动态（`tid - OFFSET == id`，或 `tid == 0` 表示未挂实体）来提供话题名——挂在商品下的动态 `ttitle` 是商品名，会解析错实体。
  - 名字来源扩展为 `turl` → `url` → `ttitle`；`/t/<数字>` 这类链接本身是 id，名字改从 `ttitle` 取。
  - 除原有 `tagFeedList?id=` 外，再走一次 `page/dataList` 的 tab URL 形式，覆盖只认 tab URL 的部署。

### `app/.../mcp/McpTools.kt`

- `title` 从「必填式」改回**真正可选**：不传时按 id 正常解析，链路不再短路。
- `title` 命中且属于该话题时仍省掉一次 id 解析（保留第三轮的优化）。
- 新增 `belongsToTopic`：用 `tid` 偏移判断动态是否真属于 `topic_id`；调用方给的名字即使能查到动态，若 `tid` 指向别的话题也不采用。
- **名字不符时报参数错误**而不是空列表：

  ```json
  {"error":"title 与 topic_id 不符：ID 10190 对应的话题是「酷安」，不是「随便写个错名字」",
   "reason":"title_mismatch","retryable":false,"topic_id":"10190","resolved_title":"酷安"}
  ```

- `topicFailure` 增加可选 `reason` 参数，`LoadResult.Empty` 现在明确报 `reason: not_found`。
- 工具描述与 `title` 参数的 schema 描述同步说明新行为。

### `app/src/test/.../McpToolsTest.kt`

新增两条用例：

- `topicPostsAcceptATitleThatMatchesButRejectAMisspeltOne`：名字对 → 成功且只发一次 name 请求；名字错 → `title_mismatch` + `resolved_title`。
- `aTitleHintCannotAnswerForAnotherTopicsId`：用 14715 的名字喂 10190，动态 `tid` 证明属于别的话题 → 拒绝并回填正确名字。

## 四、CI 结果

`copilot/add-mcp-support` 上重新编译通过：`Build unsigned APK`、`Protocol core and UI tests` 均 success，产出 `c001apk-unsigned`（约 4.6 MB）。

> 注：上一轮（run #22）出现的 29 个 `classMethod FAILED` 是 Robolectric 下载 `android-all` jar 时的 `MavenArtifactFetcher` 网络 IOException，与代码无关；重跑即消失。
