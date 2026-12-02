package com.carmap.bridge.parser

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Build
import com.carmap.bridge.model.LinkKind
import com.carmap.bridge.model.MapProvider
import com.carmap.bridge.model.ParsedMapLink

data class DetectedMediaLink(
    val url: String,
    val serviceName: String,
    val title: String
)

data class MediaAppTarget(
    val packageName: String,
    val displayName: String
)

data class MediaLaunchResult(
    val opened: Boolean,
    val launchedUrl: String,
    val targetAppName: String?
)

object MediaLinkHelper {

    private val urlRegex = Regex("""https?://[^\s<>"]+""", RegexOption.IGNORE_CASE)
    private val preservedYouTubeQueryKeys = setOf("list", "index", "t", "si", "start_radio")

    private val knownYtMusicMods = listOf(
        "app.morphe.android.apps.youtube.music" to "YT Music Morphe",
        "app.rvx.android.apps.youtube.music" to "YT Music RVX",
        "app.revanced.android.apps.youtube.music" to "YT Music ReVanced"
    )
    private const val STOCK_YT_MUSIC_PKG = "com.google.android.apps.youtube.music"

    private val knownYtVideoMods = listOf(
        "app.morphe.android.youtube" to "YouTube Morphe",
        "app.rvx.android.youtube" to "YouTube RVX",
        "app.revanced.android.youtube" to "YouTube ReVanced"
    )
    private const val STOCK_YT_VIDEO_PKG = "com.google.android.youtube"

    fun isYouTubeUrl(url: String): Boolean {
        val host = extractNormalizedHost(url) ?: return false
        return host == "music.youtube.com" ||
            host == "youtube.com" ||
            host == "youtu.be" ||
            host == "youtube-nocookie.com"
    }

    fun isYouTubeMusicUrl(url: String): Boolean {
        return extractNormalizedHost(url) == "music.youtube.com"
    }

    fun toYouTubeMusicUrl(url: String): String? {
        val clean = url.trim()
        val uri = runCatching { Uri.parse(clean) }.getOrNull() ?: return null
        val host = uri.host?.lowercase()?.removePrefix("www.")?.removePrefix("m.") ?: return null

        return when (host) {
            "music.youtube.com" -> uri.buildUpon().scheme("https").build().toString()
            "youtu.be" -> {
                val videoId = uri.pathSegments.firstOrNull()?.takeIf { it.isNotBlank() }
                if (videoId != null) {
                    buildMusicWatchUri(videoId, uri)
                } else {
                    uri.buildUpon().scheme("https").authority("music.youtube.com").build().toString()
                }
            }
            "youtube.com", "youtube-nocookie.com" -> {
                val segments = uri.pathSegments
                val first = segments.firstOrNull()?.lowercase()
                val second = segments.getOrNull(1)?.takeIf { it.isNotBlank() }
                if ((first == "shorts" || first == "live" || first == "embed") && second != null) {
                    buildMusicWatchUri(second, uri)
                } else {
                    uri.buildUpon().scheme("https").authority("music.youtube.com").build().toString()
                }
            }
            else -> null
        }
    }

    private fun extractNormalizedHost(url: String): String? {
        val host = runCatching { Uri.parse(url.trim()).host?.lowercase() }.getOrNull() ?: return null
        return host.removePrefix("www.").removePrefix("m.")
    }

    private fun buildMusicWatchUri(videoId: String, sourceUri: Uri): String {
        val builder = Uri.Builder()
            .scheme("https")
            .authority("music.youtube.com")
            .path("/watch")
            .appendQueryParameter("v", videoId)
        for (key in preservedYouTubeQueryKeys) {
            val value = sourceUri.getQueryParameter(key)
            if (!value.isNullOrBlank()) {
                builder.appendQueryParameter(key, value)
            }
        }
        return builder.build().toString()
    }

