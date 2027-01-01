package com.xingbang.app

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    categorySlug: String,
    onCategoryChange: (String) -> Unit,
    periodKey: String,
    onPeriodChange: (String) -> Unit,
    onOpenRepo: (Repo) -> Unit
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    var query by rememberSaveable { mutableStateOf("") }
    var submitted by rememberSaveable { mutableStateOf("") }
    var repos by remember { mutableStateOf<List<Repo>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var reloadTick by remember { mutableIntStateOf(0) }
    val searching = submitted.isNotBlank()
    val period = Catalog.periodByKey(periodKey)
    val category = Catalog.categoryBySlug(categorySlug)
    val tokenVersion = SettingsStore.githubToken

    val listState = rememberLazyListState()
    val queryKey = "$categorySlug|$periodKey|$submitted"
    val lastQueryKey = remember { mutableStateOf("") }
    var page by remember { mutableIntStateOf(1) }
    var hasMore by remember { mutableStateOf(true) }
    var loadingMore by remember { mutableStateOf(false) }
    var moreError by remember { mutableStateOf<String?>(null) }
    var loadRequest by remember { mutableIntStateOf(0) }

    // 首屏与「刷新首屏」只取第 1 页；下拉刷新与滚动到底都走追加下一页，不重置已展开的项目。
    LaunchedEffect(categorySlug, periodKey, submitted, reloadTick, tokenVersion) {
        if (lastQueryKey.value != queryKey) {
            lastQueryKey.value = queryKey
            repos = emptyList()
            page = 1
            hasMore = true
            moreError = null
            listState.scrollToItem(0)
        }
        loading = true
        error = null
        moreError = null
        try {
            // 冷启动先用磁盘快照渲染首屏，网络返回后再原地刷新。
            if (repos.isEmpty()) {
                val snapshot = withContext(Dispatchers.IO) {
                    if (searching) GithubApi.searchReposPageSnapshot(submitted)
                    else GithubApi.rankReposPageSnapshot(categorySlug, period)
                }
                if (snapshot != null && repos.isEmpty()) repos = snapshot
            }
            val first = withContext(Dispatchers.IO) {
                if (searching) GithubApi.searchReposPage(submitted, 1, force = refreshing)
                else GithubApi.rankReposPage(categorySlug, period, 1, force = refreshing)
            }
            // 切分类 / 周期期间被取消的旧请求不得写回。
            if (lastQueryKey.value == queryKey) {
                repos = first
                page = 1
                hasMore = first.size >= GithubApi.RANK_PAGE_SIZE
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = e.message ?: "加载失败，请稍后重试"
            if (repos.isEmpty()) error = msg
            else Toast.makeText(context, "刷新失败：$msg", Toast.LENGTH_SHORT).show()
        } finally {
            loading = false
            refreshing = false
        }
    }

    // 滚到末尾前 3 项时自动发一次加载令牌：无需手动点按钮，滑到底就追加下一批 30 个。
    // 令牌只在布尔值翻转时递增一次，配合 LaunchedEffect(loadRequest) 的 loadingMore 守卫，不会连发。
    val shouldLoadMore by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount > 0 && lastVisible >= info.totalItemsCount - 3 &&
                hasMore && !loading && !loadingMore && moreError == null && repos.isNotEmpty()
        }
    }
    LaunchedEffect(shouldLoadMore) {
        if (shouldLoadMore) loadRequest++
    }
    LaunchedEffect(loadRequest) {
        if (loadRequest == 0 || loading || loadingMore || !hasMore) return@LaunchedEffect
        val keyAtStart = queryKey
        val next = page + 1
        if (next > GithubApi.RANK_MAX_PAGE) {
            hasMore = false
            return@LaunchedEffect
        }
        loadingMore = true
        moreError = null
        try {
            val batch = withContext(Dispatchers.IO) {
                if (searching) GithubApi.searchReposPage(submitted, next)
                else GithubApi.rankReposPage(categorySlug, period, next)
            }
            if (lastQueryKey.value != keyAtStart) return@LaunchedEffect
            // 排序按 Star 稳定，但翻页间隔内数据可能漂移，按 id 去重避免 LazyColumn key 冲突。
            val known = repos.mapTo(HashSet()) { it.id }
            val fresh = batch.filter { known.add(it.id) }
            repos = repos + fresh
            page = next
            hasMore = batch.size >= GithubApi.RANK_PAGE_SIZE &&
                fresh.isNotEmpty() && next < GithubApi.RANK_MAX_PAGE
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 422 通常是越过 GitHub Search 的 1000 条结果窗口，视为到底而不是可重试错误。
            if (e is ApiException && e.status == 422) {
                hasMore = false
            } else {
                moreError = e.message ?: "加载失败"
            }
        } finally {
            loadingMore = false
        }
    }

    fun submitSearch() {
        val q = query.trim()
        if (q.isEmpty()) {
            submitted = ""
            return
        }
        if (q.length < 2) {
            Toast.makeText(context, "搜索词至少 2 个字符", Toast.LENGTH_SHORT).show()
            return
        }
        focusManager.clearFocus()
        submitted = q
    }

    fun toggleFollow(repo: Repo) {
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

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(
                        painter = painterResource(R.drawable.ic_brand),
                        contentDescription = "GitHub 星榜图标",
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("GitHub 星榜", fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, color = MaterialTheme.colorScheme.onBackground)
                }
                Text("发现今天最值得看的开源项目", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(
                onClick = {
                    refreshing = true
                    GithubApi.clearCache()
                    reloadTick++
                },
                enabled = !loadingMore
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = "刷新", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        val searchShape = RoundedCornerShape(14.dp)
        val searchInteraction = remember { MutableInteractionSource() }
        val searchColors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent,
            disabledContainerColor = Color.Transparent,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent,
            cursorColor = MaterialTheme.colorScheme.primary,
            focusedTextColor = MaterialTheme.colorScheme.onSurface,
            unfocusedTextColor = MaterialTheme.colorScheme.onSurface
        )
        // 用 BasicTextField + DecorationBox 精确控制内边距：M3 的 TextField 最小高度 56dp、
        // 上下各 16dp 内容边距，直接压高度会挤压图标与文字。这里固定 42dp、上下 0dp。
        BasicTextField(
            value = query,
            onValueChange = {
                query = it
                if (it.isEmpty() && submitted.isNotEmpty()) submitted = ""
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .height(42.dp)
                .clip(searchShape)
                .background(MaterialTheme.colorScheme.surface, searchShape)
                .border(1.dp, MaterialTheme.colorScheme.outline, searchShape),
            textStyle = TextStyle(fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface),
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { submitSearch() }),
            interactionSource = searchInteraction,
            decorationBox = { innerTextField ->
                TextFieldDefaults.DecorationBox(
                    value = query,
                    innerTextField = innerTextField,
                    enabled = true,
                    singleLine = true,
                    visualTransformation = VisualTransformation.None,
                    interactionSource = searchInteraction,
                    contentPadding = TextFieldDefaults.contentPaddingWithoutLabel(
                        start = 12.dp,
                        end = 6.dp,
                        top = 0.dp,
                        bottom = 0.dp
                    ),
                    placeholder = {
                        Text(
                            "搜索项目、作者或关键词",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    leadingIcon = {
                        Icon(
                            Icons.Filled.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(
                                onClick = { query = ""; submitted = "" },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    Icons.Filled.Close,
                                    contentDescription = "清除",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    },
                    shape = searchShape,
                    colors = searchColors,
                    container = {}
                )
            }
        )

        PullToRefreshBox(
            isRefreshing = loadingMore,
            onRefresh = {
                // 下拉刷新同样追加下一批 30 个；已经到底时退化为刷新首屏。
                // 列表不在顶部时 PTR 手势不触发，但滚动到底会自动追加（shouldLoadMore）。
                if (hasMore) {
                    loadRequest++
                } else {
                    refreshing = true
                    GithubApi.clearCache()
                    reloadTick++
                }
            },
            modifier = Modifier
                .fillMaxSize()
                .weight(1f)
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 6.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!searching) {
                    item(key = "period") {
                        Column {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 18.dp, end = 16.dp, top = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    "排行榜",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = MaterialTheme.colorScheme.onBackground
                                )
                                // 五档并排：新秀 / 日 / 周 / 月 / 总，占满标题右侧剩余宽度后均分。
                                PeriodSelector(
                                    selectedKey = periodKey,
                                    onSelect = onPeriodChange,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Text(
                                text = buildString {
                                    when {
                                        period.rookie -> {
                                            append("新秀榜 · 近 ${period.days} 天新建")
                                            append(" · 按总 Star 排序")
                                        }
                                        period.allTime -> append("总榜 · 全历史累计 Star")
                                        else -> {
                                            append("${period.label} · 近 ${period.days} 天有推送")
                                            append(" · 按总 Star 排序")
                                        }
                                    }
                                    if (category != null) append(" · #${category.topic}")
                                },
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 18.dp, top = 5.dp, end = 16.dp)
                            )
                        }
                    }
                    item(key = "cats") {
                        CategoryRow(selected = categorySlug, onSelect = onCategoryChange)
                    }
                } else {
                    item(key = "searchheader") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "搜索「$submitted」的结果",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                "返回榜单",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        query = ""
                                        submitted = ""
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }

                if (loading && repos.isNotEmpty()) {
                    item(key = "refreshbar") {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .height(2.dp),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                when {
                    loading && repos.isEmpty() -> item(key = "loading") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 56.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                        }
                    }

                    error != null && repos.isEmpty() -> item(key = "error") {
                        val errText = buildString {
                            append(error ?: "")
                            if (error?.contains("网络连接失败") == true) {
                                append("\n已自动尝试直连优选 IP 与匿名 API 反代；仍失败可在「设置」里填写自定义 API 地址，或更换网络后重试。")
                            }
                        }
                        MessageState(
                            emoji = "📡",
                            title = "加载失败",
                            message = errText,
                            actionLabel = "重试",
                            onAction = { reloadTick++ }
                        )
                    }

                    repos.isEmpty() && !loading -> item(key = "empty") {
                        MessageState(
                            emoji = "🔍",
                            title = if (searching) "没有找到相关项目" else "这个分类暂时没有符合条件的项目",
                            message = if (searching) "换一个关键词试试。" else "可以切换到更长的周期或稍后再看。"
                        )
                    }

                    else -> {
                        itemsIndexed(repos, key = { index, repo -> "${repo.id}-$index" }) { index, repo ->
                            RepoCard(
                                repo = repo,
                                rank = if (searching) null else index + 1,
                                topBadge = period.badge,
                                modifier = Modifier.padding(horizontal = 16.dp),
                                followed = FollowStore.isFollowed(repo),
                                onToggleFollow = { toggleFollow(repo) },
                                onClick = { onOpenRepo(repo) }
                            )
                        }
                        when {
                            loadingMore -> item(key = "loadmore-progress") {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        "下一页 30 个内容正在加载",
                                        fontSize = 11.5.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            moreError != null -> item(key = "loadmore-error") {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(
                                        "加载更多失败：$moreError",
                                        fontSize = 11.5.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    TextButton(onClick = { loadRequest++ }) {
                                        Text("重试", fontSize = 12.sp)
                                    }
                                }
                            }
                            hasMore -> item(key = "loadmore-hint") {
                                Box(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    TextButton(onClick = { loadRequest++ }) {
                                        Text(
                                            "下滑自动加载 · 点此立即加载下一页 30 个",
                                            fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }
                            repos.isNotEmpty() -> item(key = "listend") {
                                Box(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        "已显示全部 ${repos.size} 个项目",
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CategoryRow(selected: String, onSelect: (String) -> Unit) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item(key = "all") {
            ChipPill(label = "全部", selected = selected == "all") { onSelect("all") }
        }
        items(Catalog.categories, key = { it.slug }) { c ->
            ChipPill(label = c.name, selected = selected == c.slug) { onSelect(c.slug) }
        }
    }
}

@Composable
private fun ChipPill(label: String, selected: Boolean, onClick: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onBackground
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) ink else MaterialTheme.colorScheme.surface)
            .border(
                1.dp,
                if (selected) ink else MaterialTheme.colorScheme.outline,
                RoundedCornerShape(999.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            color = if (selected) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold
        )
    }
}

@Composable
private fun PeriodSelector(selectedKey: String, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
            .padding(3.dp)
    ) {
        Catalog.periods.forEach { p ->
            val selected = p.key == selectedKey
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(9.dp))
                    .background(
                        if (selected) MaterialTheme.colorScheme.surface else Color.Transparent
                    )
                    .clickable { onSelect(p.key) }
                    .padding(vertical = 5.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = p.label,
                    fontSize = 11.sp,
                    maxLines = 1,
                    fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

