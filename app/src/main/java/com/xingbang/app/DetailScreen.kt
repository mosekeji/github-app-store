package com.xingbang.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(repo: Repo, onBack: () -> Unit, onDownload: (PendingDownload) -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var readme by remember { mutableStateOf<ReadmeDoc?>(null) }
    var readmeLoading by remember { mutableStateOf(true) }
    var readmeError by remember { mutableStateOf<String?>(null) }
    var readmeTick by remember { mutableIntStateOf(0) }
    var translateTick by remember { mutableIntStateOf(0) }

    // 项目汉化状态：原文先渲染，译文后台异步完成后整体替换。
    var translatedText by remember { mutableStateOf<String?>(null) }
    var translating by remember { mutableStateOf(false) }
    var progressDone by remember { mutableIntStateOf(0) }
    var progressTotal by remember { mutableIntStateOf(0) }
    var translateError by remember { mutableStateOf<String?>(null) }
    var translateTruncated by remember { mutableStateOf(false) }
    var translateNotNeeded by remember { mutableStateOf(false) }
    var showOriginal by remember { mutableStateOf(false) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var sheetVisible by remember { mutableStateOf(false) }
    var releases by remember { mutableStateOf<List<ReleaseInfo>?>(null) }
    var releasesLoading by remember { mutableStateOf(false) }
    var releasesError by remember { mutableStateOf<String?>(null) }

    val loggedIn = SettingsStore.githubToken.isNotBlank()
    var starred by remember(repo.owner, repo.name) { mutableStateOf<Boolean?>(null) }
    var starBusy by remember { mutableStateOf(false) }
    val followed = FollowStore.isFollowed(repo)

    BackHandler { onBack() }

    // 已登录时读取当前用户是否已 Star 过该项目，避免重复打星。
    LaunchedEffect(repo.owner, repo.name, SettingsStore.githubToken) {
        starred = null
        if (SettingsStore.githubToken.isNotBlank()) {
            starred = withContext(Dispatchers.IO) {
                runCatching { GithubApi.isStarred(repo.owner, repo.name) }.getOrNull()
            }
        }
    }

    LaunchedEffect(repo.owner, repo.name, readmeTick) {
        readmeLoading = true
        readmeError = null
        try {
            // 首次进入先用磁盘快照秒开 README，随后条件请求校验并更新。
            if (readmeTick == 0 && readme == null) {
                val snapshot = withContext(Dispatchers.IO) {
                    GithubApi.getReadmeSnapshot(repo.owner, repo.name)
                }
                if (snapshot != null && readme == null) readme = snapshot
            }
            val doc = withContext(Dispatchers.IO) {
                // 首次进入优先命中内存/磁盘缓存；手动重试/下拉刷新强制校验
                GithubApi.getReadme(repo.owner, repo.name, force = readmeTick > 0)
            }
            readme = doc
            if (doc == null) readmeError = "该仓库没有 README，仍可下载 Release 文件。"
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // 已有旧内容（快照或上一次成功结果）时保留展示，只在首次加载失败时显示错误页。
            if (readme == null) {
                readmeError = e.message ?: "README 加载失败"
            } else if (readmeTick > 0) {
                Toast.makeText(context, "README 刷新失败：${e.message ?: "请稍后重试"}", Toast.LENGTH_SHORT).show()
            }
        } finally {
            readmeLoading = false
        }
    }

    LaunchedEffect(readme, SettingsStore.translateEnabled, translateTick) {
        val d = readme
        translatedText = null
        translateError = null
        translateTruncated = false
        translateNotNeeded = false
        showOriginal = false
        translating = false
        progressDone = 0
        progressTotal = 0
        if (d == null) return@LaunchedEffect
        if (!SettingsStore.translateEnabled || !d.renderable) {
            translateNotNeeded = true
            return@LaunchedEffect
        }
        if (LangDetect.isChineseMarkdown(d.text)) {
            translateNotNeeded = true
            return@LaunchedEffect
        }
        translating = true
        try {
            // 先让原文完成至少一帧渲染，再开始翻译；解析/翻译全程在后台线程，避免阻塞首屏。
            withFrameNanos { }
            delay(100)
            val res = withContext(Dispatchers.Default) {
                MarkdownTranslator.translate(d.text) { done, total ->
                    mainHandler.post {
                        progressDone = done
                        progressTotal = total
                    }
                }
            }
            if (res != null && res.markdown != d.text) {
                translatedText = res.markdown
                translateTruncated = res.truncated
            } else {
                translateError = "翻译服务暂不可用，可在「设置 → 项目汉化」配置翻译接口"
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            translateError = e.message ?: "翻译失败"
        } finally {
            translating = false
        }
    }

    fun onStarClick() {
        if (SettingsStore.githubToken.isBlank()) {
            Toast.makeText(context, "请先登录 GitHub 账号后再打星", Toast.LENGTH_SHORT).show()
            return
        }
        if (starBusy) return
        starBusy = true
        scope.launch {
            try {
                val current = starred ?: withContext(Dispatchers.IO) {
                    GithubApi.isStarred(repo.owner, repo.name)
                }.also { starred = it }
                if (current) {
                    Toast.makeText(context, "已经 Star 过这个项目了", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                withContext(Dispatchers.IO) { GithubApi.setStarred(repo.owner, repo.name, true) }
                starred = true
                Toast.makeText(context, "已 Star ${repo.fullName}", Toast.LENGTH_SHORT).show()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(context, e.message ?: "打星失败，请稍后重试", Toast.LENGTH_LONG).show()
            } finally {
                starBusy = false
            }
        }
    }

    fun loadReleases() {
        if (releasesLoading) return
        releasesLoading = true
        releasesError = null
        scope.launch {
            try {
                val list = withContext(Dispatchers.IO) {
                    GithubApi.getReleases(repo.owner, repo.name, repo.defaultBranch)
                }
                releases = list
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                releasesError = e.message ?: "Release 加载失败"
            } finally {
                releasesLoading = false
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 4.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.Filled.ArrowBack, contentDescription = "返回", tint = MaterialTheme.colorScheme.onSurface)
            }
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "${repo.owner}/",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
                Text(
                    text = repo.name,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = { shareRepo(context, repo) }) {
                Icon(Icons.Filled.Share, contentDescription = "分享项目", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = { openBrowser(context, repo.htmlUrl) }) {
                Icon(Icons.Filled.OpenInNew, contentDescription = "在浏览器打开", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        val heroShape = RoundedCornerShape(22.dp)
        // 阴影放在最底层，背景与描边依次叠在上面，避免透明 Surface 的阴影盖住渐变。
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .shadow(1.dp, heroShape, clip = false)
                .clip(heroShape)
                .background(
                    Brush.linearGradient(
                        listOf(
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                            MaterialTheme.colorScheme.surface
                        )
                    ),
                    heroShape
                )
                .border(1.dp, MaterialTheme.colorScheme.outline, heroShape)
        ) {
            Column(Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ProjectAvatar(repo, 44.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = repo.name,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "${repo.owner} · ${repo.language ?: "未标注语言"} · ${repo.license ?: "未标注许可证"}",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (!repo.description.isNullOrBlank()) {
                    Spacer(Modifier.height(8.dp))
                    val desc = rememberAutoTranslated(
                        text = repo.description,
                        enabled = SettingsStore.translateEnabled,
                        maxChars = 600
                    )
                    Row(verticalAlignment = Alignment.Top) {
                        Text(
                            text = desc ?: repo.description,
                            modifier = Modifier.weight(1f),
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (desc != null && desc != repo.description) {
                            Spacer(Modifier.width(6.dp))
                            PillTag(
                                text = "译",
                                color = MaterialTheme.colorScheme.primary,
                                background = MaterialTheme.colorScheme.primaryContainer
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { RepoMetaRow(repo, showForks = false) }
                    Spacer(Modifier.width(4.dp))
                    StarButton(
                        loggedIn = loggedIn,
                        starred = starred,
                        busy = starBusy,
                        onClick = { onStarClick() }
                    )
                    Spacer(Modifier.width(5.dp))
                    FollowButton(
                        followed = followed,
                        onClick = {
                            when (FollowStore.toggle(repo)) {
                                true -> Toast.makeText(context, "已关注 ${repo.fullName}", Toast.LENGTH_SHORT).show()
                                false -> Toast.makeText(context, "已取消关注 ${repo.fullName}", Toast.LENGTH_SHORT).show()
                                null -> Toast.makeText(
                                    context,
                                    "关注已达上限（${FollowStore.MAX_ITEMS} 个），请先取消部分关注",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    )
                }
            }
        }

        Button(
            onClick = {
                sheetVisible = true
                if (releases == null) loadReleases()
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .height(52.dp),
            shape = RoundedCornerShape(16.dp)
        ) {
            Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text("下载 Release", fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(8.dp))
            Text(
                "版本与更新日志",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.82f)
            )
        }

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 16.dp)
                .padding(bottom = 10.dp),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            shadowElevation = 1.dp
        ) {
            val doc = readme
            val showBar = doc != null && doc.renderable && SettingsStore.translateEnabled && !translateNotNeeded
            val displayDoc = if (doc != null && !showOriginal && translatedText != null) {
                doc.copy(text = translatedText!!)
            } else doc
            when {
                readmeLoading && doc == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                }

                readmeError != null && doc == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    MessageState(
                        emoji = "📄",
                        title = "README 未加载",
                        message = readmeError,
                        actionLabel = "重新加载",
                        onAction = { readmeTick++ }
                    )
                }

                doc == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    MessageState(emoji = "📄", title = "该仓库没有 README", message = "仍可点击上方按钮下载 Release 文件。")
                }

                showBar -> Column(Modifier.fillMaxSize()) {
                    TranslateBar(
                        translating = translating,
                        done = progressDone,
                        total = progressTotal,
                        hasTranslation = translatedText != null,
                        showOriginal = showOriginal,
                        error = translateError,
                        truncated = translateTruncated,
                        onToggle = { showOriginal = !showOriginal },
                        onRetry = { translateTick++ }
                    )
                    ReadmeWebView(
                        doc = displayDoc ?: doc,
                        owner = repo.owner,
                        repo = repo.name,
                        branch = repo.defaultBranch,
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        refreshing = readmeLoading,
                        onRefresh = { readmeTick++ },
                        reloadKey = readmeTick + if (showOriginal) 0 else 1000
                    )
                }

                else -> ReadmeWebView(
                    doc = displayDoc ?: doc,
                    owner = repo.owner,
                    repo = repo.name,
                    branch = repo.defaultBranch,
                    modifier = Modifier.fillMaxSize(),
                    refreshing = readmeLoading,
                    onRefresh = { readmeTick++ },
                    reloadKey = readmeTick
                )
            }
        }
    }

    if (sheetVisible) {
        ModalBottomSheet(
            onDismissRequest = { sheetVisible = false },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            ReleaseSheetContent(
                repo = repo,
                releases = releases,
                loading = releasesLoading,
                error = releasesError,
                onRetry = { loadReleases() },
                onDownload = { pending ->
                    sheetVisible = false
                    onDownload(pending)
                }
            )
        }
    }
}

@Composable
private fun ReleaseSheetContent(
    repo: Repo,
    releases: List<ReleaseInfo>?,
    loading: Boolean,
    error: String?,
    onRetry: () -> Unit,
    onDownload: (PendingDownload) -> Unit
) {
    val list = releases ?: emptyList()
    // 默认展开最新版本（列表第一条），其余版本折叠；可同时展开多个版本对比
    val expandedTags = remember(list) {
        mutableStateListOf<String>().also { tags ->
            val first = list.firstOrNull()
            if (first != null && !first.isBranchFallback) tags.add(first.tag)
        }
    }
    var fullLogTag by remember(list) { mutableStateOf<String?>(null) }
    val hasReleases = list.isNotEmpty() && !list.first().isBranchFallback
    val maxListHeight = (LocalConfiguration.current.screenHeightDp * 0.62f).coerceIn(300f, 560f).dp

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp)
            .padding(bottom = 16.dp)
    ) {
        Text(
            "版本与更新日志",
            fontSize = 18.sp,
            fontWeight = FontWeight.ExtraBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = if (hasReleases) {
                "${repo.fullName} · ${list.size} 个发布版本 · 点软件名展开日志"
            } else {
                repo.fullName
            },
            fontSize = 11.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(12.dp))

        when {
            loading -> Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(180.dp),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
            }

            error != null -> MessageState(
                emoji = "⚠️",
                title = "Release 加载失败",
                message = error,
                actionLabel = "重试",
                onAction = onRetry
            )

            list.isEmpty() -> MessageState(emoji = "📦", title = "没有可下载文件")

            else -> LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxListHeight),
                contentPadding = PaddingValues(bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(list, key = { _, r -> "rel-${r.tag}" }) { index, rel ->
                    val isLatest = index == 0 && !rel.prerelease && !rel.isBranchFallback
                    ReleaseVersionCard(
                        repo = repo,
                        release = rel,
                        isLatest = isLatest,
                        expanded = rel.tag in expandedTags,
                        showFullLog = fullLogTag == rel.tag,
                        onToggle = {
                            if (!expandedTags.remove(rel.tag)) expandedTags.add(rel.tag)
                        },
                        onToggleFullLog = {
                            fullLogTag = if (fullLogTag == rel.tag) null else rel.tag
                        },
                        onDownload = { asset ->
                            onDownload(
                                PendingDownload(
                                    owner = repo.owner,
                                    repo = repo.name,
                                    tag = rel.tag,
                                    fileName = asset.name,
                                    size = asset.size,
                                    url = asset.downloadUrl,
                                    sha256 = asset.digest
                                        ?.substringAfter("sha256:", "")
                                        ?.trim()
                                        ?.lowercase()
                                        ?.takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
                                )
                            )
                        }
                    )
                }
                item(key = "disclaimer") {
                    Text(
                        "文件来自第三方开源项目，请自行确认许可与安全性。下载后可在「下载」页查看进度。",
                        fontSize = 10.5.sp,
                        lineHeight = 15.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ReleaseVersionCard(
    repo: Repo,
    release: ReleaseInfo,
    isLatest: Boolean,
    expanded: Boolean,
    showFullLog: Boolean,
    onToggle: () -> Unit,
    onToggleFullLog: () -> Unit,
    onDownload: (ReleaseAsset) -> Unit
) {
    val notes = remember(release.notes) { ReleaseNotesParser.parse(release.notes) }
    val recommended = remember(release) {
        release.assets.maxByOrNull { it.downloadCount } ?: release.sourceAssets.firstOrNull()
    }
    var showSources by rememberSaveable(release.tag) { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    val chevronAngle by animateFloatAsState(
        targetValue = if (expanded) 180f else -90f,
        label = "releaseChevron"
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape),
        shape = shape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (expanded) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
            } else {
                MaterialTheme.colorScheme.outline
            }
        ),
        shadowElevation = if (expanded) 2.dp else 0.dp
    ) {
        Column(Modifier.fillMaxWidth()) {
            // 卡片头：点软件名/版本名区域展开或收起日志；右侧独立按钮只负责下载推荐文件
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = repo.name,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (!release.isBranchFallback) {
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = release.tag,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(MaterialTheme.colorScheme.secondaryContainer)
                                    .padding(horizontal = 5.dp, vertical = 2.dp),
                                maxLines = 1
                            )
                            when {
                                isLatest -> {
                                    Spacer(Modifier.width(4.dp))
                                    PillTag(
                                        text = "最新",
                                        color = MaterialTheme.colorScheme.primary,
                                        background = MaterialTheme.colorScheme.primaryContainer
                                    )
                                }

                                release.prerelease -> {
                                    Spacer(Modifier.width(4.dp))
                                    PillTag(text = "预发布", color = Color(0xFF92400E), background = Color(0xFFFEF3C7))
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = versionMeta(release, notes),
                        fontSize = 10.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (recommended != null) {
                    Spacer(Modifier.width(6.dp))
                    DownloadPillButton(
                        compact = true,
                        label = "下载 ${release.tag} 推荐文件",
                        onClick = { onDownload(recommended) }
                    )
                }
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Filled.ExpandMore,
                    contentDescription = if (expanded) "收起该版本" else "展开该版本",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(18.dp)
                        .rotate(chevronAngle)
                )
            }

            if (expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 10.dp, bottom = 10.dp)
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(MaterialTheme.colorScheme.outlineVariant)
                    )
                    Spacer(Modifier.height(8.dp))

                    when {
                        release.isBranchFallback -> Text(
                            "该仓库还没有发布 Release，以下为默认分支源码包。",
                            fontSize = 11.5.sp,
                            lineHeight = 17.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        notes.hasContent -> {
                            ReleaseNotesBox(notes = notes, showAll = showFullLog)
                            if (notes.lineCount > NOTES_PREVIEW_LINES) {
                                TextButton(
                                    onClick = onToggleFullLog,
                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                                    modifier = Modifier.height(28.dp)
                                ) {
                                    Text(
                                        text = if (showFullLog) "收起日志" else "展开全部 ${notes.lineCount} 项",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }

                        else -> Text(
                            "该版本未填写更新说明",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Spacer(Modifier.height(10.dp))
                    Text(
                        "下载文件（${release.allAssets.size} 个）",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    val topAssetId = release.assets
                        .filter { it.downloadCount > 0 }
                        .maxByOrNull { it.downloadCount }
                        ?.id

                    release.assets.forEach { asset ->
                        AssetRow(
                            asset = asset,
                            recommended = topAssetId != null && asset.id == topAssetId,
                            onClick = { onDownload(asset) }
                        )
                    }

                    if (release.sourceAssets.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { showSources = !showSources }
                                .padding(horizontal = 2.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "源码包（${release.sourceAssets.size} 个）",
                                modifier = Modifier.weight(1f),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Icon(
                                imageVector = Icons.Filled.ExpandMore,
                                contentDescription = if (showSources) "收起源码包" else "展开源码包",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .size(16.dp)
                                    .rotate(if (showSources) 0f else -90f)
                            )
                        }
                        if (showSources) {
                            release.sourceAssets.forEach { asset ->
                                AssetRow(
                                    asset = asset,
                                    recommended = false,
                                    onClick = { onDownload(asset) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReleaseNotesBox(notes: ReleaseNotes, showAll: Boolean) {
    var remaining = if (showAll) Int.MAX_VALUE else NOTES_PREVIEW_LINES
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp)
        ) {
            notes.sections.forEach { section ->
                if (remaining <= 0) return@forEach
                val heading = section.heading
                if (!heading.isNullOrBlank()) {
                    Text(
                        text = heading,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 4.dp, bottom = 1.dp)
                    )
                }
                section.lines.forEach { line ->
                    if (remaining <= 0) return@forEach
                    Row(Modifier.fillMaxWidth().padding(top = 2.dp)) {
                        if (line.bullet) {
                            Text(
                                "•",
                                fontSize = 11.5.sp,
                                lineHeight = 17.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.width(9.dp)
                            )
                        }
                        Text(
                            text = line.text,
                            fontSize = 11.5.sp,
                            lineHeight = 17.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.82f)
                        )
                    }
                    remaining--
                }
            }
        }
    }
}

private fun versionMeta(release: ReleaseInfo, notes: ReleaseNotes): String {
    if (release.isBranchFallback) return "默认分支源码包"
    val parts = ArrayList<String>(2)
    val date = formatDate(release.publishedAt)
    if (date.isNotBlank()) parts.add(date)
    parts.add(if (notes.hasContent) "${notes.lineCount} 项更新" else "未填写更新说明")
    return parts.joinToString(" · ")
}

@Composable
private fun DownloadPillButton(compact: Boolean, label: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Row(
        modifier = Modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.primary)
            .clickable(onClick = onClick)
            .semantics { contentDescription = label }
            .padding(
                horizontal = if (compact) 10.dp else 12.dp,
                vertical = if (compact) 6.dp else 7.dp
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Filled.Download,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.size(if (compact) 13.dp else 14.dp)
        )
        Spacer(Modifier.width(3.dp))
        Text(
            text = "下载",
            fontSize = if (compact) 11.sp else 11.5.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onPrimary
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AssetRow(asset: ReleaseAsset, recommended: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .clip(shape),
        shape = shape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.85f))
    ) {
        Row(Modifier.padding(9.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        if (asset.isSource) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.primaryContainer
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = fileBadge(asset.name),
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = if (asset.isSource) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
            Spacer(Modifier.width(9.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = asset.name,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 16.sp
                )
                Spacer(Modifier.height(4.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    if (!asset.isSource && asset.size > 0) {
                        Text(
                            text = formatSize(asset.size),
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.align(Alignment.CenterVertically)
                        )
                    }
                    val platform = assetPlatform(asset.name)
                    if (platform != null) {
                        PillTag(
                            text = platform,
                            color = MaterialTheme.colorScheme.secondary,
                            background = MaterialTheme.colorScheme.secondaryContainer
                        )
                    }
                    if (recommended) {
                        PillTag(text = "推荐", color = Color(0xFF92400E), background = Color(0xFFFEF3C7))
                    }
                    if (!asset.isSource) {
                        if (asset.digest != null) {
                            Text(
                                text = "SHA-256",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.align(Alignment.CenterVertically)
                            )
                        } else {
                            Text(
                                text = "无摘要",
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.align(Alignment.CenterVertically)
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            DownloadPillButton(
                compact = true,
                label = "下载 ${asset.name}",
                onClick = onClick
            )
        }
    }
}

private fun fileBadge(name: String): String {
    val lower = name.lowercase()
    return when {
        lower.endsWith(".tar.gz") || lower.endsWith(".tgz") -> "TGZ"
        lower.endsWith(".tar.xz") -> "TXZ"
        lower.endsWith(".tar.bz2") -> "TBZ"
        lower.endsWith(".zip") -> "ZIP"
        else -> lower.substringAfterLast('.', "").take(4).uppercase().ifBlank { "FILE" }
    }
}

private fun assetPlatform(name: String): String? {
    val n = name.lowercase()
    return when {
        n.endsWith(".apk") || n.endsWith(".aab") -> "Android"
        n.endsWith(".ipa") -> "iOS"
        n.endsWith(".exe") || n.endsWith(".msi") -> "Windows"
        n.endsWith(".dmg") || n.endsWith(".pkg") -> "macOS"
        n.endsWith(".deb") || n.endsWith(".rpm") || n.endsWith(".appimage") -> "Linux"
        n.endsWith(".jar") -> "Java"
        else -> null
    }
}

@Composable
private fun TranslateBar(
    translating: Boolean,
    done: Int,
    total: Int,
    hasTranslation: Boolean,
    showOriginal: Boolean,
    error: String?,
    truncated: Boolean,
    onToggle: () -> Unit,
    onRetry: () -> Unit
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "译",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                when {
                    translating -> Text(
                        "正在译为中文 ${if (total > 0) done * 100 / total else 0}% · 当前显示原文",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )

                    hasTranslation -> Text(
                        when {
                            showOriginal -> "当前显示原文"
                            truncated -> "已译为中文（超长部分保留原文）"
                            else -> "已译为中文 · 代码、链接与图片保持原样"
                        },
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    error != null -> Text(
                        error,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )

                    else -> Text(
                        "正在准备翻译…",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (hasTranslation) {
                TextButton(
                    onClick = onToggle,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.height(30.dp)
                ) {
                    Text(if (showOriginal) "查看译文" else "查看原文", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                }
            } else if (!translating && error != null) {
                TextButton(
                    onClick = onRetry,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.height(30.dp)
                ) {
                    Text("重试", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        if (translating) {
            val frac = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
            LinearProgressIndicator(
                progress = { frac },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.outline
            )
        }
    }
}

@Composable
private fun StarButton(
    loggedIn: Boolean,
    starred: Boolean?,
    busy: Boolean,
    onClick: () -> Unit
) {
    val filled = loggedIn && starred == true
    val tint = when {
        !loggedIn -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
        filled -> XStarInk
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val background = when {
        !loggedIn -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
        filled -> XStarSoft
        else -> MaterialTheme.colorScheme.surface
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(background)
            .border(1.dp, if (filled) XStar.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp))
            .clickable(enabled = !busy, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (busy) {
            CircularProgressIndicator(
                modifier = Modifier.size(14.dp),
                strokeWidth = 2.dp,
                color = tint
            )
        } else {
            Icon(
                imageVector = if (filled) Icons.Filled.Star else Icons.Filled.StarBorder,
                contentDescription = if (filled) "已 Star" else "给项目打星",
                tint = tint,
                modifier = Modifier.size(15.dp)
            )
        }
        Spacer(Modifier.width(3.dp))
        Text(
            text = if (filled) "已 Star" else "Star",
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = tint
        )
    }
}

@Composable
private fun FollowButton(
    followed: Boolean,
    onClick: () -> Unit
) {
    val tint = if (followed) Color.White else FollowBlue
    val background = if (followed) FollowBlue else MaterialTheme.colorScheme.surface
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(background)
            .border(
                1.dp,
                FollowBlue.copy(alpha = if (followed) 1f else 0.45f),
                RoundedCornerShape(10.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (followed) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder,
            contentDescription = if (followed) "取消关注" else "关注项目",
            tint = tint,
            modifier = Modifier.size(15.dp)
        )
        Spacer(Modifier.width(3.dp))
        Text(
            text = if (followed) "取消关注" else "关注",
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = tint
        )
    }
}

private fun buildShareText(repo: Repo): String = buildString {
    append("项目名称：").append(repo.fullName).append('\n')
    append("仓库地址：").append(repo.htmlUrl.ifBlank { "https://github.com/${repo.owner}/${repo.name}" })
    val desc = repo.description?.trim()
    if (!desc.isNullOrBlank()) {
        append('\n')
        append("项目描述：").append(desc)
    }
}

private fun shareRepo(context: Context, repo: Repo) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, repo.fullName)
        putExtra(Intent.EXTRA_TEXT, buildShareText(repo))
    }
    try {
        context.startActivity(Intent.createChooser(send, "分享项目").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Exception) {
        Toast.makeText(context, "无法调起系统分享", Toast.LENGTH_SHORT).show()
    }
}

private fun openBrowser(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Exception) {
        Toast.makeText(context, "无法打开浏览器", Toast.LENGTH_SHORT).show()
    }
}

private const val NOTES_PREVIEW_LINES = 8