    private fun queryActivitiesCompat(pm: PackageManager, intent: Intent): List<ResolveInfo> {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(
                    intent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            }
        }.getOrDefault(emptyList())
    }

    private fun getAppLabelCompat(pm: PackageManager, packageName: String): String? {
        return runCatching {
            val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, 0)
            }
            pm.getApplicationLabel(appInfo).toString().trim().takeIf { it.isNotBlank() } ?: packageName
        }.getOrNull()
    }

    private fun queryBrowserPackages(pm: PackageManager): Set<String> {
        val browsableIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        val plainIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
        return (queryActivitiesCompat(pm, browsableIntent) + queryActivitiesCompat(pm, plainIntent))
            .mapNotNull { it.activityInfo?.packageName }
            .toSet()
    }

    private fun resolveBestApp(
        context: Context,
        probeUrl: String,
        knownMods: List<Pair<String, String>>,
        stockPackage: String,
        stockFallbackLabel: String,
        excludedPackages: Set<String> = emptySet(),
        dynamicScore: (String) -> Int
    ): MediaAppTarget? {
        val pm = context.packageManager
        for ((pkg, fallbackLabel) in knownMods) {
            if (pkg in excludedPackages) continue
            val label = getAppLabelCompat(pm, pkg)
            if (label != null) {
                return MediaAppTarget(pkg, label.ifBlank { fallbackLabel })
            }
        }

        val browsers = queryBrowserPackages(pm)
        val probeIntent = Intent(Intent.ACTION_VIEW, Uri.parse(probeUrl))
        val nonBrowserHandlers = queryActivitiesCompat(pm, probeIntent)
            .mapNotNull { it.activityInfo?.packageName }
            .distinct()
            .filterNot { pkg ->
                pkg == context.packageName ||
                    pkg in browsers ||
                    pkg in excludedPackages ||
                    pkg == stockPackage
            }

        val bestDynamic = nonBrowserHandlers
            .map { it to dynamicScore(it) }
            .filter { it.second > 0 }
            .maxByOrNull { it.second }
            ?.first
        if (bestDynamic != null) {
            val label = getAppLabelCompat(pm, bestDynamic) ?: bestDynamic
            return MediaAppTarget(bestDynamic, label)
        }

        val stockLabel = getAppLabelCompat(pm, stockPackage)
        if (stockLabel != null) {
            return MediaAppTarget(stockPackage, stockLabel.ifBlank { stockFallbackLabel })
        }

        val anyOther = nonBrowserHandlers.firstOrNull() ?: return null
        return MediaAppTarget(anyOther, getAppLabelCompat(pm, anyOther) ?: anyOther)
    }

    fun resolveBestYouTubeMusicApp(context: Context): MediaAppTarget? {
        return resolveBestApp(
            context = context,
            probeUrl = "https://music.youtube.com/watch?v=dQw4w9WgXcQ",
            knownMods = knownYtMusicMods,
            stockPackage = STOCK_YT_MUSIC_PKG,
            stockFallbackLabel = "YouTube Music"
        ) { pkg ->
            val lower = pkg.lowercase()
            when {
                lower.contains("morphe") -> 100
                lower.contains("rvx") || lower.contains("revanced") || lower.contains("extended") -> 80
                lower.contains("youtube.music") || lower.contains("ytm") -> 60
                else -> 10
            }
        }
    }

    fun resolveBestYouTubeVideoApp(context: Context): MediaAppTarget? {
        val musicPkgs = knownYtMusicMods.map { it.first }.toSet() + STOCK_YT_MUSIC_PKG
        return resolveBestApp(
            context = context,
            probeUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            knownMods = knownYtVideoMods,
            stockPackage = STOCK_YT_VIDEO_PKG,
            stockFallbackLabel = "YouTube",
            excludedPackages = musicPkgs
        ) { pkg ->
            val lower = pkg.lowercase()
            when {
                lower.contains(".youtube.music") -> 0
                lower.contains("morphe") -> 100
                lower.contains("rvx") || lower.contains("revanced") || lower.contains("extended") -> 80
                lower.contains("youtube") -> 60
                else -> 10
            }
        }
    }

    private fun tryStartView(context: Context, targetUrl: String, targetPackage: String?): Boolean {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)).apply {
            if (!targetPackage.isNullOrBlank()) {
                setPackage(targetPackage)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun launchMediaLink(
        context: Context,
        rawUrl: String,
        preferYouTubeMusic: Boolean = true
    ): MediaLaunchResult {
        val cleanUrl = rawUrl.trim()
        if (isYouTubeUrl(cleanUrl)) {
            if (isYouTubeMusicUrl(cleanUrl) || preferYouTubeMusic) {
                val ytMusic = resolveBestYouTubeMusicApp(context)
                if (ytMusic != null) {
                    val musicUrl = toYouTubeMusicUrl(cleanUrl) ?: cleanUrl
                    if (tryStartView(context, musicUrl, ytMusic.packageName)) {
                        return MediaLaunchResult(true, musicUrl, ytMusic.displayName)
                    }
                    if (musicUrl != cleanUrl && tryStartView(context, cleanUrl, ytMusic.packageName)) {
                        return MediaLaunchResult(true, cleanUrl, ytMusic.displayName)
                    }
                }
            }

            val ytVideo = resolveBestYouTubeVideoApp(context)
            if (ytVideo != null && tryStartView(context, cleanUrl, ytVideo.packageName)) {
                return MediaLaunchResult(true, cleanUrl, ytVideo.displayName)
            }
        }

        val fallbackOpened = tryStartView(context, cleanUrl, null)
        return MediaLaunchResult(fallbackOpened, cleanUrl, null)
    }

    fun extractMediaLink(rawText: String): DetectedMediaLink? {
        val url = urlRegex.find(rawText)?.value?.trimEnd('.', ',', ';', ')') ?: return null
        val lower = url.lowercase()
        val service = when {
            lower.contains("music.youtube.com") -> "YouTube Music"
            lower.contains("youtube.com") || lower.contains("youtu.be") -> "YouTube"
            lower.contains("spotify.com") || lower.contains("spotify.link") -> "Spotify"
            lower.contains("zingmp3.vn") -> "Zing MP3"
            lower.contains("nhaccuatui.com") -> "NhacCuaTui"
            lower.contains("soundcloud.com") -> "SoundCloud"
            lower.contains("music.apple.com") -> "Apple Music"
            lower.contains("tiktok.com") -> "TikTok"
            else -> return null
        }
        val firstLine = rawText.lines()
            .map { it.trim() }
            .firstOrNull { it.isNotBlank() && !it.startsWith("http", ignoreCase = true) }
            ?.take(60)
        val title = firstLine ?: "Mở trên $service"
        return DetectedMediaLink(url = url, serviceName = service, title = title)
    }

    private val shortRedirectHosts = setOf(
        "maps.app.goo.gl",
        "goo.gl",
        "g.co",
        "ul.waze.com",
        "bit.ly",
        "tinyurl.com"
    )

    private val googleMapsDomainRegex = Regex("""google\.[a-z.]+/maps""", RegexOption.IGNORE_CASE)

    fun isShortRedirectUrl(url: String): Boolean {
        val host = runCatching { Uri.parse(url.trim()).host?.lowercase()?.removePrefix("www.") }.getOrNull()
            ?: return false
        return host in shortRedirectHosts
    }

    fun isKnownMapUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("maps.google") ||
            lower.contains("maps.app.goo.gl") ||
            lower.contains("goo.gl/maps") ||
            googleMapsDomainRegex.containsMatchIn(lower) ||
            lower.contains("waze.com") ||
            lower.contains("vietmap.vn") ||
            lower.contains("maps.apple.com")
    }

    /**
     * Detects any general http(s) web URL that is NOT a map URL, known media URL,
     * or short redirect URL (unless allowShortRedirect=true after expansion).
     */
    fun extractGenericWebLink(rawText: String, allowShortRedirect: Boolean = false): String? {
        val url = urlRegex.find(rawText)?.value?.trimEnd('.', ',', ';', ')') ?: return null
        if (isKnownMapUrl(url) || extractMediaLink(rawText) != null) return null
        if (!allowShortRedirect && isShortRedirectUrl(url)) return null
        return url
    }

    fun toParsedRecord(rawText: String, media: DetectedMediaLink): ParsedMapLink {
        return ParsedMapLink(
            rawInput = rawText,
            extractedUrl = media.url,
            resolvedUrl = media.url,
            sourceProvider = MapProvider.UNKNOWN,
            kind = LinkKind.MEDIA,
            title = "${media.serviceName}: ${media.title}"
        )
    }

    fun toWebParsedRecord(rawText: String, url: String): ParsedMapLink {
        val host = runCatching { Uri.parse(url.trim()).host?.removePrefix("www.") }.getOrNull().orEmpty()
        val firstLine = rawText.lines()
            .map { it.trim() }
            .firstOrNull { it.isNotBlank() && !it.startsWith("http", ignoreCase = true) }
            ?.take(60)
        val title = firstLine ?: host.ifBlank { url.take(48) }
        return ParsedMapLink(
            rawInput = rawText,
            extractedUrl = url,
            resolvedUrl = url,
            sourceProvider = MapProvider.UNKNOWN,
            kind = LinkKind.WEB,
            title = "Web: $title"
        )
    }

    fun isLikelyMapOrMediaLink(text: String): Boolean {
        val t = text.trim()
        if (t.isBlank() || t.length > 1200) return false
        if (extractMediaLink(t) != null) return true
        if (extractGenericWebLink(t, allowShortRedirect = true) != null) return true
        val lower = t.lowercase()
        if (isKnownMapUrl(lower) || lower.startsWith("geo:")) {
            return true
        }
        val coordRegex = Regex("""^\s*-?\d{1,2}\.\d{3,}\s*,\s*-?\d{1,3}\.\d{3,}\s*$""")
        return coordRegex.matches(t)
    }
}
