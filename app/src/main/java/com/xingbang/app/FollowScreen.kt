package com.xingbang.app

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 底部「关注」Tab：直接展示本机关注的项目，按最近更新时间（pushedAt）倒序，
 * 最新发布更新的排在最前；卡片右下角显示最近更新时间。
 * 进入页面时静默刷新一次（10 分钟节流），右上角「刷新」可手动强制刷新；
 * 刷新失败保留本地快照，离线也能正常查看。长按卡片可取消关注；右上角可导出 / 导入备份。
 */
@Composable
fun FollowScreen(onOpenRepo: (Repo) -> Unit) {
    val context = LocalContext.current
    val follows = FollowStore.items
    val scope = rememberCoroutineScope()
    val refreshing by FollowRefresher.refreshing

    // 进入关注页自动刷新一次：拉取最新 pushedAt 后重新排序；不阻塞页面，失败保留旧快照。
    LaunchedEffect(follows.isNotEmpty()) {
        if (follows.isNotEmpty()) FollowRefresher.refresh(force = false)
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

    fun importMessage(result: FollowStore.ImportResult): String {
        if (!result.parsed) return "导入失败：不是有效的关注备份文件"
        if (result.added == 0 && result.duplicate == 0 && result.invalid == 0 && result.overLimit == 0) {
            return "备份文件中没有关注项目"
        }
        return buildString {
            append("已导入 ${result.added} 个关注")
            if (result.duplicate > 0) append("，跳过 ${result.duplicate} 个已存在")
            if (result.invalid > 0) append("，忽略 ${result.invalid} 条无效记录")
            if (result.overLimit > 0) append("，${result.overLimit} 个超出上限未导入")
        }
    }

    // 导出：系统文件选择器创建 JSON 文件，不需要存储权限。
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val ok = runCatching {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(FollowStore.exportJson().toByteArray(Charsets.UTF_8))
            } ?: error("无法写入文件")
        }.isSuccess
        Toast.makeText(
            context,
            if (ok) "已导出 ${follows.size} 个关注" else "导出失败：无法写入所选位置",
            Toast.LENGTH_SHORT
        ).show()
    }

    // 导入：读取所选 JSON，与现有列表去重合并。
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val raw = runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        }.getOrNull()
        if (raw == null) {
            Toast.makeText(context, "导入失败：无法读取所选文件", Toast.LENGTH_LONG).show()
            return@rememberLauncherForActivityResult
        }
        val result = FollowStore.importJson(raw)
        Toast.makeText(context, importMessage(result), Toast.LENGTH_LONG).show()
    }

    fun defaultExportName(): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        return "GitHub星榜-关注-$stamp.json"
    }

    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 10.dp, top = 10.dp, bottom = 8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "关注",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                if (follows.isNotEmpty()) {
                    Spacer(Modifier.width(7.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(FollowBlue.copy(alpha = 0.12f))
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                    ) {
                        Text(
                            follows.size.toString(),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = FollowBlue
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = { importLauncher.launch(arrayOf("*/*")) },
                    contentPadding = PaddingValues(horizontal = 9.dp, vertical = 2.dp)
                ) {
                    Text(
                        "导入",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = FollowBlue
                    )
                }
                TextButton(
                    onClick = { exportLauncher.launch(defaultExportName()) },
                    enabled = follows.isNotEmpty(),
                    contentPadding = PaddingValues(horizontal = 9.dp, vertical = 2.dp)
                ) {
                    Text(
                        "导出",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (follows.isEmpty()) {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                        } else {
                            FollowBlue
                        }
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (follows.isEmpty()) {
                        "保存在本机 · 不需要登录 GitHub · 可导入备份"
                    } else {
                        "按最近更新时间排序 · 长按可取消关注 · 支持导入导出"
                    },
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                if (follows.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = !refreshing) {
                                scope.launch {
                                    val result = FollowRefresher.refresh(force = true)
                                    val message = when {
                                        result.updated > 0 -> buildString {
                                            append("已刷新 ${result.updated} 个关注，按最近更新排序")
                                            if (result.rateLimited || result.quotaSkipped > 0) {
                                                append("（接口额度不足，其余保持原记录）")
                                            }
                                        }
                                        result.rateLimited || (result.quotaSkipped > 0 && result.failed == 0) ->
                                            "接口额度不足，稍后再试；可在「我的」登录账号或填写 Token 提高额度"
                                        else -> "刷新失败，已保留本地记录"
                                    }
                                    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                                }
                            }
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (refreshing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(11.dp),
                                strokeWidth = 1.5.dp,
                                color = FollowBlue
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = "刷新关注",
                                tint = FollowBlue,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                        Spacer(Modifier.width(3.dp))
                        Text(
                            text = if (refreshing) "更新中" else "刷新",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = FollowBlue
                        )
                    }
                }
            }
        }

        if (follows.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 32.dp, end = 32.dp, bottom = 64.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(FollowBlue.copy(alpha = 0.10f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.Bookmark,
                        contentDescription = null,
                        tint = FollowBlue,
                        modifier = Modifier.size(26.dp)
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    "还没有关注的项目",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(5.dp))
                Text(
                    "在榜单页长按项目卡片，或在项目详情页点击「关注」，就会出现在这里。",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(14.dp))
                OutlinedButton(
                    onClick = { importLauncher.launch(arrayOf("*/*")) },
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)
                ) {
                    Text(
                        "导入关注备份",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = FollowBlue
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    "关注只保存在本机，可导出 JSON 备份换机恢复",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                    textAlign = TextAlign.Center
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(follows, key = { "follow-${it.owner}-${it.name}" }) { repo ->
                    RepoCard(
                        repo = repo,
                        rank = null,
                        followed = true,
                        showFollowBadge = false,
                        showUpdateTime = true,
                        onToggleFollow = { toggleFollow(repo) },
                        onClick = { onOpenRepo(repo) }
                    )
                }
            }
        }
    }
}
