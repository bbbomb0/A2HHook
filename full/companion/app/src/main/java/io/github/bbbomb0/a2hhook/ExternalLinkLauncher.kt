// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.bbbomb0.a2hhook

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import java.net.URI

/**
 * Single ordered launch attempt emitted by [ExternalLinkPlanner].
 * Evaluated sequentially by [ExternalLinkLauncher.open] so installed native apps
 * (CoolApk, QQ, GitHub, etc.) always win before falling back to a web browser.
 */
internal data class ExternalLinkTarget(
    val uri: String,
    val packageName: String? = null,
    val requireNonBrowser: Boolean = false,
)

/**
 * Pure-Kotlin, deterministic native-app-first deep-link planner.
 * Kept Android-framework-free so every route and fallback invariant is unit-tested on the JVM.
 */
internal object ExternalLinkPlanner {
    const val COOLAPK_PACKAGE = "com.coolapk.market"
    const val QQ_PACKAGE = "com.tencent.mobileqq"

    private val ALLOWED_SCHEMES = setOf("https", "mqqapi", "coolmarket")
    private val COOLAPK_HOSTS = setOf("coolapk.com", "www.coolapk.com", "m.coolapk.com")
    private val COOLAPK_USER_PATH_REGEX = Regex("^/u/([0-9]+)/?$")

    /**
     * Extracts the numeric CoolApk UID from CoolApk user profile URLs:
     * - `https://www.coolapk.com/u/31719171` (also `coolapk.com` / `m.coolapk.com`, optional trailing `/` or query)
     * - `coolmarket://u/31719171`
     * - `coolmarket://www.coolapk.com/u/31719171`
     */
    fun extractCoolApkUserUid(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null
        val parsed = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = parsed.scheme?.lowercase() ?: return null
        val host = parsed.host?.lowercase()
        val path = parsed.path.orEmpty()

        return when (scheme) {
            "https" -> {
                if (host !in COOLAPK_HOSTS) return null
                COOLAPK_USER_PATH_REGEX.matchEntire(path)?.groupValues?.get(1)
            }
            "coolmarket" -> {
                when {
                    host == "u" -> path.trim('/').takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
                    host in COOLAPK_HOSTS -> COOLAPK_USER_PATH_REGEX.matchEntire(path)?.groupValues?.get(1)
                    else -> null
                }
            }
            else -> null
        }
    }

    /** Builds the live-verified native CoolApk user profile URI (`coolmarket://u/<uid>`). */
    fun buildCoolApkUserDeepLink(uid: String): String? {
        val clean = uid.trim()
        if (clean.isEmpty() || !clean.all(Char::isDigit)) return null
        return "coolmarket://u/$clean"
    }

    /**
     * Builds the ordered native-app-first launch chain for [rawUrl].
     * Strictly rejects blank, malformed, or non-allowlisted schemes (`http:`, `javascript:`, `file:`, `intent:`).
     */
    fun buildLaunchChain(rawUrl: String): List<ExternalLinkTarget> {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return emptyList()
        val parsed = runCatching { URI(trimmed) }.getOrNull() ?: return emptyList()
        val scheme = parsed.scheme?.lowercase() ?: return emptyList()
        if (scheme !in ALLOWED_SCHEMES) return emptyList()

        val host = parsed.host?.lowercase()

        if (scheme == "coolmarket") {
            val uid = extractCoolApkUserUid(trimmed)
            val canonicalNative = uid?.let(::buildCoolApkUserDeepLink) ?: trimmed
            val out = ArrayList<ExternalLinkTarget>(5)
            out += ExternalLinkTarget(uri = canonicalNative, packageName = COOLAPK_PACKAGE)
            out += ExternalLinkTarget(uri = canonicalNative)
            if (uid != null) {
                val httpsFallback = "https://www.coolapk.com/u/$uid"
                out += ExternalLinkTarget(uri = httpsFallback, packageName = COOLAPK_PACKAGE)
                out += ExternalLinkTarget(uri = httpsFallback, requireNonBrowser = true)
                out += ExternalLinkTarget(uri = httpsFallback)
            }
            return out
        }

        if (scheme == "mqqapi") {
            if (host.isNullOrBlank()) return emptyList()
            return listOf(
                ExternalLinkTarget(uri = trimmed, packageName = QQ_PACKAGE),
                ExternalLinkTarget(uri = trimmed),
            )
        }

        // HTTPS URLs
        if (host.isNullOrBlank()) return emptyList()

        // CoolApk HTTPS URLs: Android 12+ App Links verification for coolapk.com may be unverified,
        // causing plain ACTION_VIEW to bounce to the default browser. Prefer native coolmarket:// first,
        // then explicit com.coolapk.market HTTPS, then non-browser, then browser fallback if uninstalled.
        if (host in COOLAPK_HOSTS) {
            val uid = extractCoolApkUserUid(trimmed)
            val out = ArrayList<ExternalLinkTarget>(5)
            if (uid != null) {
                val nativeUri = buildCoolApkUserDeepLink(uid)
                if (nativeUri != null) {
                    out += ExternalLinkTarget(uri = nativeUri, packageName = COOLAPK_PACKAGE)
                    out += ExternalLinkTarget(uri = nativeUri)
                }
            }
            out += ExternalLinkTarget(uri = trimmed, packageName = COOLAPK_PACKAGE)
            out += ExternalLinkTarget(uri = trimmed, requireNonBrowser = true)
            out += ExternalLinkTarget(uri = trimmed)
            return out
        }

        // All other HTTPS links (GitHub, AOSP, source.android.com, etc.):
        // Guarantee native app first via FLAG_ACTIVITY_REQUIRE_NON_BROWSER (API 30+),
        // falling back cleanly to the browser only when no native handler exists.
        return listOf(
            ExternalLinkTarget(uri = trimmed, requireNonBrowser = true),
            ExternalLinkTarget(uri = trimmed),
        )
    }

    /** Executes [tryLaunch] sequentially until the first target succeeds; returns the matched target or null. */
    fun selectFirstAvailable(
        targets: List<ExternalLinkTarget>,
        tryLaunch: (ExternalLinkTarget) -> Boolean,
    ): ExternalLinkTarget? {
        for (target in targets) {
            if (tryLaunch(target)) return target
        }
        return null
    }
}

/**
 * Centralized external link launcher shared by About (`关于`) and Open-Source Licenses (`开源许可`).
 */
object ExternalLinkLauncher {
    fun open(context: Context, url: String, showErrorToast: Boolean = true): Boolean {
        val targets = ExternalLinkPlanner.buildLaunchChain(url)
        if (targets.isEmpty()) return false

        val matched = ExternalLinkPlanner.selectFirstAvailable(targets) { target ->
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target.uri)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (target.requireNonBrowser) {
                    addFlags(Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER)
                }
                if (target.packageName != null) {
                    setPackage(target.packageName)
                }
            }
            try {
                context.startActivity(intent)
                true
            } catch (_: ActivityNotFoundException) {
                false
            } catch (_: SecurityException) {
                false
            }
        }

        if (matched == null && showErrorToast) {
            Toast.makeText(context, "未找到可打开此链接的应用", Toast.LENGTH_SHORT).show()
        }
        return matched != null
    }
}
