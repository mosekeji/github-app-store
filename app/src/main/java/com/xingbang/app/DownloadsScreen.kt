package com.xingbang.app

import android.app.DownloadManager
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

@Composable
fun DownloadsScreen() {
    val context = LocalContext.current
    val tasks = DownloadStore.tasks
    var statuses by remember { mutableStateOf<Map<Long, DownloadStatus>>(emptyMap()) }

    LaunchedEffect(tasks.map { it.id }) {
        while (isActive) {
            try {
                val snapshot = tasks.toList()
                val ids = snapshot.map { it.id }
                val now = if (ids.isEmpty()) {
                    emptyMap()
                } else {
                    withContext(Dispatchers.IO) { DownloadStore.queryStatuses(context, ids) }
                }
                statuses = now
                // 下载成功的线路清掉失败计数；带摘要的任务完成后做 SHA-256 校验。
                for (t in snapshot) {
                    val st = now[t.id]
                    if (st?.state == DownloadManager.STATUS_SUCCESSFUL) {
                        NetworkConfig.reportMirrorSuccess(t.candidates.getOrNull(t.attempt) ?: t.url)
                        if (t.sha256 != null && t.verify == null) DownloadStore.requestVerify(context, t)
                    }
                }
                // 当前线路失败且还有备用线路：自动切到下一条重新入队
                var switched = false
                for (t in snapshot) {
                    val st = now[t.id]
                    if (st != null && st.state == DownloadManager.STATUS_FAILED && t.attempt + 1 < t.candidates.size) {
                        if (DownloadStore.failover(context, t)) switched = true
                    }
                }
                if (switched) {
                    delay(250)
                    continue
                }
                delay(600)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                // 状态查询或线路切换异常不应让整个下载页崩溃，稍后重试。
                delay(1500)
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 2.dp)
        ) {
            Text(
                "下载",
                fontSize = 22.sp,
                fontWeight = FontWeight.ExtraBold,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                "保存到 Download/星榜，可在系统文件管理器中查看",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (tasks.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                MessageState(
                    emoji = "📥",
                    title = "还没有下载任务",
                    message = "打开任意项目，点击「下载 Release」选择文件。文件会保存在系统「下载 / 星榜」目录。"
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item(key = "storage") {
                    val successful = tasks.filter { statuses[it.id]?.state == DownloadManager.STATUS_SUCCESSFUL }
                    val total = successful.sumOf { task -> task.size.coerceAtLeast(0L) }
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        shadowElevation = 1.dp
                    ) {
                        Row(Modifier.padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(MaterialTheme.colorScheme.secondaryContainer),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Filled.Folder,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "已完成 ${successful.size} 个文件",
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    if (total > 0) "约 ${formatSize(total)} · Download/星榜" else "Download/星榜",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
                itemsIndexed(tasks, key = { index, task -> "download-${task.id}-$index" }) { _, task ->
                    DownloadCard(
                        task = task,
                        status = statuses[task.id],
                        onCancel = {
                            DownloadStore.remove(context, task.id)
                            statuses = statuses - task.id
                        },
                        onOpen = {
                            if (!DownloadStore.open(context, task)) {
                                Toast.makeText(context, "没有可打开此文件的应用，请到文件管理器中查看", Toast.LENGTH_LONG).show()
                            }
                        },
                        onRetry = {
                            val id = DownloadStore.retry(context, task)
                            if (id == null) {
                                Toast.makeText(context, "无法重试：请检查下载加速地址或存储空间", Toast.LENGTH_LONG).show()
                            }
                            statuses = statuses - task.id
                        },
                        onRemove = {
                            DownloadStore.remove(context, task.id)
                            statuses = statuses - task.id
                        },
                        onRemoveRecord = {
                            DownloadStore.removeRecord(task.id)
                            statuses = statuses - task.id
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun DownloadCard(
    task: DownloadTask,
    status: DownloadStatus?,
    onCancel: () -> Unit,
    onOpen: () -> Unit,
    onRetry: () -> Unit,
    onRemove: () -> Unit,
    onRemoveRecord: () -> Unit
) {
    val shape = RoundedCornerShape(20.dp)
    val failed = status?.state == DownloadManager.STATUS_FAILED ||
        (status == null && System.currentTimeMillis() - task.createdAt > 15_000L)
    val badge = badgeOf(task.fileName)
    val (badgeBg, badgeFg) = when (badge) {
        "APK" -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        "ZIP" -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (failed) MaterialTheme.colorScheme.error.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outline
        ),
        shadowElevation = 1.dp
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(badgeBg),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = badge,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = badgeFg
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = task.fileName,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        lineHeight = 17.sp
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = "${task.owner}/${task.repo} · ${task.tag}",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = task.lineLabel,
                        fontSize = 10.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(Modifier.height(11.dp))

            val state = status?.state
            val active = state == DownloadManager.STATUS_PENDING || state == DownloadManager.STATUS_RUNNING
            when (state) {
                DownloadManager.STATUS_PENDING -> {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                    Spacer(Modifier.height(7.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "等待系统下载服务…",
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        SmallAction("取消", onCancel)
                    }
                }

                DownloadManager.STATUS_RUNNING -> {
                    val downloaded = status?.downloaded?.coerceAtLeast(0L) ?: 0L
                    val total = if ((status?.total ?: -1L) > 0) status?.total ?: task.size else task.size
                    val ratio = if (total > 0) (downloaded.toFloat() / total).coerceIn(0f, 1f) else 0f
                    if (total > 0) {
                        LinearProgressIndicator(
                            progress = { ratio },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                                .clip(RoundedCornerShape(4.dp)),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                                .clip(RoundedCornerShape(4.dp)),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    }
                    Spacer(Modifier.height(7.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (total > 0) {
                                "${formatSize(downloaded)} / ${formatSize(total)} · ${(ratio * 100).toInt()}%"
                            } else {
                                "已下载 ${formatSize(downloaded)}"
                            },
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        SmallAction("取消", onCancel)
                    }
                }

                DownloadManager.STATUS_PAUSED -> {
                    Text(
                        "已暂停：系统等待网络恢复，或下载被手动暂停。",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        SmallAction("取消", onCancel)
                        Spacer(Modifier.width(4.dp))
                        SmallAction("重试", onRetry)
                    }
                }

                DownloadManager.STATUS_SUCCESSFUL -> {
                    Text(
                        "已完成 · Download/${task.relPath}",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        lineHeight = 16.sp
                    )
                    if (task.sha256 != null) {
                        Spacer(Modifier.height(3.dp))
                        val verify = task.verify
                        Text(
                            when (verify) {
                                "ok" -> "SHA-256 校验通过"
                                "fail" -> "SHA-256 校验失败：文件可能损坏或被改动，建议重试"
                                "skip" -> "无法读取文件，未校验 SHA-256"
                                else -> "正在校验 SHA-256…"
                            },
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = when (verify) {
                                "fail" -> MaterialTheme.colorScheme.error
                                "ok" -> MaterialTheme.colorScheme.primary
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        if (task.verify == "fail") {
                            SmallAction("移除", onRemove)
                            Spacer(Modifier.width(4.dp))
                            SmallAction("重试", onRetry, primary = true)
                        } else {
                            SmallAction("移除记录", onRemoveRecord)
                            Spacer(Modifier.width(4.dp))
                            SmallAction("打开", onOpen, primary = true)
                        }
                    }
                }

                DownloadManager.STATUS_FAILED -> {
                    Text(
                        "下载失败：${DownloadStore.failureText(status?.reason ?: 0)}",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.error,
                        lineHeight = 16.sp
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        SmallAction("移除", onRemove)
                        Spacer(Modifier.width(4.dp))
                        SmallAction("重试", onRetry, primary = true)
                    }
                }

                else -> {
                    val orphan = status == null && System.currentTimeMillis() - task.createdAt > 15_000L
                    if (active) {
                        Text("下载中…", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else if (orphan) {
                        Text(
                            "下载记录已丢失（系统下载服务的数据被清理或重置），可点「重试」重新下载",
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.error,
                            lineHeight = 16.sp
                        )
                    } else {
                        Text(
                            "等待系统下载服务…",
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        if (orphan) {
                            SmallAction("移除", onRemove)
                            Spacer(Modifier.width(4.dp))
                            SmallAction("重试", onRetry, primary = true)
                        } else {
                            SmallAction("取消", onCancel)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SmallAction(label: String, onClick: () -> Unit, primary: Boolean = false) {
    TextButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 9.dp, vertical = 2.dp)
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (primary) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun badgeOf(fileName: String): String {
    val lower = fileName.lowercase()
    return when {
        lower.endsWith(".tar.gz") || lower.endsWith(".tgz") -> "TGZ"
        lower.endsWith(".tar.xz") -> "TXZ"
        lower.endsWith(".zip") -> "ZIP"
        else -> lower.substringAfterLast('.', "").take(4).uppercase().ifBlank { "FILE" }
    }
}
