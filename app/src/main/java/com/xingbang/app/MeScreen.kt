package com.xingbang.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.NewReleases
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MeScreen(onOpenRepo: (Repo) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val token = SettingsStore.githubToken

    var viewer by remember { mutableStateOf<GithubUser?>(null) }
    var repos by remember { mutableStateOf<List<Repo>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var authError by remember { mutableStateOf<String?>(null) }
    var reloadKey by remember { mutableIntStateOf(0) }
    var filter by remember { mutableStateOf("all") }
    var page by remember { mutableIntStateOf(1) }
    var hasMore by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }

    var manageRepo by remember { mutableStateOf<Repo?>(null) }
    var editRepo by remember { mutableStateOf<Repo?>(null) }
    var deleteTarget by remember { mutableStateOf<Repo?>(null) }
    var releaseRepo by remember { mutableStateOf<Repo?>(null) }
    var showCreate by remember { mutableStateOf(false) }

    fun resetAccount() {
        viewer = null
        repos = emptyList()
        error = null
        authError = null
        manageRepo = null
        editRepo = null
        deleteTarget = null
        releaseRepo = null
        showCreate = false
    }

    LaunchedEffect(token, reloadKey) {
        if (token.isBlank()) {
            resetAccount()
            loading = false
            return@LaunchedEffect
        }
        loading = true
        error = null
        authError = null
        page = 1
        try {
            val (u, list) = withContext(Dispatchers.IO) {
                val user = GithubApi.getViewer()
                val list = GithubApi.getMyRepos(1, 30)
                user to list
            }
            viewer = u
            repos = list
            hasMore = list.size >= 30
        } catch (e: ApiException) {
            if (e.status == 401) {
                viewer = null
                repos = emptyList()
                authError = e.message ?: "登录已失效，请重新登录"
            } else {
                error = withTokenNetworkHint(e.message)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            error = withTokenNetworkHint(e.message)
        } finally {
            loading = false
            refreshing = false
        }
    }

    fun loadMore() {
        if (loadingMore || !hasMore) return
        val next = page + 1
        loadingMore = true
        scope.launch {
            try {
                val list = withContext(Dispatchers.IO) { GithubApi.getMyRepos(next, 30) }
                // 翻页与刷新交错时可能拿到重复仓库，按 id 去重，避免 LazyColumn key 冲突崩溃。
                repos = (repos + list).distinctBy { it.id }
                page = next
                hasMore = list.size >= 30
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(context.applicationContext, e.message ?: "加载更多失败", Toast.LENGTH_LONG).show()
            } finally {
                loadingMore = false
            }
        }
    }

    val filtered = when (filter) {
        "public" -> repos.filter { !it.isPrivate }
        "private" -> repos.filter { it.isPrivate }
        else -> repos
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 6.dp, top = 10.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "我的",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    "GitHub 账号与仓库管理",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (token.isNotBlank() && authError == null) {
                IconButton(onClick = { refreshing = true; reloadKey++ }, enabled = !loading) {
                    Icon(
                        Icons.Filled.Refresh,
                        contentDescription = "刷新",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        when {
            token.isBlank() || authError != null -> LoginView(
                authError = authError,
                onLoggedIn = { reloadKey++ },
                onLogout = {
                    SettingsStore.updateGithubToken("")
                    GithubApi.clearCache(clearDisk = true)
                    resetAccount()
                }
            )

            loading && viewer == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }

            error != null && viewer == null -> MessageState(
                emoji = "📡",
                title = "加载失败",
                message = error,
                actionLabel = "重试",
                onAction = { reloadKey++ }
            )

            else -> PullToRefreshBox(
                isRefreshing = refreshing,
                onRefresh = {
                    refreshing = true
                    GithubApi.clearCache()
                    reloadKey++
                },
                modifier = Modifier.fillMaxSize()
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                val user = viewer
                if (user != null) {
                    item(key = "profile") {
                        ProfileCard(user = user, repoCount = if (hasMore) null else repos.size, onLogout = {
                            SettingsStore.updateGithubToken("")
                            GithubApi.clearCache(clearDisk = true)
                            resetAccount()
                            Toast.makeText(context.applicationContext, "已退出 GitHub 账号", Toast.LENGTH_SHORT).show()
                        })
                    }
                }
                item(key = "create") {
                    Button(
                        onClick = { showCreate = true },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("新建仓库", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    }
                }
                item(key = "filters") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ChoiceChip("全部 ${repos.size}", filter == "all") { filter = "all" }
                        ChoiceChip("公开 ${repos.count { !it.isPrivate }}", filter == "public") { filter = "public" }
                        ChoiceChip("私有 ${repos.count { it.isPrivate }}", filter == "private") { filter = "private" }
                    }
                }
                if (error != null) {
                    item(key = "error") {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = error ?: "",
                                    modifier = Modifier.weight(1f),
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                                TextButton(onClick = { reloadKey++ }) {
                                    Text("重试", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
                when {
                    loading && repos.isEmpty() -> item(key = "loading") {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 44.dp),
                            contentAlignment = Alignment.Center
                        ) { CircularProgressIndicator() }
                    }

                    filtered.isEmpty() -> item(key = "empty") {
                        MessageState(
                            emoji = "📦",
                            title = if (repos.isEmpty()) "还没有仓库" else "没有符合条件的仓库",
                            message = if (repos.isEmpty()) "点击上方「新建仓库」创建你的第一个项目。" else "切换筛选条件看看。"
                        )
                    }

                    else -> items(filtered, key = { it.id }) { repo ->
                        MyRepoCard(
                            repo = repo,
                            onOpen = { onOpenRepo(repo) },
                            onManage = { manageRepo = repo }
                        )
                    }
                }
                if (hasMore && filtered.isNotEmpty()) {
                    item(key = "more") {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            TextButton(onClick = { loadMore() }, enabled = !loadingMore) {
                                if (loadingMore) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(15.dp),
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(Modifier.width(6.dp))
                                }
                                Text(if (loadingMore) "加载中…" else "加载更多", fontSize = 12.5.sp)
                            }
                        }
                    }
                }
                }
            }
        }
    }

    if (token.isNotBlank() && authError == null) {
        val managing = manageRepo
        if (managing != null) {
            RepoManageSheet(
                repo = managing,
                onDismiss = { manageRepo = null },
                onOpenDetail = {
                    manageRepo = null
                    onOpenRepo(managing)
                },
                onEdit = {
                    manageRepo = null
                    editRepo = managing
                },
                onRelease = {
                    manageRepo = null
                    releaseRepo = managing
                },
                onDelete = {
                    manageRepo = null
                    deleteTarget = managing
                },
                onOpenBrowser = { openInBrowser(context, managing.htmlUrl) },
                onChanged = { reloadKey++ }
            )
        }
        val editing = editRepo
        if (editing != null) {
            EditRepoDialog(
                repo = editing,
                onDismiss = { editRepo = null },
                onSaved = {
                    editRepo = null
                    reloadKey++
                }
            )
        }
        val releasing = releaseRepo
        if (releasing != null) {
            ReleaseDialog(
                repo = releasing,
                onDismiss = { releaseRepo = null },
                onCreated = {
                    releaseRepo = null
                    reloadKey++
                }
            )
        }
        val deleting = deleteTarget
        if (deleting != null) {
            DeleteRepoDialog(
                repo = deleting,
                onDismiss = { deleteTarget = null },
                onDeleted = {
                    deleteTarget = null
                    reloadKey++
                }
            )
        }
        if (showCreate) {
            CreateRepoDialog(
                onDismiss = { showCreate = false },
                onCreated = {
                    showCreate = false
                    reloadKey++
                }
            )
        }
    }
}

private fun withTokenNetworkHint(message: String?): String {
    val base = message ?: "加载失败"
    return if (!SettingsStore.tokenViaMirror && (base.contains("网络连接失败") || base.contains("Failed to connect") || base.contains("timeout", ignoreCase = true))) {
        "$base\n当前网络直连 GitHub 失败。可到「设置 → 接口线路」开启「直连失败时允许经加速线路转发 Token」后重试。"
    } else base
}

// ---------- 登录 ----------

@Composable
private fun LoginView(authError: String?, onLoggedIn: () -> Unit, onLogout: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.8f)),
            shadowElevation = 1.dp
        ) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Filled.AccountCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "登录 GitHub 账号",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            "管理自己的仓库：新建、修改、删除、发 Release",
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (!authError.isNullOrBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(10.dp)) {
                            Text(
                                "当前 Token 无法登录：$authError",
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            TextButton(
                                onClick = onLogout,
                                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp)
                            ) {
                                Text("清除这个 Token", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = input,
                    onValueChange = {
                        input = it
                        error = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Personal Access Token") },
                    placeholder = { Text("github_pat_… 或 ghp_…") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    visualTransformation = PasswordVisualTransformation(),
                    trailingIcon = {
                        TextButton(onClick = {
                            clipboard.getText()?.text?.trim()?.let {
                                input = it
                                error = null
                            }
                        }) { Text("粘贴", fontSize = 12.sp) }
                    }
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = {
                        busy = true
                        error = null
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { GithubApi.getViewer(input.trim()) }
                                SettingsStore.updateGithubToken(input.trim())
                                GithubApi.clearCache(clearDisk = true)
                                input = ""
                                Toast.makeText(context.applicationContext, "登录成功", Toast.LENGTH_SHORT).show()
                                onLoggedIn()
                            } catch (e: Exception) {
                                error = withTokenNetworkHint(e.message)
                            } finally {
                                busy = false
                            }
                        }
                    },
                    enabled = input.isNotBlank() && !busy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            color = MaterialTheme.colorScheme.onPrimary,
                            strokeWidth = 2.dp
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(if (busy) "验证中…" else "验证并登录", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
                if (!error.isNullOrBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        error ?: "",
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Text(
                    "Token 只保存在本机应用私有目录。默认仅直接发往 GitHub 官方接口；如开启「直连失败时允许经加速线路转发 Token」，网络不通时会经公共加速线路转发。",
                    fontSize = 10.5.sp,
                    lineHeight = 15.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.8f))
        ) {
            Column(Modifier.padding(14.dp)) {
                Text(
                    "令牌需要哪些权限",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "经典 Token：勾选 repo；如需删除仓库，再勾选 delete_repo。\n" +
                        "Fine-grained Token：Repository permissions 里给 Administration 与 Contents 读写；" +
                        "Account permissions 里给 Administration 写（新建仓库）。\n" +
                        "只做排行榜浏览时不需要登录，不登录也能下载公开 Release。",
                    fontSize = 11.5.sp,
                    lineHeight = 18.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "在 GitHub 网页端：Settings → Developer settings → Personal access tokens 创建。",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

// ---------- 资料卡 ----------

@Composable
private fun ProfileCard(user: GithubUser, repoCount: Int?, onLogout: () -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    // 阴影在最底层，裁剪后铺渐变，避免透明 Surface 的阴影叠在渐变上形成灰边。
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(3.dp, shape, clip = false)
            .clip(shape)
            .background(
                Brush.linearGradient(listOf(Color(0xFF16263C), Color(0xFF0B1A16))),
                shape
            )
    ) {
        Column(Modifier.padding(15.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                UserAvatar(user.avatarUrl, user.login, 48.dp)
                Spacer(Modifier.width(11.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = user.name ?: user.login,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "@${user.login}",
                        fontSize = 12.sp,
                        color = Color(0xFFEAF2FF).copy(alpha = 0.64f)
                    )
                }
                TextButton(onClick = onLogout) {
                    Text("退出", fontSize = 12.5.sp, color = Color(0xFFEAF2FF).copy(alpha = 0.86f))
                }
            }
            if (!user.bio.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = user.bio,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = Color(0xFFEAF2FF).copy(alpha = 0.78f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val total = repoCount ?: (user.publicRepos + (user.privateRepos ?: 0))
                StatBox("仓库", total.toString(), Modifier.weight(1f), onDark = true)
                StatBox("关注者", formatCount(user.followers), Modifier.weight(1f), onDark = true)
                StatBox("正在关注", formatCount(user.following), Modifier.weight(1f), onDark = true)
            }
        }
    }
}

@Composable
private fun StatBox(label: String, value: String, modifier: Modifier = Modifier, onDark: Boolean = false) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (onDark) Color.White.copy(alpha = 0.08f)
                else MaterialTheme.colorScheme.surfaceVariant
            )
            .padding(vertical = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            value,
            fontSize = 15.sp,
            fontWeight = FontWeight.ExtraBold,
            color = if (onDark) Color.White else MaterialTheme.colorScheme.onSurface
        )
        Text(
            label,
            fontSize = 10.5.sp,
            color = if (onDark) Color(0xFFEAF2FF).copy(alpha = 0.62f) else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

// ---------- 仓库卡片 ----------

@Composable
private fun MyRepoCard(repo: Repo, onOpen: () -> Unit, onManage: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onOpen),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        shadowElevation = 1.dp
    ) {
        Column(Modifier.padding(horizontal = 13.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ProjectAvatar(repo, 34.dp)
                Spacer(Modifier.width(9.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = repo.name,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (repo.isPrivate) {
                            Spacer(Modifier.width(6.dp))
                            PillTag("私有", XStarInk, XStarSoft)
                        }
                        if (repo.isArchived) {
                            Spacer(Modifier.width(6.dp))
                            PillTag("归档", MaterialTheme.colorScheme.onSurfaceVariant, MaterialTheme.colorScheme.surfaceVariant)
                        }
                        if (repo.isFork) {
                            Spacer(Modifier.width(6.dp))
                            PillTag("Fork", MaterialTheme.colorScheme.secondary, MaterialTheme.colorScheme.secondaryContainer)
                        }
                    }
                    Text(
                        text = "更新于 ${formatDate(repo.pushedAt ?: repo.updatedAt).ifBlank { "未知" }}",
                        fontSize = 10.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(6.dp))
                OutlinedButton(
                    onClick = onManage,
                    contentPadding = PaddingValues(horizontal = 11.dp, vertical = 0.dp),
                    modifier = Modifier.height(30.dp),
                    shape = RoundedCornerShape(9.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    Text("管理", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            if (!repo.description.isNullOrBlank()) {
                Spacer(Modifier.height(7.dp))
                Text(
                    text = repo.description ?: "",
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!repo.language.isNullOrBlank()) {
                    Box(
                        Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(languageColor(repo.language))
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        repo.language,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.width(10.dp))
                }
                Text(
                    "★ ${formatCount(repo.stars)}",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = XStar
                )
            }
        }
    }
}

@Composable
private fun ChoiceChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(999.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.35f) else MaterialTheme.colorScheme.outline
        )
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

// ---------- 仓库管理底部弹层 ----------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RepoManageSheet(
    repo: Repo,
    onDismiss: () -> Unit,
    onOpenDetail: () -> Unit,
    onEdit: () -> Unit,
    onRelease: () -> Unit,
    onDelete: () -> Unit,
    onOpenBrowser: () -> Unit,
    onChanged: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var starred by remember(repo.fullName) { mutableStateOf(false) }
    var starLoaded by remember(repo.fullName) { mutableStateOf(false) }
    var starBusy by remember { mutableStateOf(false) }

    LaunchedEffect(repo.fullName) {
        starred = withContext(Dispatchers.IO) {
            runCatching { GithubApi.isStarred(repo.owner, repo.name) }.getOrDefault(false)
        }
        starLoaded = true
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(start = 18.dp, end = 18.dp, bottom = 16.dp)
        ) {
            Text(
                text = repo.fullName,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = buildString {
                    append(if (repo.isPrivate) "私有仓库" else "公开仓库")
                    if (repo.isArchived) append(" · 已归档")
                    if (repo.isFork) append(" · Fork")
                },
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(10.dp))
            SheetAction(Icons.Filled.MenuBook, "查看 README 与 Release", "打开项目详情页", onClick = onOpenDetail)
            SheetAction(Icons.Filled.Edit, "修改仓库信息", "名称、描述、主页、可见性、归档", onClick = onEdit)
            SheetAction(Icons.Filled.NewReleases, "发布新 Release", "创建标签与发布说明", onClick = onRelease)
            SheetAction(
                icon = if (starred) Icons.Filled.Star else Icons.Filled.StarBorder,
                title = if (starred) "取消 Star" else "Star 仓库",
                subtitle = when {
                    !starLoaded -> "读取 Star 状态…"
                    starred -> "已 Star，点击取消"
                    else -> "标记为喜欢"
                },
                tint = if (starred) XStar else null,
                enabled = starLoaded && !starBusy,
                onClick = {
                    val target = !starred
                    starBusy = true
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { GithubApi.setStarred(repo.owner, repo.name, target) }
                            starred = target
                            Toast.makeText(
                                context.applicationContext,
                                if (target) "已 Star ${repo.fullName}" else "已取消 Star",
                                Toast.LENGTH_SHORT
                            ).show()
                            onChanged()
                        } catch (e: Exception) {
                            Toast.makeText(
                                context.applicationContext,
                                e.message ?: "操作失败",
                                Toast.LENGTH_LONG
                            ).show()
                        } finally {
                            starBusy = false
                        }
                    }
                }
            )
            SheetAction(Icons.Filled.OpenInNew, "在浏览器中打开", repo.htmlUrl, onClick = onOpenBrowser)
            HorizontalDivider(
                modifier = Modifier.padding(vertical = 6.dp),
                color = MaterialTheme.colorScheme.outlineVariant
            )
            SheetAction(
                Icons.Filled.Delete,
                "删除仓库",
                "永久删除代码、Issue 与 Release，无法恢复",
                danger = true,
                onClick = onDelete
            )
        }
    }
}

@Composable
private fun SheetAction(
    icon: ImageVector,
    title: String,
    subtitle: String,
    danger: Boolean = false,
    tint: Color? = null,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val color = when {
        danger -> MaterialTheme.colorScheme.error
        tint != null -> tint
        else -> MaterialTheme.colorScheme.onSurface
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(
                    if (danger) MaterialTheme.colorScheme.errorContainer
                    else MaterialTheme.colorScheme.surfaceVariant
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = if (enabled) color else color.copy(alpha = 0.4f),
                modifier = Modifier.size(18.dp)
            )
        }
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (enabled) color else color.copy(alpha = 0.45f)
            )
            Text(
                text = subtitle,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

// ---------- 修改仓库 ----------

@Composable
private fun EditRepoDialog(repo: Repo, onDismiss: () -> Unit, onSaved: (Repo) -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var name by remember { mutableStateOf(repo.name) }
    var description by remember { mutableStateOf(repo.description ?: "") }
    var homepage by remember { mutableStateOf(repo.homepage ?: "") }
    var isPrivate by remember { mutableStateOf(repo.isPrivate) }
    var archived by remember { mutableStateOf(repo.isArchived) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text("修改仓库", fontWeight = FontWeight.Bold, fontSize = 17.sp) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        error = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("仓库名") },
                    singleLine = true,
                    isError = name.isBlank(),
                    shape = RoundedCornerShape(12.dp)
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("描述") },
                    maxLines = 3,
                    shape = RoundedCornerShape(12.dp)
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = homepage,
                    onValueChange = { homepage = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("主页") },
                    placeholder = { Text("https://…") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )
                Spacer(Modifier.height(10.dp))
                ToggleRow("私有仓库", "仅自己与协作者可见", isPrivate) { isPrivate = it }
                ToggleRow("归档仓库", "归档后只读，不能再推送或提交 Issue", archived) { archived = it }
                if (!error.isNullOrBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        error ?: "",
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && name.isNotBlank(),
                onClick = {
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            val updated = withContext(Dispatchers.IO) {
                                GithubApi.updateRepo(
                                    owner = repo.owner,
                                    name = repo.name,
                                    newName = name.trim(),
                                    description = description.trim(),
                                    homepage = homepage.trim(),
                                    isPrivate = isPrivate,
                                    archived = archived
                                )
                            }
                            Toast.makeText(context.applicationContext, "仓库信息已更新", Toast.LENGTH_SHORT).show()
                            onSaved(updated)
                        } catch (e: Exception) {
                            error = e.message ?: "保存失败"
                        } finally {
                            busy = false
                        }
                    }
                }
            ) { Text(if (busy) "保存中…" else "保存", fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") }
        }
    )
}

// ---------- 新建仓库 ----------

@Composable
private fun CreateRepoDialog(onDismiss: () -> Unit, onCreated: (Repo) -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var isPrivate by remember { mutableStateOf(false) }
    var autoInit by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text("新建仓库", fontWeight = FontWeight.Bold, fontSize = 17.sp) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it.replace(" ", "-")
                        error = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("仓库名") },
                    placeholder = { Text("my-project") },
                    supportingText = { Text("只能包含字母、数字、-、_ 和 .", fontSize = 10.5.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("描述（可选）") },
                    maxLines = 2,
                    shape = RoundedCornerShape(12.dp)
                )
                Spacer(Modifier.height(8.dp))
                ToggleRow("私有仓库", "不公开，仅自己与协作者可见", isPrivate) { isPrivate = it }
                ToggleRow("初始化 README", "自动创建 README.md 与默认分支", autoInit) { autoInit = it }
                if (!error.isNullOrBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        error ?: "",
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && name.isNotBlank(),
                onClick = {
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            val created = withContext(Dispatchers.IO) {
                                GithubApi.createRepo(name.trim(), description.trim(), isPrivate, autoInit)
                            }
                            Toast.makeText(
                                context.applicationContext,
                                "已创建 ${created.fullName}",
                                Toast.LENGTH_SHORT
                            ).show()
                            onCreated(created)
                        } catch (e: Exception) {
                            error = e.message ?: "创建失败"
                        } finally {
                            busy = false
                        }
                    }
                }
            ) { Text(if (busy) "创建中…" else "创建", fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") }
        }
    )
}

