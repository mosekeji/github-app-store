package com.xingbang.app

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * 设计令牌（v0.12.1 改版）：
 * 绿色只给主操作 / 选中 / 成功；关注蓝只给关注；Star 琥珀只给 Star；前三名金银铜。
 * 所有强调色都随深浅主题切换，不再在页面里写死浅色值。
 */
private val LightColors = lightColorScheme(
    primary = Color(0xFF12A150),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE8F7EE),
    onPrimaryContainer = Color(0xFF0B6B36),
    secondary = Color(0xFF2563EB),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFEBF1FF),
    onSecondaryContainer = Color(0xFF1D4ED8),
    tertiary = Color(0xFF0BA5EC),
    onTertiary = Color.White,
    background = Color(0xFFF4F6FA),
    onBackground = Color(0xFF0B1220),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0B1220),
    surfaceVariant = Color(0xFFF7F9FC),
    onSurfaceVariant = Color(0xFF667085),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFFFFFFF),
    outline = Color(0xFFE7EBF2),
    outlineVariant = Color(0xFFEEF2F7),
    error = Color(0xFFD92D20),
    onError = Color.White,
    errorContainer = Color(0xFFFEF0EF),
    onErrorContainer = Color(0xFF912018)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF4ADE80),
    onPrimary = Color(0xFF042713),
    primaryContainer = Color(0xFF113324),
    onPrimaryContainer = Color(0xFFB9F5CE),
    secondary = Color(0xFF7AB6FF),
    onSecondary = Color(0xFF06182E),
    secondaryContainer = Color(0xFF152A46),
    onSecondaryContainer = Color(0xFFBBD9FF),
    tertiary = Color(0xFF67E3F9),
    onTertiary = Color(0xFF04202A),
    background = Color(0xFF0A101C),
    onBackground = Color(0xFFE8EEF8),
    surface = Color(0xFF111A2B),
    onSurface = Color(0xFFE8EEF8),
    surfaceVariant = Color(0xFF162134),
    onSurfaceVariant = Color(0xFF93A3B8),
    surfaceContainer = Color(0xFF111A2B),
    surfaceContainerHigh = Color(0xFF162134),
    outline = Color(0xFF1E2B40),
    outlineVariant = Color(0xFF162134),
    error = Color(0xFFF97066),
    onError = Color(0xFF2A0603),
    errorContainer = Color(0xFF3A1714),
    onErrorContainer = Color(0xFFFFD5D0)
)

/** 当前是否深色主题，供语义强调色判断。 */
val LocalXDark = staticCompositionLocalOf { false }

/** 关注蓝：只用于关注相关元素（底部关注 Tab、关注按钮、书签角标）。 */
val FollowBlue: Color
    @Composable @ReadOnlyComposable
    get() = MaterialTheme.colorScheme.secondary

/** Star 琥珀：只用于 Star 数量与已 Star 按钮。 */
val XStar: Color
    @Composable @ReadOnlyComposable
    get() = if (LocalXDark.current) Color(0xFFFBBF24) else Color(0xFFD97706)

/** Star 浅底，用于已 Star 按钮背景。 */
val XStarSoft: Color
    @Composable @ReadOnlyComposable
    get() = if (LocalXDark.current) Color(0xFF33260E) else Color(0xFFFEF3E2)

/** Star 琥珀上的文字色。 */
val XStarInk: Color
    @Composable @ReadOnlyComposable
    get() = if (LocalXDark.current) Color(0xFFFCD34D) else Color(0xFF92400E)

@Composable
@ReadOnlyComposable
fun rankColors(rank: Int): Pair<Color, Color> = when (rank) {
    1 -> if (LocalXDark.current) Color(0xFF3A2A10) to Color(0xFFFCD34D) else Color(0xFFFEF3C7) to Color(0xFFB45309)
    2 -> if (LocalXDark.current) Color(0xFF1E293B) to Color(0xFFCBD5E1) else Color(0xFFEEF2F6) to Color(0xFF475467)
    3 -> if (LocalXDark.current) Color(0xFF3A2114) to Color(0xFFFDBA74) else Color(0xFFFDE8DC) to Color(0xFF9A3412)
    else -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
}

/**
 * 不透明混色：把 [tint] 按 [ratio] 与 [base] 在 sRGB 空间逐通道插值，返回 alpha=1 的实色。
 *
 * 卡片底色一律用这个函数"预混"出不透明色，而不是 `color.copy(alpha = ...)` 叠在底层色上。
 * 原因：半透明画刷 + elevation 阴影 / RenderEffect 等需要离屏合成的效果叠加时，Android 会按
 * 矩形 bounds 建图层，圆角裁剪可能失效，出现直角色块（历史问题：榜单 Top1 卡片、详情页 hero、
 * 我的资料卡都踩过）。预混成实色后，颜色只落在一层圆角路径里，与合成层无关，深浅主题也不会
 * 因为叠加顺序不同而偏色。
 */
fun mixOpaque(base: Color, tint: Color, ratio: Float): Color {
    val t = ratio.coerceIn(0f, 1f)
    return Color(
        red = base.red + (tint.red - base.red) * t,
        green = base.green + (tint.green - base.green) * t,
        blue = base.blue + (tint.blue - base.blue) * t,
        alpha = 1f
    )
}

/** 卡片强调底色强度：浅色主题 10%，深色主题 16%（深色底上需要更高的明度差才看得出来）。 */
@Composable
@ReadOnlyComposable
fun cardAccentStrength(): Float = if (LocalXDark.current) 0.16f else 0.10f

/**
 * 卡片强调渐变的起点色（不透明）：surface 与主色预混，向右下角过渡回 surface。
 * 榜单 Top1 卡片、详情页顶部概况卡共用这一套色阶。
 */
@Composable
@ReadOnlyComposable
fun cardAccentTop(): Color =
    mixOpaque(MaterialTheme.colorScheme.surface, MaterialTheme.colorScheme.primary, cardAccentStrength())

/** 卡片强调描边色（不透明）：同一主色再深一档，和淡色底拉开一档层次，替代原来的 1dp 阴影。 */
@Composable
@ReadOnlyComposable
fun cardAccentLine(): Color =
    mixOpaque(MaterialTheme.colorScheme.surface, MaterialTheme.colorScheme.primary, cardAccentStrength() * 2.8f)

@Composable
fun XingbangTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalXDark provides darkTheme) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkColors else LightColors,
            content = content
        )
    }
}
