package com.xingbang.app

data class Repo(
    val id: Long,
    val owner: String,
    val name: String,
    val fullName: String,
    val description: String?,
    val language: String?,
    val stars: Int,
    val forks: Int,
    val license: String?,
    val defaultBranch: String,
    val htmlUrl: String,
    val avatarUrl: String?,
    val pushedAt: String?,
    val createdAt: String?,
    val isPrivate: Boolean = false,
    val isFork: Boolean = false,
    val isArchived: Boolean = false,
    val homepage: String? = null,
    val updatedAt: String? = null
) {
    val initial: String get() = (owner.firstOrNull() ?: 'G').uppercaseChar().toString()
}

/**
 * 项目最近更新时间（毫秒）：优先 `pushedAt`（最近推送 / 发布版本），为空时回退 `updatedAt`。
 * 关注列表按该时间倒序排列，与卡片右下角「最近更新」展示的时间保持一致。
 */
fun Repo.updateTimeMillis(): Long? {
    val iso = pushedAt?.takeIf { it.isNotBlank() } ?: updatedAt?.takeIf { it.isNotBlank() } ?: return null
    return runCatching { java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli() }
        .recoverCatching { java.time.Instant.parse(iso).toEpochMilli() }
        .getOrNull()
}

data class GithubUser(
    val login: String,
    val name: String?,
    val avatarUrl: String?,
    val bio: String?,
    val htmlUrl: String,
    val publicRepos: Int,
    val privateRepos: Int?,
    val followers: Int,
    val following: Int
)

data class ReadmeDoc(
    val text: String,
    val fileName: String,
    val renderable: Boolean,
    val htmlUrl: String?
)

data class ReleaseAsset(
    val id: Long,
    val name: String,
    val size: Long,
    val downloadUrl: String,
    val digest: String?,
    val downloadCount: Int,
    val contentType: String?,
    val isSource: Boolean = false
)

data class ReleaseInfo(
    val tag: String,
    val name: String,
    val publishedAt: String?,
    val prerelease: Boolean,
    val assets: List<ReleaseAsset>,
    val sourceAssets: List<ReleaseAsset>,
    val notes: String = "",
    val isBranchFallback: Boolean = false
) {
    val allAssets: List<ReleaseAsset> get() = assets + sourceAssets
}

data class Category(
    val slug: String,
    val name: String,
    val topic: String,
    val emoji: String
)

data class PeriodOption(
    val key: String,
    val label: String,
    val days: Int,
    val minStars: Int,
    /** 榜首（Top1）卡片的称号备注，与榜单口径对应据实填写。 */
    val badge: String,
    /** true 时按「近 days 天新建」而非「近 days 天有推送」筛选（新秀榜）。 */
    val rookie: Boolean = false,
    /** true 时不加任何时间窗口，按全历史累计 Star 排行（历史总榜）。 */
    val allTime: Boolean = false,
    /** 新秀榜额外要求「近 activeDays 天有推送」，滤掉建完即停更的空壳项目；0 表示不限制。 */
    val activeDays: Int = 0
)

data class PendingDownload(
    val owner: String,
    val repo: String,
    val tag: String,
    val fileName: String,
    val size: Long,
    val url: String,
    /** Release 资产自带的 SHA-256（小写十六进制）；为空表示该文件没有摘要、不校验。 */
    val sha256: String? = null,
    /** true 时只直连该 URL，不经公共下载镜像（例如码云 Release 附件）。 */
    val directOnly: Boolean = false
)

object Catalog {
    // 排序是「累计总 Star」，时间窗口只做筛选。日 / 周 / 月三档规则完全一致
    // （同一 1000 Star 门槛 + `pushed:>=<近 N 天>`），只差窗口长度，不做任何体量分层
    // 之类的人为干预；因按累计总 Star 取头部，三档内容会自然重合，属据实结果。
    // 顺序即 UI 展示顺序，首项也是首次打开的默认档位。
    val periods = listOf(
        // 新秀榜：近 7 天（最近一周）新建、近 3 天仍有推送，按总 Star 排序；
        // 门槛放低让新项目进得来，活跃条件滤掉建完即停更的空壳项目。
        PeriodOption("rookie", "新秀榜", 7, 50, "新秀之星", rookie = true, activeDays = 3),
        PeriodOption("daily", "日榜", 1, 1000, "今日之星"),
        PeriodOption("weekly", "周榜", 7, 1000, "本周之星"),
        PeriodOption("monthly", "月榜", 30, 1000, "月度之星"),
        // 历史总榜：不带时间窗口，全历史累计 Star 排行，包含已停更的经典项目。
        PeriodOption("all", "总榜", 0, 10000, "星冠", allTime = true)
    )

    val categories = listOf(
        Category("ai", "AI · 大模型", "llm", "🤖"),
        Category("frontend", "前端开发", "frontend", "🎨"),
        Category("backend", "后端与架构", "backend", "🧱"),
        Category("mobile", "移动开发", "android", "📱"),
        Category("devops", "DevOps / 云原生", "devops", "☁️"),
        Category("data", "数据与数据库", "database", "🗄️"),
        Category("security", "安全与逆向", "security", "🔐"),
        Category("tools", "工具与效率", "cli", "🛠️"),
        Category("games", "游戏开发", "game-development", "🎮"),
        Category("media", "音视频", "video", "🎬"),
        Category("hardware", "开源硬件", "arduino", "🔌"),
        Category("design", "设计创意", "design", "✨"),
        Category("blockchain", "区块链", "blockchain", "⛓️"),
        Category("learning", "学习资源", "awesome-list", "📚"),
        Category("systems", "系统编程", "operating-system", "⚙️"),
        Category("embedded", "嵌入式", "embedded", "🧩"),
        Category("robotics", "机器人", "robotics", "🦾"),
        Category("docs", "文档与笔记", "documentation", "📝")
    )

    fun categoryBySlug(slug: String): Category? = categories.firstOrNull { it.slug == slug }
    fun periodByKey(key: String): PeriodOption = periods.firstOrNull { it.key == key } ?: periods.first()
}
