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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.ExperimentalMaterial3Api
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
    var showFollow by rememberSaveable { mutableStateOf(false) }
    val searching = submitted.isNotBlank()
    val period = Catalog.periodByKey(periodKey)
    val category = Catalog.categoryBySlug(categorySlug)
    val tokenVersion = SettingsStore.githubToken

    LaunchedEffect(categorySlug, periodKey, submitted, reloadTick, tokenVersion, showFollow) {
        if (showFollow) {
            loading = false
            refreshing = false
            error = null
            return@LaunchedEffect
        }
        loading = true
        error = null
        try {
            val result = withContext(Dispatchers.IO) {
                if (searching) GithubApi.searchRepos(submitted) else GithubApi.rankRepos(categorySlug, period)
            }
            repos = result
        } catch (e: Exception) {
            repos = emptyList()
            error = e.message ?: "加载失败，请稍后重试"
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
        showFollow = false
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
                .padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(
                        painter = painterResource(R.drawable.ic_brand),
                        contentDescription = "星榜图标",
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(8.dp))
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("星榜", fontSize = 25.sp, fontWeight = FontWeight.ExtraBold, color = MaterialTheme.colorScheme.onBackground)
                    Spacer(Modifier.width(8.dp))
                    PillTag("非官方", MaterialTheme.colorScheme.onSurfaceVariant, MaterialTheme.colorScheme.surfaceVariant)
                }
                Text("发现 GitHub 热门项目", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp)),
            placeholder = { Text("搜索 GitHub 项目", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) },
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
            shape = RoundedCornerShape(16.dp),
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
            val follows = FollowStore.items
            val followCount = follows.size
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (!searching) {
                    item(key = "cats") {
                        CategoryRow(selected = categorySlug, onSelect = onCategoryChange)
                    }
                    item(key = "period") {
                        Column {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                PeriodSelector(
                                    selectedKey = if (showFollow) "" else periodKey,
                                    onSelect = {
                                        showFollow = false
                                        onPeriodChange(it)
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.width(8.dp))
                                FollowEntry(
                                    active = showFollow,
                                    count = followCount,
                                    onClick = {
                                        if (showFollow) {
                                            showFollow = false
                                        } else {
                                            query = ""
                                            submitted = ""
                                            showFollow = true
                                        }
                                    }
                                )
                            }
                            if (!showFollow) {
                                Text(
                                    text = buildString {
                                        append("冷启动榜 · 近 ${period.days} 天有推送 · 按总 Star 排序")
                                        if (category != null) append(" · #${category.topic}")
                                    },
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 20.dp, top = 6.dp, end = 16.dp)
                                )
                            }
                        }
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

                if (showFollow) {
                    item(key = "followheader") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "我的关注",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = MaterialTheme.colorScheme.onBackground
                                )
                                Text(
                                    if (followCount == 0) "还没有关注的项目" else "${followCount} 个项目 · 保存在本机",
                                    fontSize = 11.5.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                "返回榜单",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { showFollow = false }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                    if (follows.isEmpty()) {
                        item(key = "followempty") {
                            MessageState(
                                emoji = "🔖",
                                title = "还没有关注的项目",
                                message = "在榜单页长按项目卡片，或在项目详情页点击「关注」，就会出现在这里。\n关注只保存在本机，不需要登录 GitHub。"
                            )
                        }
                    } else {
                        items(follows, key = { "follow-${it.owner}-${it.name}" }) { repo ->
                            RepoCard(
                                repo = repo,
                                rank = null,
                                modifier = Modifier.padding(horizontal = 16.dp),
                                followed = true,
                                onToggleFollow = { toggleFollow(repo) },
                                onClick = { onOpenRepo(repo) }
                            )
                        }
                    }
                } else {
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

                        error != null -> item(key = "error") {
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
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(
                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface
            )
            .border(
                1.dp,
                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                RoundedCornerShape(10.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Text(
            text = label,
            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
        )
    }
}

@Composable
private fun PeriodSelector(selectedKey: String, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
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
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = p.label,
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun FollowEntry(active: Boolean, count: Int, onClick: () -> Unit) {
    val bg = if (active) FollowBlue else FollowBlue.copy(alpha = 0.10f)
    val tint = if (active) Color.White else FollowBlue
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .border(1.dp, FollowBlue.copy(alpha = if (active) 1f else 0.45f), RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Filled.Bookmark,
            contentDescription = "关注",
            tint = tint,
            modifier = Modifier.size(15.dp)
        )
        Spacer(Modifier.width(3.dp))
        Text("关注", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = tint)
        if (count > 0) {
            Spacer(Modifier.width(4.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (active) Color.White.copy(alpha = 0.28f) else FollowBlue)
                    .padding(horizontal = 4.dp, vertical = 1.dp)
            ) {
                Text(
                    count.toString(),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }
        }
    }
}