// ---------- 发布 Release ----------

@Composable
private fun ReleaseDialog(repo: Repo, onDismiss: () -> Unit, onCreated: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var tag by remember { mutableStateOf("") }
    var title by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var prerelease by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text("发布新 Release", fontWeight = FontWeight.Bold, fontSize = 17.sp) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    repo.fullName,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = tag,
                    onValueChange = {
                        tag = it
                        error = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("标签名") },
                    placeholder = { Text("v1.0.0") },
                    supportingText = { Text("不存在时会基于默认分支自动创建标签", fontSize = 10.5.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("标题（可选）") },
                    placeholder = { Text("默认与标签名相同") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("更新说明（可选，支持 Markdown）") },
                    maxLines = 4,
                    shape = RoundedCornerShape(12.dp)
                )
                Spacer(Modifier.height(8.dp))
                ToggleRow("预发布版本", "标记为 Pre-release", prerelease) { prerelease = it }
                if (!error.isNullOrBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        error ?: "",
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && tag.isNotBlank(),
                onClick = {
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                GithubApi.createRelease(
                                    owner = repo.owner,
                                    name = repo.name,
                                    tag = tag.trim(),
                                    title = title.trim(),
                                    notes = notes,
                                    prerelease = prerelease,
                                    draft = false
                                )
                            }
                            Toast.makeText(
                                context.applicationContext,
                                "已发布 ${tag.trim()}",
                                Toast.LENGTH_SHORT
                            ).show()
                            onCreated()
                        } catch (e: Exception) {
                            error = e.message ?: "发布失败"
                        } finally {
                            busy = false
                        }
                    }
                }
            ) { Text(if (busy) "发布中…" else "发布", fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") }
        }
    )
}

