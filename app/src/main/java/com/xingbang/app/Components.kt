package com.xingbang.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
        val r = withContext(Dispatchers.IO) { Translator.translate(trimmed) }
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
    val palette = listOf(
        Color(0xFF0B7A3B), Color(0xFF2563EB), Color(0xFF7C3AED), Color(0xFF0BA5EC),
        Color(0xFFD97706), Color(0xFFDB2777), Color(0xFF0F766E), Color(0xFF4F46E5)
    )
    val bg = palette[Math.floorMod(owner.hashCode(), palette.size)]
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.3f))
            .background(bg),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = (owner.firstOrNull() ?: 'G').uppercaseChar().toString(),
            color = Color.White,
            fontWeight = FontWeight.ExtraBold,
            fontSize = (size.value * 0.42f).sp
        )
    }
}

@Composable
fun RepoMetaRow(repo: Repo) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (!repo.language.isNullOrBlank()) {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(languageColor(repo.language))
            )
            Spacer(Modifier.width(4.dp))
            Text(repo.language, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(10.dp))
        }
        Text(
            "★ ${formatCount(repo.stars)}",
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color(0xFFD97706)
        )
        Spacer(Modifier.width(10.dp))
        Text(
            "Fork ${formatCount(repo.forks)}",
            fontSize = 11.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
fun RepoCard(repo: Repo, rank: Int?, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.75f)),
        shadowElevation = 1.dp
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 12.dp), verticalAlignment = Alignment.Top) {
            if (rank != null) {
                Box(Modifier.width(24.dp).padding(top = 3.dp), contentAlignment = Alignment.TopCenter) {
                    Text(
                        text = rank.toString(),
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = if (rank <= 3) 17.sp else 13.sp,
                        color = if (rank <= 3) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            OwnerAvatar(repo.owner, 40.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = repo.fullName,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (!repo.description.isNullOrBlank()) {
                    Spacer(Modifier.height(3.dp))
                    val desc = rememberAutoTranslated(
                        text = repo.description,
                        enabled = SettingsStore.translateEnabled && SettingsStore.translateListDesc,
                        maxChars = 300
                    )
                    Text(
                        text = desc ?: repo.description,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(7.dp))
                RepoMetaRow(repo)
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
