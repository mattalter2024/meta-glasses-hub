package com.metaglasses.hub.core.updater

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import com.metaglasses.hub.core.data.HubSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Checks published GitHub repositories for newer Android APKs (both GitHub Releases and tracked `dist` APKs),
 * downloads the latest APK onto the phone with live progress, and launches Android's Package Installer.
 */
class AppUpdateManager(
    context: Context,
    private val settingsProvider: () -> HubSettings
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.US)

    private val apiClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val downloadClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val _state = MutableStateFlow(HubUpdatesState())
    val state: StateFlow<HubUpdatesState> = _state.asStateFlow()

    // Cache of "<publicSourceDir>:<lastUpdateTime>:<size>" -> Git Blob SHA-1 hex
    private val apkBlobShaCache = ConcurrentHashMap<String, String>()

    init {
        refreshLocalCatalogOnly()
    }

    fun buildBaseCatalog(): List<PublishedAppSpec> {
        val owner = settingsProvider().githubOwner.trim().ifEmpty { DEFAULT_GITHUB_OWNER }
        val builtIn = listOf(
            PublishedAppSpec(
                id = "hub",
                displayName = "Meta Glasses Hub",
                owner = owner,
                repo = "meta-glasses-hub",
                packageName = appContext.packageName,
                isSelf = true
            ),
            PublishedAppSpec(
                id = "vision",
                displayName = "Gemini Vision",
                owner = owner,
                repo = "gemini-vision-meta-glasses",
                packageName = "com.geminivision.app"
            ),
            PublishedAppSpec(
                id = "groceries",
                displayName = "Keep Groceries",
                owner = owner,
                repo = "meta-keep-groceries",
                packageName = "com.metakeep.groceries"
            ),
            PublishedAppSpec(
                id = "maps",
                displayName = "Maps Bridge",
                owner = owner,
                repo = "meta-maps-bridge",
                packageName = "com.metamaps.bridge"
            )
        )

        val extraSpecs = settingsProvider().extraUpdateRepos
            .split(",", "\n", ";")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .mapNotNull { entry ->
                val parts = entry.split("/").map { it.trim() }.filter { it.isNotEmpty() }
                val (repoOwner, repoName) = when (parts.size) {
                    1 -> owner to parts[0]
                    2 -> parts[0] to parts[1]
                    else -> return@mapNotNull null
                }
                val key = "$repoOwner/$repoName".lowercase(Locale.US)
                if (builtIn.any { it.repoKey == key }) return@mapNotNull null
                val pretty = repoName.split("-", "_").joinToString(" ") { p ->
                    p.replaceFirstChar { it.uppercaseChar() }
                }
                PublishedAppSpec(
                    id = "custom_${repoName.lowercase(Locale.US)}",
                    displayName = pretty,
                    owner = repoOwner,
                    repo = repoName,
                    isDiscovered = true
                )
            }

        return builtIn + extraSpecs
    }

    fun refreshLocalCatalogOnly() {
        val existingByKey = _state.value.entries.associateBy { it.spec.repoKey }
        val entries = buildBaseCatalog().map { spec ->
            val existing = existingByKey[spec.repoKey]
            val effectivePkgName = spec.packageName ?: prefs.getString(discoveredPkgKeyFor(spec.repoKey), null)
            val pkg = queryInstalledPackage(effectivePkgName)
            val apkSize = pkg?.applicationInfo?.publicSourceDir?.let { File(it).length() } ?: 0L
            (existing ?: AppUpdateEntry(spec = spec)).copy(
                spec = spec.copy(packageName = effectivePkgName),
                isInstalled = pkg != null,
                installedVersionName = pkg?.versionName,
                installedVersionCode = pkg?.let { versionCodeOf(it) },
                installedApkSizeBytes = apkSize,
                installedLastUpdateMs = pkg?.lastUpdateTime ?: 0L
            )
        }
        _state.update { it.copy(entries = entries) }
    }

    /**
     * Re-checks installed packages & computes exact Git Blob SHA-1 of each installed APK on IO
     * (called automatically on MainActivity.onResume after Android's Package Installer finishes).
     */
    suspend fun reverifyInstalledStatuses() = withContext(Dispatchers.IO) {
        val currentEntries = _state.value.entries
        if (currentEntries.isEmpty()) return@withContext

        val refreshed = currentEntries.map { entry ->
            if (entry.status == AppUpdateStatus.DOWNLOADING || entry.status == AppUpdateStatus.CHECKING) {
                return@map entry
            }
            val effectivePkgName = entry.spec.packageName
                ?: prefs.getString(discoveredPkgKeyFor(entry.spec.repoKey), null)
            val installed = inspectInstalledApk(effectivePkgName)
            val remote = entry.remoteArtifact
            if (remote == null) {
                return@map entry.copy(
                    spec = entry.spec.copy(packageName = effectivePkgName),
                    isInstalled = installed.isInstalled,
                    installedVersionName = installed.versionName,
                    installedVersionCode = installed.versionCode,
                    installedApkSizeBytes = installed.apkSizeBytes,
                    installedApkGitBlobSha = installed.gitBlobSha,
                    installedLastUpdateMs = installed.lastUpdateMs
                )
            }

            val recordedId = prefs.getString(prefKeyFor(entry.spec.repoKey), null)
            val evaluated = GitHubReleaseParser.evaluateUpdateStatus(
                isInstalled = installed.isInstalled,
                installedVersionName = installed.versionName,
                installedApkSizeBytes = installed.apkSizeBytes,
                installedApkGitBlobSha = installed.gitBlobSha,
                installedLastUpdateMs = installed.lastUpdateMs,
                lastRecordedRemoteId = recordedId,
                remote = remote
            )

            // If user already downloaded an APK locally and hasn't installed it yet, keep READY button
            val finalStatus = if (evaluated != AppUpdateStatus.UP_TO_DATE &&
                entry.status == AppUpdateStatus.DOWNLOADED &&
                !entry.localApkPath.isNullOrBlank() &&
                File(entry.localApkPath).exists()
            ) {
                AppUpdateStatus.DOWNLOADED
            } else {
                evaluated
            }

            if (finalStatus == AppUpdateStatus.UP_TO_DATE) {
                prefs.edit().putString(prefKeyFor(entry.spec.repoKey), remote.versionTagOrSha).apply()
            }

            entry.copy(
                spec = entry.spec.copy(packageName = effectivePkgName),
                status = finalStatus,
                isInstalled = installed.isInstalled,
                installedVersionName = installed.versionName,
                installedVersionCode = installed.versionCode,
                installedApkSizeBytes = installed.apkSizeBytes,
                installedApkGitBlobSha = installed.gitBlobSha,
                installedLastUpdateMs = installed.lastUpdateMs,
                statusDetail = if (finalStatus == AppUpdateStatus.DOWNLOADED) {
                    entry.statusDetail
                } else {
                    buildStatusDetail(finalStatus, remote, installed.versionName)
                }
            )
        }

        _state.update { cur ->
            cur.copy(
                entries = refreshed,
                summaryMessage = if (cur.lastCheckedTimeLabel != null) buildSummaryMessage(refreshed) else cur.summaryMessage
            )
        }
    }

    suspend fun checkAllUpdates(): HubUpdatesState = withContext(Dispatchers.IO) {
        val settings = settingsProvider()
        val token = settings.githubToken.trim().ifBlank { null }
        val owner = settings.githubOwner.trim().ifEmpty { DEFAULT_GITHUB_OWNER }

        val baseSpecs = buildBaseCatalog()
        val discoveredSpecs = if (settings.autoDiscoverGitHubApps) {
            discoverAdditionalRepos(owner, token, baseSpecs.map { it.repoKey }.toSet())
        } else {
            emptyList()
        }
        val allSpecs = baseSpecs + discoveredSpecs

        val initialEntries = allSpecs.map { spec ->
            val pkg = queryInstalledPackage(spec.packageName)
            AppUpdateEntry(
                spec = spec,
                status = AppUpdateStatus.CHECKING,
                isInstalled = pkg != null,
                installedVersionName = pkg?.versionName,
                installedVersionCode = pkg?.let { versionCodeOf(it) },
                installedLastUpdateMs = pkg?.lastUpdateTime ?: 0L,
                statusDetail = "Checking ${spec.owner}/${spec.repo}..."
            )
        }
        _state.update {
            it.copy(
                isCheckingAll = true,
                entries = initialEntries,
                summaryMessage = "Checking ${allSpecs.size} published app repositories..."
            )
        }

        val updatedEntries = allSpecs.map { spec ->
            val entry = checkSingleRepo(spec, token)
            updateSingleEntry(entry)
            entry
        }

        val finalState = HubUpdatesState(
            isCheckingAll = false,
            lastCheckedTimeLabel = timeFmt.format(Date()),
            entries = updatedEntries,
            summaryMessage = buildSummaryMessage(updatedEntries)
        )
        _state.value = finalState
        finalState
    }

    private fun buildSummaryMessage(entries: List<AppUpdateEntry>): String {
        val updatesAvail = entries.count { it.status == AppUpdateStatus.UPDATE_AVAILABLE }
        val notInstalled = entries.count { it.status == AppUpdateStatus.NOT_INSTALLED }
        val authNeeded = entries.count { it.status == AppUpdateStatus.AUTH_REQUIRED }

        return buildString {
            append("Checked ${entries.size} repos")
            if (updatesAvail > 0) append(" • $updatesAvail update${if (updatesAvail == 1) "" else "s"} ready")
            if (notInstalled > 0) append(" • $notInstalled available to install")
            if (updatesAvail == 0 && notInstalled == 0 && authNeeded == 0) append(" • All up to date")
            if (authNeeded > 0) append(" • $authNeeded private (add GitHub token)")
        }
    }

    private fun discoverAdditionalRepos(
        owner: String,
        token: String?,
        existingKeys: Set<String>
    ): List<PublishedAppSpec> {
        val url = if (!token.isNullOrBlank()) {
            "https://api.github.com/user/repos?affiliation=owner&sort=pushed&per_page=30"
        } else {
            "https://api.github.com/users/$owner/repos?sort=pushed&per_page=30"
        }
        val body = fetchGitHubJson(url, token)?.takeIf { it.code == 200 }?.body ?: return emptyList()
        return GitHubReleaseParser.parseDiscoveredGlassesRepos(body, owner, existingKeys)
    }

    private fun checkSingleRepo(spec: PublishedAppSpec, token: String?): AppUpdateEntry {
        val effectivePkgName = spec.packageName ?: prefs.getString(discoveredPkgKeyFor(spec.repoKey), null)
        val effectiveSpec = spec.copy(packageName = effectivePkgName)
        val installedInfo = inspectInstalledApk(effectivePkgName)
        val installed = installedInfo.isInstalled
        val installedUpdatedMs = installedInfo.lastUpdateMs
        val versionName = installedInfo.versionName
        val versionCode = installedInfo.versionCode

        // 1. Check latest GitHub Release
        val releaseResp = fetchGitHubJson(
            "https://api.github.com/repos/${spec.owner}/${spec.repo}/releases/latest",
            token
        )
        val releaseArtifact = if (releaseResp?.code == 200) {
            GitHubReleaseParser.parseLatestReleaseApk(releaseResp.body)
        } else {
            null
        }

        // 2. Check tracked dist/ directory for APK
        val distResp = fetchGitHubJson(
            "https://api.github.com/repos/${spec.owner}/${spec.repo}/contents/${spec.preferredApkDir}",
            token
        )

        var distArtifact: RemoteApkArtifact? = null
        if (distResp?.code == 200) {
            val listing = GitHubReleaseParser.parseDistDirectoryApk(distResp.body)
            if (listing != null) {
                val commitResp = fetchGitHubJson(
                    "https://api.github.com/repos/${spec.owner}/${spec.repo}/commits?path=${listing.path}&per_page=1",
                    token
                )
                val commit = if (commitResp?.code == 200) {
                    GitHubReleaseParser.parseLatestCommit(commitResp.body)
                } else {
                    null
                }
                val shortSha = (commit?.sha ?: listing.sha).take(7)
                val effectiveDownloadUrl = if (token.isNullOrBlank() && listing.downloadUrl.isNotBlank()) {
                    listing.downloadUrl
                } else {
                    // Contents API raw download works seamlessly with Bearer PAT for private repos
                    "https://api.github.com/repos/${spec.owner}/${spec.repo}/contents/${listing.path}"
                }
                distArtifact = RemoteApkArtifact(
                    source = ArtifactSource.DIST_BRANCH,
                    fileName = listing.fileName,
                    downloadUrl = effectiveDownloadUrl,
                    versionTagOrSha = "${listing.sha}:${commit?.sha.orEmpty()}",
                    shortVersionLabel = "main@$shortSha",
                    sizeBytes = listing.sizeBytes,
                    updatedAtEpochMs = commit?.epochMs ?: 0L,
                    updatedAtIso = commit?.dateIso.orEmpty(),
                    gitBlobSha = listing.sha,
                    releaseNotes = commit?.message?.ifBlank { null },
                    isApiAssetDownload = !token.isNullOrBlank() || listing.downloadUrl.isBlank()
                )
            }
        }

        val newest = GitHubReleaseParser.pickNewestArtifact(releaseArtifact, distArtifact)

        // Distinguish private repo (404/401/403 without token) vs truly missing APK
        if (newest == null) {
            val repoCheck = fetchGitHubJson("https://api.github.com/repos/${spec.owner}/${spec.repo}", token)
            return when {
                repoCheck == null -> AppUpdateEntry(
                    spec = effectiveSpec,
                    status = AppUpdateStatus.ERROR,
                    isInstalled = installed,
                    installedVersionName = versionName,
                    installedVersionCode = versionCode,
                    installedApkSizeBytes = installedInfo.apkSizeBytes,
                    installedApkGitBlobSha = installedInfo.gitBlobSha,
                    installedLastUpdateMs = installedUpdatedMs,
                    statusDetail = "Network error checking GitHub"
                )
                repoCheck.code == 401 || repoCheck.code == 403 || (repoCheck.code == 404 && token.isNullOrBlank()) -> AppUpdateEntry(
                    spec = effectiveSpec,
                    status = AppUpdateStatus.AUTH_REQUIRED,
                    isInstalled = installed,
                    installedVersionName = versionName,
                    installedVersionCode = versionCode,
                    installedApkSizeBytes = installedInfo.apkSizeBytes,
                    installedApkGitBlobSha = installedInfo.gitBlobSha,
                    installedLastUpdateMs = installedUpdatedMs,
                    statusDetail = "Private repo — add GitHub token in Settings to check & pull"
                )
                repoCheck.code == 404 -> AppUpdateEntry(
                    spec = effectiveSpec,
                    status = AppUpdateStatus.ERROR,
                    isInstalled = installed,
                    installedVersionName = versionName,
                    installedVersionCode = versionCode,
                    installedApkSizeBytes = installedInfo.apkSizeBytes,
                    installedApkGitBlobSha = installedInfo.gitBlobSha,
                    installedLastUpdateMs = installedUpdatedMs,
                    statusDetail = "Repository not found (${spec.owner}/${spec.repo})"
                )
                else -> AppUpdateEntry(
                    spec = effectiveSpec,
                    status = AppUpdateStatus.NO_APK_PUBLISHED,
                    isInstalled = installed,
                    installedVersionName = versionName,
                    installedVersionCode = versionCode,
                    installedApkSizeBytes = installedInfo.apkSizeBytes,
                    installedApkGitBlobSha = installedInfo.gitBlobSha,
                    installedLastUpdateMs = installedUpdatedMs,
                    statusDetail = "No APK found in dist/ or GitHub Releases yet"
                )
            }
        }

        val recordedId = prefs.getString(prefKeyFor(spec.repoKey), null)
        val status = GitHubReleaseParser.evaluateUpdateStatus(
            isInstalled = installed,
            installedVersionName = versionName,
            installedApkSizeBytes = installedInfo.apkSizeBytes,
            installedApkGitBlobSha = installedInfo.gitBlobSha,
            installedLastUpdateMs = installedUpdatedMs,
            lastRecordedRemoteId = recordedId,
            remote = newest
        )

        if (status == AppUpdateStatus.UP_TO_DATE) {
            prefs.edit().putString(prefKeyFor(spec.repoKey), newest.versionTagOrSha).apply()
        }

        return AppUpdateEntry(
            spec = effectiveSpec,
            status = status,
            isInstalled = installed,
            installedVersionName = versionName,
            installedVersionCode = versionCode,
            installedApkSizeBytes = installedInfo.apkSizeBytes,
            installedApkGitBlobSha = installedInfo.gitBlobSha,
            installedLastUpdateMs = installedUpdatedMs,
            remoteArtifact = newest,
            statusDetail = buildStatusDetail(status, newest, versionName)
        )
    }

    private fun buildStatusDetail(
        status: AppUpdateStatus,
        newest: RemoteApkArtifact,
        installedVersionName: String?
    ): String {
        val sizeMb = if (newest.sizeBytes > 0) {
            String.format(Locale.US, "%.1f MB", newest.sizeBytes / (1024.0 * 1024.0))
        } else {
            ""
        }
        return when (status) {
            AppUpdateStatus.UPDATE_AVAILABLE -> buildString {
                append("Update ready: ${newest.shortVersionLabel}")
                if (sizeMb.isNotEmpty()) append(" ($sizeMb)")
                newest.releaseNotes?.let { append(" — ${it.take(64)}") }
            }
            AppUpdateStatus.NOT_INSTALLED -> buildString {
                append("Not installed on phone • ${newest.shortVersionLabel}")
                if (sizeMb.isNotEmpty()) append(" ($sizeMb)")
            }
            AppUpdateStatus.UP_TO_DATE -> buildString {
                append("Up to date (${newest.shortVersionLabel}")
                if (!installedVersionName.isNullOrBlank()) append(", v$installedVersionName")
                append(")")
            }
            else -> newest.shortVersionLabel
        }
    }

    /**
     * Downloads the latest published APK for [repoKey] to the phone's `updates/` folder
     * and returns the local [File] ready for Android's Package Installer.
     */
    suspend fun downloadLatestApk(repoKey: String): Result<File> = withContext(Dispatchers.IO) {
        val current = _state.value.entries.firstOrNull { it.spec.repoKey == repoKey }
            ?: return@withContext Result.failure(IllegalArgumentException("Unknown app: $repoKey"))

        val token = settingsProvider().githubToken.trim().ifBlank { null }
        val entry = if (current.remoteArtifact == null) {
            checkSingleRepo(current.spec, token).also { updateSingleEntry(it) }
        } else {
            current
        }

        val artifact = entry.remoteArtifact
            ?: return@withContext Result.failure(
                IllegalStateException(entry.statusDetail)
            )

        updateSingleEntry(
            entry.copy(
                status = AppUpdateStatus.DOWNLOADING,
                downloadProgress = 0f,
                downloadedBytes = 0L,
                statusDetail = "Downloading ${artifact.fileName}..."
            )
        )

        runCatching {
            val updatesDir = File(appContext.getExternalFilesDir(null) ?: appContext.cacheDir, "updates")
            if (!updatesDir.exists()) updatesDir.mkdirs()

            val safeName = artifact.fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val targetFile = File(updatesDir, safeName)
            val tempFile = File(updatesDir, "$safeName.part")
            if (tempFile.exists()) tempFile.delete()

            val reqBuilder = Request.Builder()
                .url(artifact.downloadUrl)
                .header("User-Agent", USER_AGENT)
                .header("X-GitHub-Api-Version", "2022-11-28")

            if (!token.isNullOrBlank()) {
                reqBuilder.header("Authorization", "Bearer $token")
            }
            if (artifact.isApiAssetDownload) {
                val acceptHeader = if (artifact.source == ArtifactSource.GITHUB_RELEASE) {
                    "application/octet-stream"
                } else {
                    "application/vnd.github.raw+json"
                }
                reqBuilder.header("Accept", acceptHeader)
            }

            downloadClient.newCall(reqBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("Download failed (HTTP ${response.code})")
                }
                val body = response.body ?: throw IOException("Empty response body")
                val totalBytes = body.contentLength().takeIf { it > 0 } ?: artifact.sizeBytes
                var downloaded = 0L
                var lastUiUpdateMs = 0L

                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(32 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloaded += read

                            val now = System.currentTimeMillis()
                            if (now - lastUiUpdateMs >= 200L) {
                                lastUiUpdateMs = now
                                val progress = if (totalBytes > 0) {
                                    (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                                } else {
                                    0f
                                }
                                val mbDown = downloaded / (1024.0 * 1024.0)
                                val mbTot = totalBytes / (1024.0 * 1024.0)
                                val label = if (totalBytes > 0) {
                                    String.format(Locale.US, "Downloading %.1f / %.1f MB", mbDown, mbTot)
                                } else {
                                    String.format(Locale.US, "Downloading %.1f MB", mbDown)
                                }
                                updateSingleEntry(
                                    entry.copy(
                                        status = AppUpdateStatus.DOWNLOADING,
                                        downloadProgress = progress,
                                        downloadedBytes = downloaded,
                                        statusDetail = label
                                    )
                                )
                            }
                        }
                        output.flush()
                    }
                }

                // Verify APK starts with ZIP magic bytes ('P', 'K')
                val header = ByteArray(2)
                tempFile.inputStream().use { it.read(header) }
                if (header[0] != 'P'.code.toByte() || header[1] != 'K'.code.toByte()) {
                    tempFile.delete()
                    throw IOException("Downloaded file is not a valid APK (check GitHub token / LFS pointer).")
                }

                if (targetFile.exists()) targetFile.delete()
                if (!tempFile.renameTo(targetFile)) {
                    tempFile.copyTo(targetFile, overwrite = true)
                    tempFile.delete()
                }
            }

            // Extract packageName from downloaded APK so even newly discovered repos get exact install verification
            val archivePkgName = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    appContext.packageManager.getPackageArchiveInfo(
                        targetFile.absolutePath,
                        PackageManager.PackageInfoFlags.of(0L)
                    )?.packageName
                } else {
                    @Suppress("DEPRECATION")
                    appContext.packageManager.getPackageArchiveInfo(targetFile.absolutePath, 0)?.packageName
                }
            }.getOrNull()

            if (!archivePkgName.isNullOrBlank() && entry.spec.packageName.isNullOrBlank()) {
                prefs.edit().putString(discoveredPkgKeyFor(entry.spec.repoKey), archivePkgName).apply()
            }

            updateSingleEntry(
                entry.copy(
                    spec = entry.spec.copy(packageName = entry.spec.packageName ?: archivePkgName),
                    status = AppUpdateStatus.DOWNLOADED,
                    downloadProgress = 1f,
                    downloadedBytes = targetFile.length(),
                    localApkPath = targetFile.absolutePath,
                    statusDetail = "Downloaded ${targetFile.name} — ready to install"
                )
            )
            targetFile
        }.onFailure { err ->
            Log.e(TAG, "APK download failed for ${entry.spec.repoKey}", err)
            updateSingleEntry(
                entry.copy(
                    status = AppUpdateStatus.ERROR,
                    downloadProgress = 0f,
                    statusDetail = err.message ?: "Download failed"
                )
            )
        }
    }

    fun canInstallPackages(): Boolean {
        return appContext.packageManager.canRequestPackageInstalls()
    }

    fun buildInstallUnknownAppsSettingsIntent(): Intent {
        return Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${appContext.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /**
     * Launches Android's system Package Installer for a downloaded APK using our FileProvider.
     * Returns false if the user still needs to grant "Install unknown apps" permission first.
     */
    fun launchApkInstaller(apkFile: File): Boolean {
        if (!canInstallPackages()) {
            appContext.startActivity(buildInstallUnknownAppsSettingsIntent())
            return false
        }

        val contentUri = FileProvider.getUriForFile(
            appContext,
            "${appContext.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(installIntent)
        return true
    }

    private data class HttpResp(val code: Int, val body: String)

    private fun fetchGitHubJson(url: String, token: String?): HttpResp? {
        return runCatching {
            val builder = Request.Builder()
                .url(url)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", USER_AGENT)
            if (!token.isNullOrBlank()) {
                builder.header("Authorization", "Bearer $token")
            }
            apiClient.newCall(builder.build()).execute().use { resp ->
                HttpResp(resp.code, resp.body?.string().orEmpty())
            }
        }.getOrNull()
    }

    private fun queryInstalledPackage(packageName: String?): PackageInfo? {
        if (packageName.isNullOrBlank()) return null
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.packageManager.getPackageInfo(
                    packageName,
                    PackageManager.PackageInfoFlags.of(0L)
                )
            } else {
                @Suppress("DEPRECATION")
                appContext.packageManager.getPackageInfo(packageName, 0)
            }
        }.getOrNull()
    }

    private fun versionCodeOf(info: PackageInfo): Long {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode
        else @Suppress("DEPRECATION") info.versionCode.toLong()
    }

    private fun updateSingleEntry(updated: AppUpdateEntry) {
        _state.update { cur ->
            val replaced = cur.entries.map { if (it.spec.repoKey == updated.spec.repoKey) updated else it }
            val finalList = if (replaced.any { it.spec.repoKey == updated.spec.repoKey }) replaced else replaced + updated
            cur.copy(entries = finalList)
        }
    }

    private data class InstalledApkInfo(
        val isInstalled: Boolean = false,
        val versionName: String? = null,
        val versionCode: Long? = null,
        val apkSizeBytes: Long = 0L,
        val gitBlobSha: String? = null,
        val lastUpdateMs: Long = 0L
    )

    private fun inspectInstalledApk(packageName: String?): InstalledApkInfo {
        val pkg = queryInstalledPackage(packageName) ?: return InstalledApkInfo()
        val sourcePath = pkg.applicationInfo?.publicSourceDir
        val apkFile = sourcePath?.let { File(it) }?.takeIf { it.exists() && it.canRead() }
        val apkSize = apkFile?.length() ?: 0L
        val blobSha = if (apkFile != null && apkSize > 0L) {
            val cacheKey = "${apkFile.absolutePath}:${pkg.lastUpdateTime}:$apkSize"
            apkBlobShaCache[cacheKey] ?: computeStreamingGitBlobSha1(apkFile)?.also {
                apkBlobShaCache[cacheKey] = it
            }
        } else {
            null
        }
        return InstalledApkInfo(
            isInstalled = true,
            versionName = pkg.versionName,
            versionCode = versionCodeOf(pkg),
            apkSizeBytes = apkSize,
            gitBlobSha = blobSha,
            lastUpdateMs = pkg.lastUpdateTime
        )
    }

    /**
     * Streams `base.apk` in 64 KB chunks to compute Git's exact blob SHA-1 (`SHA-1("blob <size>\0" + bytes)`)
     * without loading the 80 MB APK into RAM.
     */
    private fun computeStreamingGitBlobSha1(file: File): String? {
        return runCatching {
            val md = MessageDigest.getInstance("SHA-1")
            val header = "blob ${file.length()}\u0000".toByteArray(Charsets.UTF_8)
            md.update(header)
            val buf = ByteArray(64 * 1024)
            FileInputStream(file).use { input ->
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    md.update(buf, 0, read)
                }
            }
            md.digest().joinToString("") { "%02x".format(it) }
        }.getOrNull()
    }

    private fun prefKeyFor(repoKey: String) = "last_installed_sha_$repoKey"

    private fun discoveredPkgKeyFor(repoKey: String) = "discovered_pkg_$repoKey"

    companion object {
        private const val TAG = "AppUpdateManager"
        private const val PREFS_NAME = "meta_glasses_hub_updates"
        private const val USER_AGENT = "MetaGlassesHub-Android/1.0"
        const val DEFAULT_GITHUB_OWNER = "mattalter2024"
    }
}
