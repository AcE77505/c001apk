# CI：Robolectric 运行时的 429 与重试

## 现象

`Protocol core and UI tests` 步骤失败，`:app:testDebugUnitTest` 里几十个 Robolectric 用例全是同一个 `classMethod FAILED`：

```
java.lang.AssertionError at MavenArtifactFetcher.java:129
    Caused by: java.util.concurrent.ExecutionException at AbstractFuture.java:292
        Caused by: java.io.IOException at HttpURLConnection.java:2034
```

展开测试报告能看到真正的根因：

```
java.io.IOException: Server returned HTTP response code: 429 for URL:
https://repo1.maven.org/maven2/org/robolectric/android-all-instrumented/15-robolectric-13954326-i7/...
```

## 原因

Robolectric 并不在构建期解析 `android-all`，而是在**测试运行期**自己去 Maven Central 下载约 200 MB 的运行时 jar。
Maven Central 对共享的 CI 出口地址会返回 **429 Too Many Requests**，于是所有依赖该运行时的用例在初始化阶段一起失败。
这与被测代码无关：同一个 commit 重跑既可能成功也可能失败。

失败只出现在 `@Config(sdk = [35])` 的用例上；`@Config(sdk = [27])` 的那一组要另下一个 jar，失败形态一致。

## 改法

`.github/workflows/android.yml` 的测试步骤做了三件事：

1. **换镜像**：用 `-Probolectric.repo=https://maven-central.storage-download.googleapis.com/maven2`
   指向 Google 的 Maven Central 镜像。仓库早已支持的 `robolectric.repo` Gradle 属性会把它写成
   `robolectric.dependency.repo.url` 系统属性，Robolectric 的下载器据此改地址。
2. **缓存运行时**：`actions/cache` 缓存 `~/.m2/repository/org/robolectric`。命中后连下载都不会发生，
   这是最彻底的一层保护。
3. **只对下载失败重试**：最多 3 次，且仅当日志里出现 `MavenArtifactFetcher` 或
   `Server returned HTTP response code: 429` 时才重试。真正的断言失败立刻退出，不会被重试掩盖成“偶发”。

## 判读

以后再看到成批的 `classMethod FAILED` 伴随 `MavenArtifactFetcher`，先按外部依赖问题处理，不要去找代码。
只有失败用例分散、各自报不同断言错误时才是逻辑问题。
