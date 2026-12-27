package com.olbyine.music.data

/** 首页大类里的一个实际标签页。id 与软件里对应标签枚举的 name 一致，label 与界面显示文案一致。 */
data class StartTabSpec(
    val id: String,
    val label: String,
    val requiresLogin: Boolean = false,
)

data class StartCategorySpec(
    val id: String,
    val label: String,
    val defaultTab: String,
    val tabs: List<StartTabSpec>,
)

data class StartTarget(val category: String, val tab: String)

data class StartTabResolution(
    val tab: String,
    val usedDefault: Boolean,
    val message: String?,
)

/** 冷启动启动选择的一次性消费状态：首次启动消费一次；同进程的重建/后台恢复不再消费。 */
class StartupConsumption(private val target: StartTarget) {
    private var consumed = false

    @Synchronized
    fun consume(): StartTarget? {
        if (consumed) return null
        consumed = true
        return target
    }
}

/**
 * 启动首页「大类 → 标签页」纯 Kotlin 目录与迁移/兜底逻辑。
 * 标签页清单以代码里实际存在的标签枚举和界面显示名称为准，不编造不存在的页面。
 */
object StartPageCatalog {
    const val LIBRARY = "library"
    const val NETEASE = "netease"
    const val KUWO = "kuwo"
    const val SOUNDCLOUD = "soundcloud"
    const val NAVIDROME = "navidrome"

    @JvmField
    val CATEGORIES: List<StartCategorySpec> = listOf(
        StartCategorySpec(
            id = LIBRARY,
            label = "音乐库",
            defaultTab = "ALL",
            tabs = listOf(
                StartTabSpec("ALL", "全部歌曲"),
                StartTabSpec("FAVORITES", "收藏"),
                StartTabSpec("ALBUMS", "专辑"),
                StartTabSpec("COMPOSERS", "作曲人"),
                StartTabSpec("FOLDERS", "文件夹"),
                StartTabSpec("PLAYLISTS", "歌单"),
            ),
        ),
        StartCategorySpec(
            id = NETEASE,
            label = "网易云音乐",
            defaultTab = "MINE",
            tabs = listOf(
                StartTabSpec("MINE", "我的"),
                StartTabSpec("EVENTS", "动态", requiresLogin = true),
                StartTabSpec("RECENT", "最近", requiresLogin = true),
                StartTabSpec("DISCOVER", "发现"),
                StartTabSpec("CHARTS", "排行榜"),
                StartTabSpec("SEARCH", "搜索"),
                StartTabSpec("MESSAGES", "消息", requiresLogin = true),
            ),
        ),
        StartCategorySpec(
            id = KUWO,
            label = "洛雪音乐",
            defaultTab = "MINE",
            tabs = listOf(
                StartTabSpec("MINE", "我的歌单"),
                StartTabSpec("DISCOVER", "推荐歌单"),
                StartTabSpec("CHARTS", "排行榜"),
                StartTabSpec("SEARCH", "搜索"),
            ),
        ),
        StartCategorySpec(
            id = SOUNDCLOUD,
            label = "SoundCloud",
            defaultTab = "DISCOVER",
            tabs = listOf(
                StartTabSpec("DISCOVER", "发现"),
                StartTabSpec("FEED", "动态", requiresLogin = true),
                StartTabSpec("SEARCH", "搜索"),
                StartTabSpec("INBOX", "消息", requiresLogin = true),
                StartTabSpec("MINE", "我的", requiresLogin = true),
            ),
        ),
        StartCategorySpec(
            id = NAVIDROME,
            label = "Navidrome",
            defaultTab = "ALBUMS",
            tabs = listOf(
                StartTabSpec("ALBUMS", "专辑"),
                StartTabSpec("ARTISTS", "艺人"),
                StartTabSpec("PLAYLISTS", "歌单"),
                StartTabSpec("STARRED", "收藏"),
                StartTabSpec("SEARCH", "搜索"),
            ),
        ),
    )

    private val STREAMING_IDS = setOf(NETEASE, KUWO, SOUNDCLOUD, NAVIDROME)

    @JvmStatic
    fun categoryOf(id: String?): StartCategorySpec? = CATEGORIES.firstOrNull { it.id == id }

    @JvmStatic
    fun tabOf(category: String?, tab: String?): StartTabSpec? =
        categoryOf(category)?.tabs?.firstOrNull { it.id == tab }

    @JvmStatic
    fun defaultTab(category: String?): String = categoryOf(category)?.defaultTab ?: "ALL"

    @JvmStatic
    fun categoryLabel(category: String?): String = categoryOf(category)?.label ?: categoryOf(LIBRARY)!!.label

    @JvmStatic
    fun tabLabel(category: String?, tab: String?): String {
        val spec = categoryOf(category) ?: return tab.orEmpty()
        return spec.tabs.firstOrNull { it.id == tab }?.label ?: tab.orEmpty()
    }

