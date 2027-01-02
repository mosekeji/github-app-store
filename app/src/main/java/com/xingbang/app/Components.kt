package com.xingbang.app

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * 自动把非中文文本显示为中文（项目描述等短文本）。
 * 先显示原文，译文到达后替换；失败或无开关时保持原文。命中缓存时同步返回，不闪烁。
 */
@Composable
fun rememberAutoTranslated(
    text: String?,
    enabled: Boolean,
    maxChars: Int = 400
): String? {
    if (text.isNullOrBlank() || !enabled) return text
    val trimmed = remember(text) { text.trim() }
    if (LangDetect.isChinese(trimmed) || trimmed.length > maxChars) return text
    var out by remember(trimmed, enabled) { mutableStateOf<String?>(TranslationCache.peek(trimmed)) }
    LaunchedEffect(trimmed, enabled) {
        if (out != null) return@LaunchedEffect
        val r = withContext(Dispatchers.IO) { Translator.translateForList(trimmed) }
        if (!r.isNullOrBlank()) out = r
    }
    return out ?: text
}

fun formatCount(value: Int): String =
    if (value >= 10_000) String.format(Locale.US, "%.1f 万", value / 10_000.0) else value.toString()

fun formatSize(bytes: Long): String {
    if (bytes <= 0) return "未知大小"
    val kb = 1024.0
    return when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / kb)
        bytes < 1024 * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (kb * kb))
        else -> String.format(Locale.US, "%.2f GB", bytes / (kb * kb * kb))
    }
}

fun formatDate(iso: String?): String {
    if (iso.isNullOrBlank()) return ""
    val m = Regex("(\\d{4}-\\d{2}-\\d{2})").find(iso)
    return m?.groupValues?.get(1) ?: iso.take(10)
}

/** 关注列表的「最近更新」：刚刚 / N 分钟前 / N 小时前 / N 天前 / 超过 30 天显示日期。 */
fun formatRepoUpdate(iso: String?): String? {
    if (iso.isNullOrBlank()) return null
    val millis = runCatching {
        java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli()
    }.getOrElse {
        runCatching { java.time.Instant.parse(iso).toEpochMilli() }.getOrNull()
    } ?: return null
    val diff = System.currentTimeMillis() - millis
    if (diff < 60_000L) return "刚刚"
    val minutes = diff / 60_000L
    if (minutes < 60L) return "${minutes} 分钟前"
    val hours = minutes / 60L
    if (hours < 24L) return "${hours} 小时前"
    val days = hours / 24L
    if (days <= 30L) return "${days} 天前"
    val cal = java.util.Calendar.getInstance()
    cal.timeInMillis = millis
    val now = java.util.Calendar.getInstance()
    return if (cal.get(java.util.Calendar.YEAR) == now.get(java.util.Calendar.YEAR)) {
        String.format(Locale.US, "%02d-%02d", cal.get(java.util.Calendar.MONTH) + 1, cal.get(java.util.Calendar.DAY_OF_MONTH))
    } else {
        String.format(Locale.US, "%04d-%02d-%02d", cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH) + 1, cal.get(java.util.Calendar.DAY_OF_MONTH))
    }
}

fun languageColor(language: String?): Color = when (language?.lowercase()) {
    "kotlin" -> Color(0xFFA97BFF)
    "typescript" -> Color(0xFF3178C6)
    "javascript" -> Color(0xFFF1E05A)
    "python" -> Color(0xFF3572A5)
    "go" -> Color(0xFF00ADD8)
    "rust" -> Color(0xFFDEA584)
    "java" -> Color(0xFFB07219)
    "c++", "cpp" -> Color(0xFFF34B7D)
    "c" -> Color(0xFF555555)
    "c#" -> Color(0xFF178600)
    "shell", "bash" -> Color(0xFF89E051)
    "dart" -> Color(0xFF00B4AB)
    "swift" -> Color(0xFFF05138)
    "php" -> Color(0xFF4F5D95)
    "ruby" -> Color(0xFF701516)
    "html" -> Color(0xFFE34C26)
    "css" -> Color(0xFF563D7C)
    "vue" -> Color(0xFF41B883)
    "svelte" -> Color(0xFFFF3E00)
    "zig" -> Color(0xFFEC915C)
    else -> Color(0xFF94A3B8)
}

@Composable
fun OwnerAvatar(owner: String, size: Dp = 40.dp) {
    UserAvatar(avatarUrl = null, login = owner, size = size)
}

