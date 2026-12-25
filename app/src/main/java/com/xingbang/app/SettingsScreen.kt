package com.xingbang.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen() {
    val scope = rememberCoroutineScope()
    var apiBase by remember { mutableStateOf(SettingsStore.apiBase) }
    var token by remember { mutableStateOf(SettingsStore.githubToken) }
    var accel by remember { mutableStateOf(SettingsStore.downloadAccel) }
    var wifiOnly by remember { mutableStateOf(SettingsStore.wifiOnly) }
    var testState by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = 10.dp, bottom = 2.dp)
        ) {
            Text(
                "设置",
                fontSize = 22.sp,
                fontWeight = FontWeight.ExtraBold,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                "网络、下载与本地存储",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        SectionLabel("网络线路")
        SettingsCard {
            OutlinedTextField(
                value = apiBase,
                onValueChange = {
                    apiBase = it
                    SettingsStore.updateApiBase(it)
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("自定义 API 地址") },
                supportingText = {
                    Text("留空使用 https://api.github.com；可填写兼容 GitHub REST 的 API 反代地址。", fontSize = 11.sp)
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp)
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = token,
                onValueChange = {
                    token = it
                    SettingsStore.updateGithubToken(it)
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("GitHub Token（可选）") },
                supportingText = {
                    Text("只读公开仓库权限即可；仅保存在本机。填写后接口额度提高到 5,000 次/小时、搜索 30 次/分钟。", fontSize = 11.sp)
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                visualTransformation = PasswordVisualTransformation()
            )
        }
        Text(
            "匿名访问 GitHub 接口限额很低（60 次/小时、搜索 10 次/分钟），经常加载失败时建议填写只读 Token。",
            fontSize = 11.sp,
            lineHeight = 16.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 6.dp)
        )

        SectionLabel("下载加速")
        SettingsCard {
            OutlinedTextField(
                value = accel,
                onValueChange = {
                    accel = it
                    SettingsStore.updateDownloadAccel(it)
                    testState = null
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("下载加速代理地址") },
                placeholder = { Text("https://gh-proxy.org/") },
                supportingText = {
                    Text("支持前缀拼接，或 {url} / {url_raw} 模板；留空则直连。仅作用于 Release 文件下载。", fontSize = 11.sp)
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp)
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = {
                        testing = true
                        testState = "测试中…"
                        scope.launch {
                            val res = withContext(Dispatchers.IO) { AccelTester.test(accel) }
                            testing = false
                            testState = res.fold(
                                onSuccess = { "可用 · ${it} ms" },
                                onFailure = { "失败：${it.message ?: "连接失败"}" }
                            )
                        }
                    },
                    enabled = !testing && accel.isNotBlank(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(if (testing) "测试中…" else "测试加速地址", fontSize = 12.5.sp)
                }
                Spacer(Modifier.width(10.dp))
                val st = testState
                if (st != null) {
                    Text(
                        text = st,
                        fontSize = 12.sp,
                        color = if (st.startsWith("可用")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(start = 10.dp)
                    )
                }
            }
        }
        Text(
            "示例：前缀模式 https://gh-proxy.org/ ，或模板 https://example.com/?url={url}。加速站能看到下载链接与 IP，请只下载公开资源。",
            fontSize = 11.sp,
            lineHeight = 16.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 6.dp)
        )

        SectionLabel("下载与存储")
        SettingsCard {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "仅 Wi-Fi 下载",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        "移动网络下不开始新的下载任务",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = wifiOnly, onCheckedChange = {
                    wifiOnly = it
                    SettingsStore.updateWifiOnly(it)
                })
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "保存位置",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    "Download/星榜",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        SectionLabel("关于")
        SettingsCard {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "版本",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    "0.2.0 · MVP",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Text(
            "星榜是非官方 GitHub 客户端，与 GitHub, Inc. 无关联。项目数据来自 GitHub 公共接口；Release 文件由第三方开源项目提供，请自行确认许可与安全性。下载的文件不会自动安装。",
            fontSize = 11.sp,
            lineHeight = 17.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp)
        )
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.8f)),
        shadowElevation = 1.dp
    ) {
        Column(Modifier.padding(12.dp), content = content)
    }
}
