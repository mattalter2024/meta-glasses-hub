package com.metaglasses.hub.core.updater

data class PublishedAppSpec(
    val id: String,
    val displayName: String,
    val owner: String,
    val repo: String,
    val packageName: String? = null,
    val preferredApkDir: String = "dist",
    val isSelf: Boolean = false,
    val isDiscovered: Boolean = false
) {
    val repoKey: String get() = "$owner/$repo".lowercase()
}

enum class ArtifactSource(val label: String) {
    GITHUB_RELEASE("GitHub Release"),
    DIST_BRANCH("dist/ APK on branch")
}

data class RemoteApkArtifact(
    val source: ArtifactSource,
    val fileName: String,
    val downloadUrl: String,
    val versionTagOrSha: String,
    val shortVersionLabel: String,
    val sizeBytes: Long,
    val updatedAtEpochMs: Long,
    val updatedAtIso: String,
    val gitBlobSha: String? = null,
    val releaseTag: String? = null,
    val releaseNotes: String? = null,
    val isApiAssetDownload: Boolean = false
)

enum class AppUpdateStatus {
    IDLE,
    CHECKING,
    UP_TO_DATE,
    UPDATE_AVAILABLE,
    NOT_INSTALLED,
    NO_APK_PUBLISHED,
    AUTH_REQUIRED,
    DOWNLOADING,
    DOWNLOADED,
    ERROR
}

data class AppUpdateEntry(
    val spec: PublishedAppSpec,
    val status: AppUpdateStatus = AppUpdateStatus.IDLE,
    val isInstalled: Boolean = false,
    val installedVersionName: String? = null,
    val installedVersionCode: Long? = null,
    val installedApkSizeBytes: Long = 0L,
    val installedApkGitBlobSha: String? = null,
    val installedLastUpdateMs: Long = 0L,
    val remoteArtifact: RemoteApkArtifact? = null,
    val downloadProgress: Float = 0f,
    val downloadedBytes: Long = 0L,
    val localApkPath: String? = null,
    val statusDetail: String = "Tap Check Updates to inspect GitHub"
)

data class HubUpdatesState(
    val isCheckingAll: Boolean = false,
    val lastCheckedTimeLabel: String? = null,
    val entries: List<AppUpdateEntry> = emptyList(),
    val summaryMessage: String? = null
) {
    val availableUpdateCount: Int
        get() = entries.count { it.status == AppUpdateStatus.UPDATE_AVAILABLE }

    val installableCount: Int
        get() = entries.count {
            it.status == AppUpdateStatus.UPDATE_AVAILABLE ||
                it.status == AppUpdateStatus.NOT_INSTALLED ||
                it.status == AppUpdateStatus.DOWNLOADED
        }
}