@Composable
fun RepoMetaRow(repo: Repo, showForks: Boolean = true) {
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
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
            Spacer(Modifier.width(10.dp))
        }
        Text(
            "★ ${formatCount(repo.stars)}",
            fontSize = 11.sp,
            fontWeight = FontWeight.ExtraBold,
            color = XStar,
            maxLines = 1
        )
        if (showForks) {
            Spacer(Modifier.width(10.dp))
            Text(
                "Fork ${formatCount(repo.forks)}",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

/**
 * 统一的圆角卡片容器（安全底色方案）。
 *
 * 背景只用一次 `drawRoundRect` 在圆角路径内画**不透明**颜色，不创建任何 elevation / RenderEffect
 * 离屏图层，也不靠半透明色叠加。原因：Android 上 `Modifier.shadow` 的 elevation 层会被按
 * **矩形 bounds** 合成，圆角卡片叠半透明渐变时，圆角裁剪在部分 GPU 驱动上失效，出现比卡片小一圈的
 * 直角色块（0.12 玻璃版 `Modifier.blur` 的白色矩形块是同一类问题）。改为单层圆角自绘后从根上消失。
 *
 * - [accent] 为 true 时底色从左上角的 [cardAccentTop] 渐变到右下角的 surface，描边同色系加深一档；
 * - 为 false 时是纯 surface 底色 + 普通 outline 描边；
 * - [innerModifier] 在裁剪与描边之后应用，用于 `clickable`（保证水波纹也被圆角裁掉）。
 */
@Composable
fun TintedCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 20.dp,
    accent: Boolean = false,
    borderWidth: Dp = 1.dp,
    borderColor: Color = if (accent) cardAccentLine() else MaterialTheme.colorScheme.outline,
    innerModifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val shape = RoundedCornerShape(cornerRadius)
    val surface = MaterialTheme.colorScheme.surface
    val topColor = if (accent) cardAccentTop() else surface
    Box(
        modifier = modifier
            .clip(shape)
            .drawBehind {
                val radius = CornerRadius(cornerRadius.toPx())
                if (accent) {
                    drawRoundRect(
                        brush = Brush.linearGradient(
                            colors = listOf(topColor, surface),
                            start = Offset.Zero,
                            end = Offset(size.width, size.height)
                        ),
                        cornerRadius = radius
                    )
                } else {
                    drawRoundRect(color = surface, cornerRadius = radius)
                }
            }
            .border(borderWidth, borderColor, shape)
            .then(innerModifier),
        content = content
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RepoCard(
    repo: Repo,
    rank: Int?,
    modifier: Modifier = Modifier,
    /** 榜首称号备注，由当前榜单档位据实传入（如 今日之星 / 星冠）。 */
    topBadge: String = "今日之星",
    followed: Boolean = false,
    showFollowBadge: Boolean = true,
    showUpdateTime: Boolean = false,
    onToggleFollow: (() -> Unit)? = null,
    onClick: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current

    val isTop1 = rank == 1
    Box(modifier = modifier) {
        // 卡片底色统一走 TintedCard：自绘不透明圆角背景，不使用 elevation 阴影与半透明叠色。
        TintedCard(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 20.dp,
            accent = isTop1,
            innerModifier = Modifier.combinedClickable(
                onClick = onClick,
                onLongClick = {
                    if (onToggleFollow != null) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        menuOpen = true
                    }
                }
            )
        ) {
            Row(Modifier.padding(horizontal = 11.dp, vertical = 10.dp), verticalAlignment = Alignment.Top) {
                if (rank != null) {
                    val (badgeBg, badgeInk) = rankColors(rank)
                    Box(Modifier.width(25.dp).padding(top = 1.dp), contentAlignment = Alignment.TopCenter) {
                        if (rank <= 3) {
                            Box(
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(badgeBg),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = rank.toString(),
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 12.sp,
                                    color = badgeInk
                                )
                            }
                        } else {
                            Text(
                                text = rank.toString(),
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 12.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 3.dp)
                            )
                        }
                    }
                }
                ProjectAvatar(repo, 40.dp)
                Spacer(Modifier.width(9.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (repo.fullName.contains('/')) {
                            Text(
                                text = repo.fullName.substringBefore('/'),
                                fontWeight = FontWeight.Normal,
                                fontSize = 11.5.sp,
                                maxLines = 1,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            text = if (repo.fullName.contains('/')) "/" + repo.fullName.substringAfter('/') else repo.fullName,
                            modifier = Modifier.weight(1f, fill = false),
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (isTop1) {
                            Spacer(Modifier.width(5.dp))
                            PillTag(
                                text = topBadge,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                background = MaterialTheme.colorScheme.primaryContainer
                            )
                        }
                        if (followed && showFollowBadge) {
                            Spacer(Modifier.width(5.dp))
                            Box(
                                modifier = Modifier
                                    .size(18.dp)
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(FollowBlue.copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Bookmark,
                                    contentDescription = "已关注",
                                    tint = FollowBlue,
                                    modifier = Modifier.size(12.dp)
                                )
                            }
                        }
                    }
                    if (!repo.description.isNullOrBlank()) {
                        Spacer(Modifier.height(3.dp))
                        val desc = rememberAutoTranslated(
                            text = repo.description,
                            enabled = SettingsStore.translateEnabled && SettingsStore.translateListDesc,
                            maxChars = 300
                        )
                        Text(
                            text = desc ?: repo.description,
                            fontSize = 11.5.sp,
                            lineHeight = 16.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.height(5.dp))
                    RepoMetaRow(repo)
                    if (showUpdateTime) {
                        val updated = formatRepoUpdate(repo.pushedAt ?: repo.updatedAt)
                        if (updated != null) {
                            Spacer(Modifier.height(6.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Schedule,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(12.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = "最近更新 $updated",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }

        if (onToggleFollow != null) {
            DropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
                containerColor = MaterialTheme.colorScheme.surface
            ) {
                DropdownMenuItem(
                    text = {
                        Text(
                            text = if (followed) "取消关注" else "关注项目",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = FollowBlue
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = if (followed) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder,
                            contentDescription = null,
                            tint = FollowBlue,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    onClick = {
                        menuOpen = false
                        onToggleFollow()
                    }
                )
            }
        }
    }
}

@Composable
fun MessageState(
    emoji: String,
    title: String,
    message: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 28.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(emoji, fontSize = 34.sp)
        Spacer(Modifier.height(10.dp))
        Text(
            text = title,
            fontWeight = FontWeight.Bold,
            fontSize = 15.sp,
            color = MaterialTheme.colorScheme.onSurface
        )
        if (!message.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = message,
                fontSize = 12.5.sp,
                lineHeight = 19.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onAction) { Text(actionLabel) }
        }
    }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier.padding(start = 4.dp, top = 18.dp, bottom = 8.dp),
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
fun PillTag(text: String, color: Color, background: Color, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(background)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        color = color,
        fontSize = 10.5.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1
    )
}
