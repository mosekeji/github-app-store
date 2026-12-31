package com.xingbang.app

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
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

    LaunchedEffect(categorySlug, periodKey, submitted, reloadTick, tokenVersion) {
        // 切换分类/周期/搜索词时先清空旧列表并回到顶部；下拉刷新则保留旧数据直到新数据到达。
        if (lastQueryKey.value != queryKey) {
            lastQueryKey.value = queryKey
            repos = emptyList()
            listState.scrollToItem(0)
        }
        loading = true
        error = null
        try {
            // 冷启动/切换分类时先用磁盘里的上一次快照渲染，网络请求返回后再原地刷新（降级为弱网体验兜底）。
            if (repos.isEmpty()) {
                val snapshot = withContext(Dispatchers.IO) {
                    if (searching) GithubApi.searchReposSnapshot(submitted)
                    else GithubApi.rankReposSnapshot(categorySlug, period)
                }
                if (snapshot != null && repos.isEmpty()) repos = snapshot
            }
            val result = withContext(Dispatchers.IO) {
                if (searching) GithubApi.searchRepos(submitted, force = refreshing)
                else GithubApi.rankRepos(categorySlug, period, force = refreshing)
            }
            repos = result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = e.message ?: "加载失败，请稍后重试"
            if (repos.isEmpty()) {
                error = msg
            } else {
                // 刷新失败不清空已有列表，仅提示失败原因。
                Toast.makeText(context, "刷新失败：$msg", Toast.LENGTH_SHORT).show()
            }
        } finally {
            loading = false
            refreshing = false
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
                    Spacer(Modifier.width(6.dp))
                    PillTag("非官方", MaterialTheme.colorScheme.onSurfaceVariant, MaterialTheme.colorScheme.surfaceVariant)
                }
                Text("发现今天最值得看的开源项目", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = {
                refreshing = true
                GithubApi.clearCache()
                reloadTick++
            }) {
                Icon(Icons.Filled.Refresh, contentDescription = "刷新", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        TextField(
            value = query,
            onValueChange = {
                query = it
                if (it.isEmpty() && submitted.isNotEmpty()) submitted = ""
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(15.dp)),
            placeholder = { Text("搜索项目、作者或关键词", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = {
                        query = ""
                        submitted = ""
                    }) {
                        Icon(Icons.Filled.Close, contentDescription = "清除", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(15.dp),
            textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { submitSearch() }),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surface,
                unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                disabledContainerColor = MaterialTheme.colorScheme.surface,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
                cursorColor = MaterialTheme.colorScheme.primary,
                focusedTextColor = MaterialTheme.colorScheme.onSurface,
                unfocusedTextColor = MaterialTheme.colorScheme.onSurface
            )
        )

        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = {
                refreshing = true
                GithubApi.clearCache()
                reloadTick++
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
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "排行榜",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.weight(1f)
                                )
                                PeriodSelector(
                                    selectedKey = periodKey,
                                    onSelect = onPeriodChange,
                                    modifier = Modifier.width(168.dp)
                                )
                            }
                            Text(
                                text = buildString {
                                    append("冷启动榜 · 近 ${period.days} 天有推送 · 按总 Star 排序")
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

                    else -> itemsIndexed(repos, key = { index, repo -> "${repo.id}-$index" }) { index, repo ->
                        RepoCard(
                            repo = repo,
                            rank = if (searching) null else index + 1,
                            modifier = Modifier.padding(horizontal = 16.dp),
                            followed = FollowStore.isFollowed(repo),
                            onToggleFollow = { toggleFollow(repo) },
                            onClick = { onOpenRepo(repo) }
                        )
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
                    fontSize = 11.5.sp,
                    fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