    @JvmStatic
    fun isValidTab(category: String?, tab: String?): Boolean = tabOf(category, tab) != null

    @JvmStatic
    fun summary(category: String?, tab: String?): String {
        val spec = categoryOf(category) ?: categoryOf(LIBRARY)!!
        val tabId = spec.tabs.firstOrNull { it.id == tab }?.id ?: spec.defaultTab
        return "${spec.label} › ${tabLabel(spec.id, tabId)}"
    }

    /** 新设置（已保存的大类 + 标签页）解析；缺失或损坏时回退该大类默认标签页，再兜底音乐库。 */
    @JvmStatic
    fun resolve(category: String?, tab: String?): StartTarget {
        val spec = categoryOf(category) ?: return StartTarget(LIBRARY, defaultTab(LIBRARY))
        val tabId = spec.tabs.firstOrNull { it.id == tab }?.id ?: spec.defaultTab
        return StartTarget(spec.id, tabId)
    }

    /**
     * 旧版设置迁移：
     * - startPage=library：大类迁移到音乐库；旧版已明确保存的「默认分类」如果是有效标签页则保留为标签页，否则映射到默认「全部歌曲」；
     * - startPage=streaming：按旧版 startStreamingProvider 映射到对应大类，并落到该大类默认标签页；
     * - 其它/缺失值兜底音乐库「全部歌曲」。
     */
    @JvmStatic
    fun migrateLegacy(startPage: String?, startLibrarySection: String?, startStreamingProvider: String?): StartTarget {
        return when (startPage) {
            "streaming" -> {
                val category = startStreamingProvider?.takeIf { it in STREAMING_IDS } ?: NETEASE
                StartTarget(category, defaultTab(category))
            }
            "library" -> {
                val tab = startLibrarySection?.takeIf { isValidTab(LIBRARY, it) } ?: defaultTab(LIBRARY)
                StartTarget(LIBRARY, tab)
            }
            else -> StartTarget(LIBRARY, defaultTab(LIBRARY))
        }
    }

    /** 读取设置时使用：优先新键；新键为空时从旧版三个键平滑迁移；新键损坏时回退默认。 */
    @JvmStatic
    fun decodeStored(
        storedCategory: String?,
        storedTab: String?,
        legacyPage: String?,
        legacyLibrarySection: String?,
        legacyStreamingProvider: String?,
    ): StartTarget {
        if (!storedCategory.isNullOrBlank()) {
            return if (categoryOf(storedCategory) != null) {
                resolve(storedCategory, storedTab)
            } else {
                StartTarget(LIBRARY, defaultTab(LIBRARY))
            }
        }
        return migrateLegacy(legacyPage, legacyLibrarySection, legacyStreamingProvider)
    }

    /** 大类内是否适用启动参数；不适用（未登录 / 被隐藏 / 音源未导入 / 未配置服务器）时返回默认页与提示。 */
    @JvmStatic
    @JvmOverloads
    fun resolveAvailable(
        category: String,
        requestedTab: String?,
        signedIn: Boolean = false,
        hiddenTabs: Set<String> = emptySet(),
        lxSourceAvailable: Boolean = true,
        serverConfigured: Boolean = true,
    ): StartTabResolution {
        val spec = categoryOf(category) ?: return StartTabResolution(defaultTab(LIBRARY), true, "所选大类不可用，已回到「音乐库 › 全部歌曲」")
        val defaultId = spec.defaultTab
        val defaultLabel = tabLabel(spec.id, defaultId)
        val requested = spec.tabs.firstOrNull { it.id == requestedTab }
            ?: return StartTabResolution(defaultId, true, "所选标签页不可用，已回到「${spec.label} › $defaultLabel」")

        if (requested.id in hiddenTabs) {
            return StartTabResolution(
                defaultId,
                true,
                "所选标签页「${requested.label}」已隐藏，已回到「$defaultLabel」",
            )
        }
        if (requested.requiresLogin && !signedIn) {
            val provider = when (spec.id) {
                NETEASE -> "网易云音乐"
                SOUNDCLOUD -> "SoundCloud"
                else -> spec.label
            }
            return StartTabResolution(defaultId, true, "尚未登录$provider，已回到「$defaultLabel」")
        }
        if (spec.id == KUWO && !lxSourceAvailable && requested.id != defaultId) {
            return StartTabResolution(defaultId, true, "尚未导入洛雪音源，已回到「$defaultLabel」")
        }
        if (spec.id == NAVIDROME && !serverConfigured && requested.id != defaultId) {
            return StartTabResolution(defaultId, true, "尚未配置 Navidrome 服务器，已回到「$defaultLabel」")
        }
        return StartTabResolution(requested.id, false, null)
    }
}
