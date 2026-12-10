// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook.data

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.LruCache
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

@Immutable
data class InstalledAppInfo(
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
    val isMedia: Boolean,
    val isGame: Boolean,
    val isInstalled: Boolean,
    val isOfficial: Boolean,
    val labelLower: String = label.lowercase(Locale.ROOT),
    val packageLower: String = packageName.lowercase(Locale.ROOT),
    val byteCost: Int = PoolBudget.entryBytes(packageName),
)

val LocalAppCatalogEpoch = staticCompositionLocalOf { 0 }

/**
 * Off-main-thread installed package indexer and density-scaled bounded icon cache.
 * Supports Music/Media, Games, and System app categorization for Full v3's 5 filter chips.
 */
object AppCatalog {
    private const val MAX_CACHED_ICONS = 144
    private const val MIN_ICON_PX = 72
    private const val MAX_ICON_PX = 144

    private val iconCache = LruCache<String, ImageBitmap>(MAX_CACHED_ICONS)

    private val mediaKeywords = arrayOf(
        "music", "audio", "player", "video", "radio", "podcast", "fm",
        "spotify", "bili", "kugou", "kuwo", "qqmusic", "cloudmusic", "douyin",
        "sound", "hifi", "tidal", "qobuz", "deezer", "vlc", "kodi", "plex",
        "音乐", "影音", "视频", "听书", "播客", "电台", "唱吧", "k歌",
    )

    private val gameKeywords = arrayOf(
        "tmgp", "mihoyo", "hypergryph", "kurogame", "playdigious", "rayark",
        "pigeongames", "pubg", "genshin", "yuanshen", "hkrpg", "sgame", "deadcells",
        "game", "gaming", "arcade", "rhythm", "游戏", "荣耀", "原神", "铁道", "鸣潮", "细胞",
    )

    suspend fun loadInstalledApps(context: Context): List<InstalledAppInfo> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val apps = runCatching {
            pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0))
        }.getOrDefault(emptyList())

        val result = ArrayList<InstalledAppInfo>(apps.size)
        for (info in apps) {
            val pkg = info.packageName ?: continue
            if (pkg == context.packageName) continue
            val isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
            val rawLabel = PoolBudget.officialNameMap[pkg]
                ?: PoolBudget.recommendedMediaPackages[pkg]
                ?: PoolBudget.recommendedGamePackages[pkg]
                ?: runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(pkg)
            val resolvedLabel = rawLabel.ifBlank { pkg }
            val isCategoryMedia = info.category == ApplicationInfo.CATEGORY_AUDIO ||
                info.category == ApplicationInfo.CATEGORY_VIDEO
            val isCategoryGame = info.category == ApplicationInfo.CATEGORY_GAME
            val lowerPkg = pkg.lowercase(Locale.ROOT)
            val lowerLabel = resolvedLabel.lowercase(Locale.ROOT)
            val isMedia = PoolBudget.recommendedMediaPackages.containsKey(pkg) ||
                isCategoryMedia ||
                mediaKeywords.any { kw -> lowerPkg.contains(kw) || lowerLabel.contains(kw) }
            val isGame = PoolBudget.recommendedGamePackages.containsKey(pkg) ||
                isCategoryGame ||
                gameKeywords.any { kw -> lowerPkg.contains(kw) || lowerLabel.contains(kw) }

            result += InstalledAppInfo(
                packageName = pkg,
                label = resolvedLabel,
                isSystem = isSystem,
                isMedia = isMedia,
                isGame = isGame,
                isInstalled = true,
                isOfficial = PoolBudget.officialNameMap.containsKey(pkg),
                labelLower = lowerLabel,
                packageLower = lowerPkg,
                byteCost = PoolBudget.entryBytes(pkg),
            )
        }
        result.sortedWith(
            compareByDescending<InstalledAppInfo> { it.isOfficial }
                .thenByDescending { it.isMedia }
                .thenByDescending { it.isGame }
                .thenBy { it.isSystem }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.label }
        )
    }

    fun getCachedIcon(packageName: String, targetSizePx: Int): ImageBitmap? {
        if (packageName.isBlank()) return null
        val sizePx = clampIconPx(targetSizePx)
        val key = "$packageName@$sizePx"
        return synchronized(iconCache) { iconCache.get(key) }
    }

    suspend fun loadAppIcon(
        context: Context,
        packageName: String,
        targetSizePx: Int = 120,
    ): ImageBitmap? {
        if (packageName.isBlank()) return null
        val sizePx = clampIconPx(targetSizePx)
        val key = "$packageName@$sizePx"
        synchronized(iconCache) { iconCache.get(key) }?.let { return it }

        return withContext(Dispatchers.IO) {
            synchronized(iconCache) { iconCache.get(key) }?.let { return@withContext it }
            runCatching {
                val pm = context.packageManager
                val info = pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
                val drawable = pm.getApplicationIcon(info)
                val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                drawable.setBounds(0, 0, sizePx, sizePx)
                drawable.draw(canvas)
                val imageBitmap = bitmap.asImageBitmap()
                synchronized(iconCache) {
                    iconCache.put(key, imageBitmap)
                }
                imageBitmap
            }.getOrNull()
        }
    }

    private fun clampIconPx(rawPx: Int): Int =
        rawPx.coerceIn(MIN_ICON_PX, MAX_ICON_PX)
}