// ---------- 删除仓库 ----------

@Composable
private fun DeleteRepoDialog(repo: Repo, onDismiss: () -> Unit, onDeleted: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var confirm by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = MaterialTheme.colorScheme.surface,
        icon = {
            Icon(
                Icons.Filled.Delete,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error
            )
        },
        title = { Text("删除仓库？", fontWeight = FontWeight.Bold, fontSize = 17.sp) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "将永久删除 ${repo.fullName}，包括代码、Issue、Release 与 Star，无法恢复。",
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    "请输入仓库名 ${repo.name} 以确认：",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = confirm,
                    onValueChange = {
                        confirm = it
                        error = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(repo.name) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "需要令牌具备删除仓库权限（经典 Token 的 delete_repo，或 Fine-grained 的 Administration 写权限）。",
                    fontSize = 10.5.sp,
                    lineHeight = 15.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!error.isNullOrBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        error ?: "",
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && confirm.trim() == repo.name,
                onClick = {
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { GithubApi.deleteRepo(repo.owner, repo.name) }
                            Toast.makeText(
                                context.applicationContext,
                                "已删除 ${repo.fullName}",
                                Toast.LENGTH_SHORT
                            ).show()
                            onDeleted()
                        } catch (e: Exception) {
                            error = e.message ?: "删除失败"
                        } finally {
                            busy = false
                        }
                    }
                }
            ) {
                Text(
                    if (busy) "删除中…" else "永久删除",
                    color = MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") }
        }
    )
}

@Composable
private fun ToggleRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                subtitle,
                fontSize = 10.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

private fun openInBrowser(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Exception) {
        Toast.makeText(context.applicationContext, "无法打开浏览器", Toast.LENGTH_SHORT).show()
    }
}
