package com.metaglasses.hub.core.updater

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.Locale

/**
 * Pure-Kotlin GitHub REST API parser for published Android APK discovery & update checks.
 * Supports:
 *  1. GitHub Releases (`GET /repos/{owner}/{repo}/releases/latest`) with `.apk` assets
 *  2. Tracked `dist` APK files (`GET /repos/{owner}/{repo}/contents/dist` + latest commit metadata)
 *  3. Auto-discovery of future Meta glasses Android repos under the configured GitHub owner
 */
object GitHubReleaseParser {

    fun parseIsoToEpochMs(iso: String?): Long {
        if (iso.isNullOrBlank()) return 0L
        return runCatching { Instant.parse(iso.trim()).toEpochMilli() }.getOrDefault(0L)
    }

    /**
     * Parses a GitHub Release JSON object and extracts the newest `.apk` asset if present.
     */
    fun parseLatestReleaseApk(releaseJson: String): RemoteApkArtifact? {
        val root = runCatching { JSONObject(releaseJson) }.getOrNull() ?: return null
        val assets = root.optJSONArray("assets") ?: return null

        var bestApk: JSONObject? = null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name", "")
            if (name.endsWith(".apk", ignoreCase = true)) {
                bestApk = asset
                break
            }
        }
        bestApk ?: return null

        val tagName = root.optString("tag_name", "").ifBlank { root.optString("name", "release") }
        val publishedIso = root.optString("published_at", "")
            .ifBlank { bestApk.optString("updated_at", "") }
        val apiAssetUrl = bestApk.optString("url", "")
        val browserUrl = bestApk.optString("browser_download_url", "")
        val useApiUrl = apiAssetUrl.isNotBlank()
        val downloadUrl = if (useApiUrl) apiAssetUrl else browserUrl
        if (downloadUrl.isBlank()) return null

