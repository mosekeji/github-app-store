package com.xingbang.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Leaderboard
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        CrashLog.install(applicationContext)
        SettingsStore.init(applicationContext)
        ApiDiskCache.init(applicationContext)
        DownloadStore.init(applicationContext)
        FollowStore.init(applicationContext)
        NetworkConfig.init(applicationContext)
        Translator.init(applicationContext)
        AvatarLoader.init(applicationContext)
        ReadmeImageLoader.init(applicationContext)
        setContent {
            XingbangTheme {
                XingbangApp()
            }
        }
    }
}

@Composable
private fun XingbangApp() {
    val context = LocalContext.current
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var selectedRepo by remember { mutableStateOf<Repo?>(null) }
    var homeCategory by rememberSaveable { mutableStateOf("all") }
    // 首次打开默认新秀榜（与 Catalog.periods 首项一致）。
    // 升级到五档榜单时强制一次该默认值，避免 rememberSaveable 恢复上版的「周榜」；
    // 之后仍记住用户自己选的档位。
    val uiPrefs = remember { context.getSharedPreferences("xingbang_ui", Context.MODE_PRIVATE) }
    val firstNewPeriodLaunch = !uiPrefs.getBoolean("period_default_v31", false)
    var periodKey by rememberSaveable { mutableStateOf(Catalog.periods.first().key) }
    LaunchedEffect(Unit) {
        if (firstNewPeriodLaunch) {
            periodKey = Catalog.periods.first().key
            uiPrefs.edit().putBoolean("period_default_v31", true).apply()
        }
    }
    var pendingDownload by remember { mutableStateOf<PendingDownload?>(null) }

    // 每次启动：测速结果在有效期内直接复用，过期或上次全失败才重新测速；
    // 顺带把上次失败但还有候选线路的下载任务续上。下载任务列表是 Compose 状态，
    // 统一在主线程修改，避免后台线程写入导致的并发异常。
    LaunchedEffect(Unit) {
        NetworkConfig.ensureFresh(context)
        DownloadStore.failoverFailed(context)
        DownloadStore.resumeVerify(context)
    }

    // 每次启动检查新版本，有新版本时弹窗提示。
    LaunchedEffect(Unit) {
        UpdateManager.check(manual = false)
    }

    val storageLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val pending = pendingDownload
        pendingDownload = null
        if (granted && pending != null) {
            startDownloadNow(context, pending)
        } else if (!granted) {
            Toast.makeText(context.applicationContext, "没有存储权限，无法保存到系统下载目录", Toast.LENGTH_LONG).show()
        }
    }
    fun startDownload(pending: PendingDownload) {
        // 下载完成通知由系统下载服务发出，本应用不需要申请 POST_NOTIFICATIONS。
        if (android.os.Build.VERSION.SDK_INT >= 29 ||
            androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            startDownloadNow(context, pending)
        } else {
            pendingDownload = pending
            storageLauncher.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    BackHandler(enabled = selectedRepo == null && tab != 0) { tab = 0 }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (selectedRepo == null) {
                val itemColors = NavigationBarItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.primary,
                    selectedTextColor = MaterialTheme.colorScheme.primary,
                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                    NavigationBarItem(
                        selected = tab == 0,
                        onClick = { tab = 0 },
                        icon = { Icon(Icons.Filled.Leaderboard, contentDescription = "榜单") },
                        label = { Text("榜单", fontSize = 11.sp) },
                        colors = itemColors
                    )
                    NavigationBarItem(
                        selected = tab == 1,
                        onClick = { tab = 1 },
                        icon = {
                            Icon(
                                Icons.Filled.Bookmark,
                                contentDescription = "关注",
                                modifier = Modifier.size(22.dp)
                            )
                        },
                        label = { Text("关注", fontSize = 11.sp) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = FollowBlue,
                            selectedTextColor = FollowBlue,
                            indicatorColor = FollowBlue.copy(alpha = 0.12f),
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    )
                    NavigationBarItem(
                        selected = tab == 2,
                        onClick = { tab = 2 },
                        icon = { Icon(Icons.Filled.Download, contentDescription = "下载") },
                        label = { Text("下载", fontSize = 11.sp) },
                        colors = itemColors
                    )
                    NavigationBarItem(
                        selected = tab == 3,
                        onClick = { tab = 3 },
                        icon = { Icon(Icons.Filled.AccountCircle, contentDescription = "我的") },
                        label = { Text("我的", fontSize = 11.sp) },
                        colors = itemColors
                    )
                    NavigationBarItem(
                        selected = tab == 4,
                        onClick = { tab = 4 },
                        icon = { Icon(Icons.Filled.Settings, contentDescription = "设置") },
                        label = { Text("设置", fontSize = 11.sp) },
                        colors = itemColors
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            val repo = selectedRepo
            if (repo != null) {
                DetailScreen(
                    repo = repo,
                    onBack = { selectedRepo = null },
                    onDownload = { pending -> startDownload(pending) }
                )
            } else {
                when (tab) {
                    0 -> HomeScreen(
                        categorySlug = homeCategory,
                        onCategoryChange = { homeCategory = it },
                        periodKey = periodKey,
                        onPeriodChange = { periodKey = it },
                        onOpenRepo = { selectedRepo = it }
                    )
                    1 -> FollowScreen(onOpenRepo = { selectedRepo = it })
                    2 -> DownloadsScreen()
                    3 -> MeScreen(onOpenRepo = { selectedRepo = it })
                    else -> SettingsScreen()
                }
            }
        }
    }

    val pendingUpdate = UpdateManager.pendingUpdate
    if (pendingUpdate != null) {
        AlertDialog(
            onDismissRequest = { UpdateManager.pendingUpdate = null },
            title = { Text("发现新版本 ${pendingUpdate.tag}") },
            text = {
                Column {
                    Text(
                        "当前版本 v${BuildConfig.VERSION_NAME} · 来源：${pendingUpdate.sourceLabel}",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        pendingUpdate.notes.ifBlank { "修复问题并提升使用体验。" },
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(top = 8.dp),
                        maxLines = 10,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val info = pendingUpdate
                    UpdateManager.pendingUpdate = null
                    SettingsStore.updateSkippedUpdateTag("")
                    val apkUrl = info.apkUrl
                    if (!apkUrl.isNullOrBlank()) {
                        startDownload(
                            PendingDownload(
                                owner = "mosekeji",
                                repo = "github-app-store",
                                tag = info.tag,
                                fileName = info.apkName.ifBlank { "xingbang-${info.tag}.apk" },
                                size = info.apkSize,
                                url = apkUrl,
                                directOnly = apkUrl.contains("gitee.com", ignoreCase = true)
                            )
                        )
                        tab = 2
                    } else {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.pageUrl)))
                        }
                    }
                }) {
                    Text(if (pendingUpdate.apkUrl.isNullOrBlank()) "打开下载页" else "立即更新")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    // 记住「稍后」的版本，本次安装周期内不再重复弹同一个版本。
                    pendingUpdate?.tag?.let { SettingsStore.updateSkippedUpdateTag(it) }
                    UpdateManager.pendingUpdate = null
                }) {
                    Text("稍后")
                }
            }
        )
    }
}

private fun startDownloadNow(context: Context, pending: PendingDownload) {
    val id = DownloadStore.enqueue(context, pending)
    if (id == null) {
        Toast.makeText(
            context.applicationContext,
            "无法开始下载：请检查下载加速地址或存储空间",
            Toast.LENGTH_LONG
        ).show()
    } else {
        Toast.makeText(
            context.applicationContext,
            "已开始下载：${pending.fileName}，可在「下载」页查看",
            Toast.LENGTH_SHORT
        ).show()
    }
}


