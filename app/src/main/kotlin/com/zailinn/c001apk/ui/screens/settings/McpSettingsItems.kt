package com.zailinn.c001apk.ui.screens.settings

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.zailinn.c001apk.data.SettingKeys
import com.zailinn.c001apk.mcp.McpForegroundService
import com.zailinn.c001apk.mcp.MCP_PORT
import com.zailinn.c001apk.ui.screens.appContainer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.SocketException

@Composable
internal fun McpSettingsItems() {
    val app = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by app.settings.settings.collectAsState()
    val addresses = remember { networkAddresses() }
    val endpointList = addresses.map { "http://$it:$MCP_PORT/mcp" }

    ListItem(
        headlineContent = { Text("启用 MCP 服务") },
        supportingContent = {
            Text("开启后本机持续运行只读 MCP 服务，默认监听所有网络接口，局域网设备可访问。启用时会请求忽略电池优化。")
        },
        leadingContent = { Icon(Icons.Outlined.Hub, null) },
        trailingContent = {
            Switch(
                checked = settings.mcpEnabled,
                onCheckedChange = { enabled ->
                    scope.launch {
                        setMcpEnabled(app, context, enabled)
                    }
                },
            )
        },
    )

    if (settings.mcpEnabled) {
        ListItem(
            headlineContent = { Text("MCP 地址") },
            supportingContent = {
                Text(
                    endpointList.ifEmpty { listOf("http://127.0.0.1:$MCP_PORT/mcp") }.joinToString("\n") +
                        "\n传输：Streamable HTTP · 无认证",
                )
            },
            leadingContent = { Icon(Icons.Outlined.Hub, null) },
            modifier = Modifier.clickable {
                copy(context, endpointList.firstOrNull() ?: "http://127.0.0.1:$MCP_PORT/mcp")
                app.toast("MCP 地址已复制")
            },
        )
        ListItem(
            headlineContent = { Text("访问范围") },
            supportingContent = {
                Text(
                    "无认证；同一局域网内的设备均可直接调用。只读工具仍会使用本应用账号访问内容，请仅在可信网络启用。",
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            leadingContent = { Icon(Icons.Outlined.Wifi, null) },
        )
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
            Text(
                "支持：读取动态正文与图片、评论、用户资料与发布内容、话题详情与动态、全局或话题内多类型搜索。所有工具只读。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private suspend fun setMcpEnabled(
    app: com.zailinn.c001apk.AppContainer,
    context: Context,
    enabled: Boolean,
) {
    app.settings.set(SettingKeys.mcpEnabled, enabled)
    if (enabled) {
        app.settings.settings.first { it.mcpEnabled }
        McpForegroundService.start(context)
        requestBatteryExemption(context, app::toast)
    } else {
        McpForegroundService.stop(context)
    }
}

private fun requestBatteryExemption(context: Context, showMessage: (String) -> Unit) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
    val power = context.getSystemService(PowerManager::class.java)
    if (power.isIgnoringBatteryOptimizations(context.packageName)) return
    val request = Intent(
        android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.parse("package:${context.packageName}"),
    )
    try {
        context.startActivity(request)
    } catch (_: ActivityNotFoundException) {
        showMessage("无法打开电池优化设置，请在系统设置中允许 c001apk 后台运行")
    } catch (_: SecurityException) {
        showMessage("系统未允许申请忽略电池优化，请检查系统设置")
    }
}

private fun copy(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java)
        .setPrimaryClip(ClipData.newPlainText("c001apk MCP", text))
}

private fun networkAddresses(): List<String> = try {
    NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        .asSequence()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList().asSequence() }
        .filterIsInstance<Inet4Address>()
        .filter { it.isSiteLocalAddress && !it.isLoopbackAddress }
        .map { it.hostAddress }
        .distinct()
        .sorted()
        .toList()
} catch (_: SocketException) {
    emptyList()
}
