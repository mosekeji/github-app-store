package com.xingbang.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale


@Composable
fun SettingsScreen() {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var apiBase by remember { mutableStateOf(SettingsStore.apiBase) }
    var token by remember { mutableStateOf(SettingsStore.githubToken) }
    var accel by remember { mutableStateOf(SettingsStore.downloadAccel) }
    var wifiOnly by remember { mutableStateOf(SettingsStore.wifiOnly) }
    var testState by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    var trBase by remember { mutableStateOf(SettingsStore.translateApiBase) }
    var trKey by remember { mutableStateOf(SettingsStore.translateApiKey) }
    var trModel by remember { mutableStateOf(SettingsStore.translateModel) }
    var trTest by remember { mutableStateOf<String?>(null) }
    var trTesting by remember { mutableStateOf(false) }
    var cacheCount by remember { mutableIntStateOf(TranslationCache.count()) }

    val scrollState = rememberScrollState()
    val density = LocalDensity.current
    val sectionY = remember { mutableStateMapOf<Int, Int>() }
    var columnTop by remember { mutableIntStateOf(0) }
    val jumpOffset = with(density) { 8.dp.roundToPx() }
    val activeProbe = with(density) { 140.dp.roundToPx() }
    val activeSection by remember {
        derivedStateOf {
            var idx = 0
            for (i in 0..4) {
                val y = sectionY[i]
                if (y != null && (y - columnTop) <= activeProbe) idx = i
            }
            idx
        }
    }
    val chips = listOf("接口线路", "下载线路", "项目汉化", "存储与下载", "关于")

    fun Modifier.trackSection(index: Int) = onGloballyPositioned { coords ->
        sectionY[index] = coords.positionInRoot().y.toInt()
    }

    fun jumpTo(index: Int) {
        val y = sectionY[index] ?: return
        val target = (scrollState.value + (y - columnTop) - jumpOffset).coerceAtLeast(0)
        scope.launch { scrollState.animateScrollTo(target) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { columnTop = it.positionInRoot().y.toInt() }
            .verticalScroll(scrollState)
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

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp, bottom = 2.dp)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            chips.forEachIndexed { index, label ->
                val selected = activeSection == index
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(
                            if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface
                        )
                        .border(
                            1.dp,
                            if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outline,
                            RoundedCornerShape(9.dp)
                        )
                        .clickable { jumpTo(index) }
                        .padding(horizontal = 9.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = label,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
                        color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // ---------------- 运行状态总览 ----------------
        val statusUpdating = NetworkConfig.updating
        val statusOk = NetworkConfig.okCount()
        val statusTotal = NetworkConfig.mirrors.size
        val statusBestIp = NetworkConfig.apiIpRanked.filter { it.ok }.minByOrNull { it.latencyMs }
        val statusBestMirror = NetworkConfig.apiMirrorRanked.filter { it.ok }.minByOrNull { it.latencyMs }
        val statusFastest = NetworkConfig.ranked.filter { it.ok }.minByOrNull { it.latencyMs }
        val statusTime = if (NetworkConfig.lastUpdatedAt > 0) {
            SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(NetworkConfig.lastUpdatedAt))
        } else null
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            shadowElevation = 1.dp
        ) {
            Column(Modifier.padding(start = 13.dp, end = 13.dp, top = 11.dp, bottom = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "运行状态",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(7.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (statusUpdating) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary)
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            if (statusUpdating) "正在测速" else "自动选择中",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                StatusLine(
                    label = "接口线路",
                    value = when {
                        NetworkConfig.apiLatencyMs >= 0 -> "直连 · ${NetworkConfig.apiLatencyMs} ms"
                        statusBestIp != null -> "优选 IP · ${statusBestIp.latencyMs} ms"
                        statusBestMirror != null -> "匿名反代 · ${statusBestMirror.latencyMs} ms"
                        else -> "不可用"
                    },
                    ok = NetworkConfig.apiLatencyMs >= 0 || statusBestIp != null || statusBestMirror != null
                )
                StatusLine(
                    label = "下载镜像",
                    value = if (statusTotal == 0) "尚未更新" else "$statusOk/$statusTotal 条可用" +
                        (statusFastest?.let { " · 最快 ${it.latencyMs} ms" } ?: ""),
                    ok = statusOk > 0
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (statusTime != null) "$statusTime 更新 · 来源 ${NetworkConfig.source}" else "尚未更新 · 使用内置线路",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = { scope.launch { NetworkConfig.refresh(context, manual = true) } },
                        enabled = !statusUpdating,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                    ) {
                        Text("重新测速", fontSize = 11.sp, fontWeight = FontWeight.ExtraBold)
                    }
                }
            }
        }

        // ---------------- 接口线路 ----------------
        SectionHead(
            modifier = Modifier.trackSection(0),
            icon = Icons.Filled.Public,
            tint = MaterialTheme.colorScheme.primary,
            iconBg = MaterialTheme.colorScheme.primaryContainer,
            title = "接口线路",
            subtitle = "GitHub API · Token · 当前路由"
        )
        SettingsCard {
            val bestIp = NetworkConfig.apiIpRanked.filter { it.ok }.minByOrNull { it.latencyMs }
            val bestApiMirror = NetworkConfig.apiMirrorRanked.filter { it.ok }.minByOrNull { it.latencyMs }
            val apiRows = listOf(
                Triple(
                    "API 直连（系统 DNS）",
                    if (NetworkConfig.apiLatencyMs >= 0) "${NetworkConfig.apiLatencyMs} ms" else "不可用",
                    NetworkConfig.apiLatencyMs >= 0
                ),
                Triple(
                    "API 优选 IP 直连",
                    bestIp?.let { "${it.prefix} · ${it.latencyMs} ms" } ?: "不可用",
                    bestIp != null
                ),
                Triple(
                    "匿名 API 反代",
                    bestApiMirror?.let { "${it.prefix.toHttpUrlOrNull()?.host ?: it.prefix} · ${it.latencyMs} ms" } ?: "不可用",
                    bestApiMirror != null
                )
            )
            SubHead("当前线路", "自动选择")
            apiRows.forEach { (label, value, ok) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = label,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = value,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(vertical = 8.dp))
            val apiBaseValid = apiBase.isBlank() ||
                (apiBase.trim().startsWith("https://") && apiBase.trim().toHttpUrlOrNull() != null)
            AutoSave(apiBase, enabled = apiBaseValid) {
                val v = it.trim()
                if (v != SettingsStore.apiBase) {
                    SettingsStore.updateApiBase(v)
                    GithubApi.clearCache(clearDisk = true)
                }
            }
            OutlinedTextField(
                value = apiBase,
                onValueChange = { apiBase = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("自定义 API 地址") },
                isError = !apiBaseValid,
                supportingText = {
                    Text(
                        if (!apiBaseValid) "地址无效：必须是以 https:// 开头的完整地址，未保存。"
                        else "留空使用 https://api.github.com；可填写兼容 GitHub REST 的 API 反代地址。",
                        fontSize = 11.sp
                    )
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp)
            )
            Spacer(Modifier.height(8.dp))
            AutoSave(token) {
                val v = it.trim()
                if (v != SettingsStore.githubToken) {
                    SettingsStore.updateGithubToken(v)
                    GithubApi.clearCache(clearDisk = true)
                }
            }
            OutlinedTextField(
                value = token,
                onValueChange = { token = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("GitHub Token（可选）") },
                supportingText = {
                    Text("只读公开仓库权限即可；仅保存在本机。填写后接口额度提高到 5,000 次/小时、搜索 30 次/分钟。", fontSize = 11.sp)
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                visualTransformation = PasswordVisualTransformation()
            )
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "直连失败时允许经加速线路转发 Token",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        "默认关闭更安全；开启后令牌会经白名单可信镜像（gh-proxy.org / gh-proxy.com）转发，包括账号接口与写操作；远程配置新增的镜像始终匿名，不会收到令牌。",
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = SettingsStore.tokenViaMirror,
                    onCheckedChange = {
                        SettingsStore.updateTokenViaMirror(it)
                        GithubApi.clearCache()
                    }
                )
            }
            NoteToggle(
                summary = "匿名限额 60 次/小时，经常失败建议填写只读 Token",
                detail = "匿名访问 GitHub 接口限额较低（60 次/小时、搜索 10 次/分钟），经常加载失败时建议填写只读 Token。\n" +
                    "API 请求优先用测速选出的可用 IP 直连（只在本 App 内解析，不改系统 DNS、不装证书）；填写 Token 后，首页、搜索、README 等公开只读请求在直连失败时仍会自动切到匿名公共反代（不携带 Token）。\n" +
                    "带 Token 的账号/管理请求优先直连或自定义 API 地址；默认不经过公共服务。直连失败时可手动开启「经加速线路转发 Token」，开启后所有带令牌请求（含「我的」账号接口、打星、建仓等写操作）仅限编译期白名单内的可信镜像，远程配置新增的镜像不会收到令牌。关闭时仅公开只读请求使用匿名线路。"
            )
        }

        // ---------------- 下载线路 ----------------
        SectionHead(
            modifier = Modifier.trackSection(1),
            icon = Icons.Filled.Bolt,
            tint = MaterialTheme.colorScheme.secondary,
            iconBg = MaterialTheme.colorScheme.secondaryContainer,
            title = "下载线路",
            subtitle = "下载镜像 · 测速 · 自定义代理"
        )
        SettingsCard {
            val updating = NetworkConfig.updating
            val okCount = NetworkConfig.okCount()
            val totalCount = NetworkConfig.mirrors.size
            val timeText = if (NetworkConfig.lastUpdatedAt > 0) {
                SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(NetworkConfig.lastUpdatedAt))
            } else null
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "自动选择加速线路",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        "先测延迟，再对前几名实测 256KB 吞吐；失败自动切下一条",
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = SettingsStore.mirrorsEnabled,
                    onCheckedChange = { SettingsStore.updateMirrorsEnabled(it) }
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "头像与 README 图片经加速线路加载",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        "头像与 README 图片直连与支持图片的镜像并行竞速，取先返回的有效图片；不携带 Token",
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = SettingsStore.avatarAccel,
                    onCheckedChange = { SettingsStore.updateAvatarAccel(it) }
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = when {
                        updating -> "正在拉取配置并测速…"
                        timeText != null -> "$okCount/$totalCount 条可用 · $timeText 更新 · 来源 ${NetworkConfig.source}"
                        else -> "尚未更新，当前使用内置线路"
                    },
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                if (updating) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    TextButton(
                        onClick = { scope.launch { NetworkConfig.refresh(context, manual = true) } },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text("立即更新", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            val err = NetworkConfig.lastError
            if (err != null) {
                Text(
                    err,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(vertical = 8.dp))
            val ranked = NetworkConfig.ranked
            var mirrorsExpanded by remember { mutableStateOf(false) }
            val mirrorSummary = if (ranked.isEmpty()) "尚未测速" else
                "${ranked.count { it.ok }}/${ranked.size} 条可用" +
                    if (mirrorsExpanded) " · 按实测速度排序" else " · 点右侧展开"
            SubHead(
                "下载镜像",
                mirrorSummary,
                action = {
                    IconButton(
                        onClick = { mirrorsExpanded = !mirrorsExpanded },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            imageVector = if (mirrorsExpanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                            contentDescription = if (mirrorsExpanded) "收起下载镜像列表" else "展开下载镜像列表",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            )
            if (mirrorsExpanded) {
                if (ranked.isEmpty()) {
                    Text(
                        "尚未测速。点击「立即更新」获取当前可用线路。",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    val pinned = SettingsStore.pinnedMirror
                    val health = NetworkConfig.mirrorHealthSnapshot()
                    val now = System.currentTimeMillis()
                    Text(
                        "点右侧「固定」优先使用该镜像；不固定则自动选最快的。连续失败 2 次的镜像会冷却 30 分钟。",
                        fontSize = 10.5.sp,
                        lineHeight = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 4.dp)
                    )
                    ranked
                        .sortedWith(compareBy({ !it.ok }, { if (it.ok) it.latencyMs else Long.MAX_VALUE }))
                        .forEach { probe ->
                            val host = probe.prefix.substringBefore('#').toHttpUrlOrNull()?.host ?: probe.prefix
                            val h = health[probe.prefix]
                            val cooling = h != null && h.until > now
                            val isPinned = pinned == probe.prefix
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 1.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = host,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = if (probe.ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1
                                    )
                                    Text(
                                        text = buildString {
                                            if (probe.ok) {
                                                append("${probe.latencyMs} ms")
                                                if (probe.speedMbps > 0) {
                                                    append(" · ")
                                                    append(String.format(Locale.US, "%.1f", probe.speedMbps))
                                                    append(" Mbps")
                                                }
                                                append(" · ")
                                                append(NetworkConfig.sceneLabel(probe.prefix))
                                                if (cooling) append(" · 连续失败 ${h?.fails ?: 0} 次，冷却中")
                                            } else {
                                                append("不可用")
                                            }
                                        },
                                        fontSize = 10.5.sp,
                                        color = if (!probe.ok || cooling) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                TextButton(
                                    onClick = {
                                        SettingsStore.updatePinnedMirror(if (isPinned) "" else probe.prefix)
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                ) {
                                    Text(
                                        if (isPinned) "使用中" else "固定",
                                        fontSize = 11.5.sp,
                                        fontWeight = if (isPinned) FontWeight.Bold else FontWeight.Normal
                                    )
                                }
                            }
                        }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(vertical = 8.dp))
            val accelValid = accel.isBlank() || DownloadStore.isValidAccel(accel)
            AutoSave(accel, enabled = accelValid) { SettingsStore.updateDownloadAccel(it.trim()) }
            OutlinedTextField(
                value = accel,
                onValueChange = {
                    accel = it
                    testState = null
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("下载加速代理地址（可选）") },
                placeholder = { Text("https://gh-proxy.org/") },
                isError = !accelValid,
                supportingText = {
                    Text(
                        if (!accelValid) "地址无效：需以 https:// 开头、不含账号密码、不能填 GitHub 自身域名，只允许一个 {url} / {url_raw} 占位符且不超过 200 字符。"
                        else "支持前缀、#noproto、#release、#param 以及 {url} / {url_raw} 模板；留空则直连。仅作用于 Release 文件下载。",
                        fontSize = 11.sp
                    )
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
                    enabled = !testing && accel.isNotBlank() && accelValid,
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
            NoteToggle(
                summary = "测速缓存、冷却与自定义代理规则",
                detail = "启动时并发拉取 network-config.json（码云 / GitHub / jsDelivr 任一可用即可），同时测速下载镜像、API 候选 IP 和公共 API 反代；远程配置可随时热更新、不用发版。下载镜像先用 2KB 探测延迟，并校验返回文件头必须是 ZIP（拦截页 / 错误页不会被当成可用线路），再对前几名用 Range 实测 256KB 吞吐（计费网络与省流量模式下跳过吞吐，只测延迟）；测速结果缓存复用，远端配置 version 变化时自动重测。镜像连续失败 2 次冷却 30 分钟，冷却期间排到末尾但仍会重试；并发触发的刷新会合并为一次任务并共享结果。\n" +
                    "远程配置可为每个镜像声明支持场景（scenes：download / image）和跳过主机（skipHosts）；头像只走声明支持 image 的镜像并单独记录失败冷却，直连与镜像并行竞速，失败不影响该镜像继续用于下载。\n" +
                    "示例：前缀模式 https://gh-proxy.org/ ，短路径 https://example.com/#release ，参数式 https://example.com/#param ，或模板 https://example.com/?url={url}。所有地址必须 https、不含账号密码、不能是 GitHub 自身域名，模板只允许一个占位符且套用后域名不变；自定义地址优先于自动线路与固定镜像，失败后仍会自动回退到其余镜像和直连；镜像只能看到下载链接与 IP（不携带 Token），请只下载公开资源。"
            )
        }

        // ---------------- 项目汉化 ----------------
        val amber = if (isSystemInDarkTheme()) Color(0xFFFBBF24) else Color(0xFFD97706)
        SectionHead(
            modifier = Modifier.trackSection(2),
            icon = Icons.Filled.Translate,
            tint = amber,
            iconBg = amber.copy(alpha = 0.14f),
            title = "项目汉化",
            subtitle = "README 与项目描述自动译为中文"
        )
        SettingsCard {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "自动翻译非中文项目",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        "检测 README 与项目描述语言，非中文自动译为中文显示",
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = SettingsStore.translateEnabled,
                    onCheckedChange = { SettingsStore.updateTranslateEnabled(it) }
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "列表描述也翻译",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (SettingsStore.translateEnabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "榜单/关注/我的 卡片里的英文描述，后台异步翻译，不影响列表加载",
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = SettingsStore.translateListDesc && SettingsStore.translateEnabled,
                    enabled = SettingsStore.translateEnabled,
                    onCheckedChange = { SettingsStore.updateTranslateListDesc(it) }
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Text(
                "翻译引擎",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = SettingsStore.translateEngine == "auto",
                    onClick = { SettingsStore.updateTranslateEngine("auto") },
                    label = { Text("自动（推荐）", fontSize = 11.5.sp) }
                )
                FilterChip(
                    selected = SettingsStore.translateEngine == Translator.E_GOOGLE,
                    onClick = { SettingsStore.updateTranslateEngine(Translator.E_GOOGLE) },
                    label = { Text("Google 免费", fontSize = 11.5.sp) }
                )
                FilterChip(
                    selected = SettingsStore.translateEngine == Translator.E_CUSTOM,
                    onClick = { SettingsStore.updateTranslateEngine(Translator.E_CUSTOM) },
                    label = { Text("自定义 API", fontSize = 11.5.sp) }
                )
            }
            // 自定义配置只在选中「自定义 API」时出现；「自动」与「Google 免费」不需要这些输入，
            // 已保存的值仍保留给自动模式在后台优先使用。
            if (SettingsStore.translateEngine == Translator.E_CUSTOM) {
                Spacer(Modifier.height(6.dp))
                AutoSave(trBase) { SettingsStore.updateTranslateApiBase(it.trim()) }
                OutlinedTextField(
                    value = trBase,
                    onValueChange = { trBase = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("翻译接口地址（OpenAI 兼容）") },
                    placeholder = { Text("https://api.siliconflow.cn/v1") },
                    supportingText = {
                        Text("填写兼容 /chat/completions 的接口，如硅基流动、DeepSeek、本地模型网关；模型需支持中文。", fontSize = 11.sp)
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp)
                )
                Spacer(Modifier.height(6.dp))
                AutoSave(trKey) { SettingsStore.updateTranslateApiKey(it.trim()) }
                OutlinedTextField(
                    value = trKey,
                    onValueChange = { trKey = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("API Key（可选）") },
                    supportingText = {
                        Text("仅保存在本机；留空则无法调用自定义接口。切回「自动」后，已填写的接口仍会作为优先线路使用。", fontSize = 11.sp)
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    visualTransformation = PasswordVisualTransformation()
                )
                Spacer(Modifier.height(6.dp))
                AutoSave(trModel) { SettingsStore.updateTranslateModel(it.trim()) }
                OutlinedTextField(
                    value = trModel,
                    onValueChange = { trModel = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("模型名称") },
                    placeholder = { Text("Qwen/Qwen2.5-7B-Instruct") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp)
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = {
                        trTesting = true
                        trTest = "翻译中…"
                        scope.launch {
                            val r = Translator.translate("Hello world, this is a translation test for Xingbang.")
                            trTesting = false
                            trTest = if (r.isNullOrBlank()) {
                                "失败：翻译接口不可用"
                            } else {
                                "→ $r（${Translator.lastEngine ?: "缓存"}）"
                            }
                        }
                    },
                    enabled = !trTesting && SettingsStore.translateEnabled,
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(if (trTesting) "翻译中…" else "测试翻译", fontSize = 12.5.sp)
                }
                val st = trTest
                if (st != null) {
                    Text(
                        text = st,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        color = if (st.startsWith("失败")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 10.dp)
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(vertical = 8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "本地译文缓存 $cacheCount 条",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = {
                        TranslationCache.clear()
                        cacheCount = 0
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text("清空缓存", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            NoteToggle(
                summary = "汉化只翻 README 正文与项目描述，排版不会乱",
                detail = "汉化只翻 README 正文与项目描述：代码块、行内代码、链接地址、图片与表格结构原样保留，排版不会乱。翻译在后台异步进行，先显示原文、译完自动切换，不阻塞页面打开；译文按内容缓存，再次打开零请求。"
            )
        }

        // ---------------- 存储与下载 ----------------
        SectionHead(
            modifier = Modifier.trackSection(3),
            icon = Icons.Filled.Storage,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            iconBg = MaterialTheme.colorScheme.surfaceVariant,
            title = "存储与下载",
            subtitle = "仅 Wi-Fi 下载 · 保存位置"
        )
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

        // ---------------- 关于 ----------------
        SectionHead(
            modifier = Modifier.trackSection(4),
            icon = Icons.Filled.Info,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            iconBg = MaterialTheme.colorScheme.surfaceVariant,
            title = "关于",
            subtitle = "版本 · 更新源与免责声明"
        )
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
                    "${BuildConfig.VERSION_NAME} · GitHub 星榜",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "检查更新",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        UpdateManager.lastCheckMessage ?: "每次启动自动检查，有新版本时弹窗提示",
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = if (UpdateManager.lastCheckMessage?.startsWith("检查失败") == true) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
                Spacer(Modifier.width(8.dp))
                if (UpdateManager.checking) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    TextButton(
                        onClick = { scope.launch { UpdateManager.check(manual = true) } },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text("检查更新", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Text(
                "更新源",
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(top = 8.dp)
            )
            Text(
                "默认码云，国内访问更稳定；选 GitHub 时会同时请求官方接口与可信加速线路，取先返回的结果。主源不可用时自动回退另一来源，并在检查结果中注明回退原因。",
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp, bottom = 6.dp)
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = SettingsStore.updateSource == "gitee",
                    onClick = {
                        SettingsStore.updateUpdateSource("gitee")
                        UpdateManager.lastCheckMessage = null
                    },
                    label = { Text("码云（推荐）", fontSize = 11.5.sp) }
                )
                FilterChip(
                    selected = SettingsStore.updateSource == "github",
                    onClick = {
                        SettingsStore.updateUpdateSource("github")
                        UpdateManager.lastCheckMessage = null
                    },
                    label = { Text("GitHub", fontSize = 11.5.sp) }
                )
            }
            NoteToggle(
                summary = "更新包下载方式与免责声明",
                detail = "新版本安装包由内置下载器获取（自动选加速线路并显示在「下载」页），下载完成后点击任务即可安装；更新检查只读取 Release 信息，不会自动安装。\n" +
                    "GitHub 星榜是非官方 GitHub 客户端，与 GitHub, Inc. 无关联。项目数据来自 GitHub 公共接口；Release 文件由第三方开源项目提供，请自行确认许可与安全性。下载的文件不会自动安装。"
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun SectionHead(
    modifier: Modifier = Modifier,
    icon: ImageVector,
    tint: Color,
    iconBg: Color,
    title: String,
    subtitle: String
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 2.dp, top = 14.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(iconBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
        }
        Spacer(Modifier.width(8.dp))
        Column {
            Text(
                text = title,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 0.7.sp,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                fontSize = 10.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 1.dp)
            )
        }
    }
}

@Composable
private fun SubHead(title: String, trailing: String? = null, action: (@Composable () -> Unit)? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(width = 3.dp, height = 11.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(MaterialTheme.colorScheme.primary)
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = title,
            fontSize = 11.sp,
            fontWeight = FontWeight.ExtraBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        if (trailing != null) {
            Text(
                text = trailing,
                fontSize = 10.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 6.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        } else if (action != null) {
            Spacer(Modifier.weight(1f))
        }
        action?.invoke()
    }
}

@Composable
private fun NoteToggle(summary: String, detail: String) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable { expanded = !expanded }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.Top
    ) {
        Icon(
            imageVector = Icons.Filled.Info,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(top = 1.dp)
                .size(13.dp)
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = if (expanded) detail else summary,
            fontSize = 10.5.sp,
            lineHeight = 15.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = if (expanded) "收起" else "展开 ›",
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary
        )
    }
}

@Composable
private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        shadowElevation = 1.dp
    ) {
        Column(Modifier.padding(13.dp), content = content)
    }
}

@Composable
private fun StatusLine(label: String, value: String, ok: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(7.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
        )
        Spacer(Modifier.width(7.dp))
        Text(
            label,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        Text(
            value,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * 输入框防抖保存：停止输入 450ms 或离开页面时才写入 SettingsStore，
 * 避免逐字符写 SharedPreferences；[enabled] 为 false（校验未通过）时不保存。
 */
@Composable
private fun AutoSave(value: String, delayMs: Long = 450, enabled: Boolean = true, save: (String) -> Unit) {
    val latestSave by rememberUpdatedState(save)
    val latestValue by rememberUpdatedState(value)
    val latestEnabled by rememberUpdatedState(enabled)
    var saved by remember { mutableStateOf(value) }
    LaunchedEffect(value, enabled) {
        if (!enabled || value == saved) return@LaunchedEffect
        delay(delayMs)
        saved = value
        latestSave(value)
    }
    DisposableEffect(Unit) {
        onDispose {
            if (latestEnabled && latestValue != saved) {
                saved = latestValue
                latestSave(latestValue)
            }
        }
    }
}