        val notes = root.optString("body", "").trim().take(180).ifBlank { null }
        return RemoteApkArtifact(
            source = ArtifactSource.GITHUB_RELEASE,
            fileName = bestApk.optString("name", "update.apk"),
            downloadUrl = downloadUrl,
            versionTagOrSha = "$tagName:${bestApk.optLong("id", 0L)}",
            shortVersionLabel = tagName,
            sizeBytes = bestApk.optLong("size", 0L),
            updatedAtEpochMs = parseIsoToEpochMs(publishedIso),
            updatedAtIso = publishedIso,
            releaseTag = tagName,
            releaseNotes = notes,
            isApiAssetDownload = useApiUrl
        )
    }

    data class DistApkListing(
        val fileName: String,
        val path: String,
        val sha: String,
        val sizeBytes: Long,
        val downloadUrl: String
    )

    /**
     * Parses `GET /repos/{owner}/{repo}/contents/dist` and returns the primary `.apk` entry.
     */
    fun parseDistDirectoryApk(contentsJson: String): DistApkListing? {
        val array = runCatching { JSONArray(contentsJson) }.getOrNull() ?: return null
        val apks = mutableListOf<DistApkListing>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            if (item.optString("type") != "file") continue
            val name = item.optString("name", "")
            if (!name.endsWith(".apk", ignoreCase = true)) continue
            val downloadUrl = item.optString("download_url", "")
            val path = item.optString("path", "dist/$name")
            val sha = item.optString("sha", "")
            val size = item.optLong("size", 0L)
            if (sha.isNotBlank()) {
                apks += DistApkListing(
                    fileName = name,
                    path = path,
                    sha = sha,
                    sizeBytes = size,
                    downloadUrl = downloadUrl
                )
            }
        }
        // Prefer release or debug APK deterministically
        return apks.firstOrNull { it.fileName.contains("release", ignoreCase = true) }
            ?: apks.firstOrNull { it.fileName.contains("debug", ignoreCase = true) }
            ?: apks.firstOrNull()
    }

    data class CommitInfo(
        val sha: String,
        val dateIso: String,
        val epochMs: Long,
        val message: String
    )

    /**
     * Parses `GET /repos/{owner}/{repo}/commits?path=...&per_page=1`.
     */
    fun parseLatestCommit(commitsJson: String): CommitInfo? {
        val array = runCatching { JSONArray(commitsJson) }.getOrNull() ?: return null
        if (array.length() == 0) return null
        val first = array.optJSONObject(0) ?: return null
        val sha = first.optString("sha", "")
        val commitObj = first.optJSONObject("commit")
        val committerDate = commitObj?.optJSONObject("committer")?.optString("date", "").orEmpty()
        val authorDate = commitObj?.optJSONObject("author")?.optString("date", "").orEmpty()
        val iso = committerDate.ifBlank { authorDate }
        val message = commitObj?.optString("message", "").orEmpty().lineSequence().firstOrNull().orEmpty().trim()
        if (sha.isBlank()) return null
        return CommitInfo(
            sha = sha,
            dateIso = iso,
            epochMs = parseIsoToEpochMs(iso),
            message = message
        )
    }

    /**
     * Chooses the fresher artifact when a repo has both a GitHub Release APK and a tracked `dist` APK.
     * If a Release asset has the exact same byte size as the tracked `dist` APK, preserves `dist`'s
     * Git Blob SHA-1 so exact installed-APK verification works cleanly.
     */
    fun pickNewestArtifact(
        releaseArtifact: RemoteApkArtifact?,
        distArtifact: RemoteApkArtifact?
    ): RemoteApkArtifact? {
        if (releaseArtifact == null) return distArtifact
        if (distArtifact == null) return releaseArtifact

        val releaseWithSha = if (releaseArtifact.gitBlobSha == null &&
            distArtifact.gitBlobSha != null &&
            releaseArtifact.sizeBytes > 0L &&
            releaseArtifact.sizeBytes == distArtifact.sizeBytes
        ) {
            releaseArtifact.copy(gitBlobSha = distArtifact.gitBlobSha)
        } else {
            releaseArtifact
        }

        return if (releaseWithSha.updatedAtEpochMs >= distArtifact.updatedAtEpochMs) {
            releaseWithSha
        } else {
            distArtifact
        }
    }

    /**
     * Computes Git's standard blob object SHA-1 (`SHA-1("blob <size>\0" + bytes)`) in pure Kotlin/JVM
     * so we can compare an installed Android `base.apk` directly against GitHub's `contents/dist` SHA.
     */
    fun computeGitBlobSha1(bytes: ByteArray): String {
        val md = java.security.MessageDigest.getInstance("SHA-1")
        val header = "blob ${bytes.size}\u0000".toByteArray(Charsets.UTF_8)
        md.update(header)
        md.update(bytes)
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun normalizeVersionLabel(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw.trim()
            .lowercase(Locale.US)
            .removePrefix("v")
            .substringBefore("-")
            .substringBefore("+")
            .trim()
    }

    /**
     * Determines whether [remote] is newer than what is currently installed on the phone.
     *
     * Priority order (immune to PC-vs-phone clock skew and works regardless of whether an APK was
     * installed via Glasses Hub, ADB, or browser):
     *  1. Exact Git Blob SHA-1 match against the installed `base.apk`
     *  2. Exact GitHub Release tag vs installed `versionName` + APK byte size match
     *  3. Exact installed APK byte size + recorded remote ID match
     *  4. Timestamp fallback only when neither hash nor release tag/size can decide
     */
    fun evaluateUpdateStatus(
        isInstalled: Boolean,
        installedVersionName: String? = null,
        installedApkSizeBytes: Long = 0L,
        installedApkGitBlobSha: String? = null,
        installedLastUpdateMs: Long = 0L,
        lastRecordedRemoteId: String? = null,
        remote: RemoteApkArtifact?
    ): AppUpdateStatus {
        if (remote == null) return AppUpdateStatus.NO_APK_PUBLISHED
        if (!isInstalled) return AppUpdateStatus.NOT_INSTALLED

        // 1. Exact Git Blob SHA-1 verification against installed base.apk
        if (!installedApkGitBlobSha.isNullOrBlank() && !remote.gitBlobSha.isNullOrBlank()) {
            return if (installedApkGitBlobSha.equals(remote.gitBlobSha, ignoreCase = true)) {
                AppUpdateStatus.UP_TO_DATE
            } else {
                AppUpdateStatus.UPDATE_AVAILABLE
            }
        }

        // 2. GitHub Release versionName + byte size verification
        if (remote.source == ArtifactSource.GITHUB_RELEASE) {
            val remoteVer = normalizeVersionLabel(remote.releaseTag ?: remote.shortVersionLabel)
            val localVer = normalizeVersionLabel(installedVersionName)
            if (remoteVer.isNotEmpty() && localVer.isNotEmpty()) {
                if (remoteVer == localVer) {
                    return if (remote.sizeBytes > 0L && installedApkSizeBytes > 0L && installedApkSizeBytes != remote.sizeBytes) {
                        AppUpdateStatus.UPDATE_AVAILABLE
                    } else {
                        AppUpdateStatus.UP_TO_DATE
                    }
                }
                val cmp = compareSemver(remoteVer, localVer)
                if (cmp != null) {
                    return if (cmp > 0) AppUpdateStatus.UPDATE_AVAILABLE else AppUpdateStatus.UP_TO_DATE
                }
            }
        }

        // 3. Exact APK byte size match when version wasn't decisive (e.g., release asset without matching tag)
        if (remote.sizeBytes > 0L && installedApkSizeBytes > 0L && installedApkSizeBytes == remote.sizeBytes) {
            return AppUpdateStatus.UP_TO_DATE
        }

        // 4. Previously recorded installed remote ID
        if (!lastRecordedRemoteId.isNullOrBlank()) {
            return if (lastRecordedRemoteId == remote.versionTagOrSha) {
                AppUpdateStatus.UP_TO_DATE
            } else {
                AppUpdateStatus.UPDATE_AVAILABLE
            }
        }

        // 5. Last-resort timestamp fallback (2-minute grace window)
        return if (remote.updatedAtEpochMs > installedLastUpdateMs + 120_000L) {
            AppUpdateStatus.UPDATE_AVAILABLE
        } else {
            AppUpdateStatus.UP_TO_DATE
        }
    }

    private fun compareSemver(a: String, b: String): Int? {
        val partsA = a.split(".").map { it.toIntOrNull() ?: return null }
        val partsB = b.split(".").map { it.toIntOrNull() ?: return null }
        val maxLen = maxOf(partsA.size, partsB.size)
        for (i in 0 until maxLen) {
            val va = partsA.getOrElse(i) { 0 }
            val vb = partsB.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    /**
     * Discovers additional Meta smart glasses repos from a GitHub user's repository list JSON.
     */
    fun parseDiscoveredGlassesRepos(
        reposJson: String,
        ownerFilter: String,
        existingRepoKeys: Set<String>
    ): List<PublishedAppSpec> {
        val array = runCatching { JSONArray(reposJson) }.getOrNull() ?: return emptyList()
        val discovered = mutableListOf<PublishedAppSpec>()

        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val name = obj.optString("name", "").trim()
            val owner = obj.optJSONObject("owner")?.optString("login", "")?.trim().orEmpty()
                .ifBlank { ownerFilter }
            if (name.isBlank()) continue

            val key = "$owner/$name".lowercase(Locale.US)
            if (key in existingRepoKeys) continue

            val desc = obj.optString("description", "")
            val combined = "$name $desc".lowercase(Locale.US)
            val isMetaGlassesRepo = (combined.contains("meta") && (combined.contains("glass") || combined.contains("ray-ban") || combined.contains("oakley") || combined.contains("maps") || combined.contains("keep") || combined.contains("vision"))) ||
                name.lowercase(Locale.US).startsWith("meta-")

            if (isMetaGlassesRepo) {
                val pretty = name.split("-", "_").joinToString(" ") { part ->
                    part.replaceFirstChar { it.uppercaseChar() }
                }
                discovered += PublishedAppSpec(
                    id = "repo_${name.lowercase(Locale.US)}",
                    displayName = pretty,
                    owner = owner,
                    repo = name,
                    packageName = null,
                    isDiscovered = true
                )
            }
        }
        return discovered
    }
}
