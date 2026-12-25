package com.xingbang.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Leaderboard
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        SettingsStore.init(applicationContext)
        DownloadStore.init(applicationContext)
        NetworkConfig.init(applicationContext)
        Translator.init(applicationContext)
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
    var periodKey by rememberSaveable { mutableStateOf("weekly") }
    var pendingDownload by remember { mutableStateOf<PendingDownload?>(null) }

    // 每次启动：拉取远程加速配置并测速选路；顺带把上次失败但还有候选线路的下载任务续上。
    LaunchedEffect(Unit) {
        NetworkConfig.refresh(context)
        withContext(Dispatchers.IO) { DownloadStore.failoverFailed(context) }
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
    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    fun startDownload(pending: PendingDownload) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (Build.VERSION.SDK_INT >= 29 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        ) {
            startDownloadNow(context, pending)
        } else {
            pendingDownload = pending
            storageLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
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
                        icon = { Icon(Icons.Filled.GridView, contentDescription = "分类") },
                        label = { Text("分类", fontSize = 11.sp) },
                        colors = itemColors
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
                    1 -> CategoriesScreen(onSelect = { category ->
                        homeCategory = category.slug
                        tab = 0
                    })
                    2 -> DownloadsScreen()
                    3 -> MeScreen(onOpenRepo = { selectedRepo = it })
                    else -> SettingsScreen()
                }
            }
        }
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
