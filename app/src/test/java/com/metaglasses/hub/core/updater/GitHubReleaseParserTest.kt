package com.metaglasses.hub.core.updater

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReleaseParserTest {

    @Test
    fun parsesGitHubReleaseApkAsset() {
        val json = """
            {
              "tag_name": "v1.2.0",
              "published_at": "2026-11-27T20:15:00Z",
              "body": "Added voice updates",
              "assets": [
                {
                  "id": 9991,
                  "name": "meta-glasses-hub-debug.apk",
                  "size": 79115151,
                  "url": "https://api.github.com/repos/mattalter2024/meta-glasses-hub/releases/assets/9991",
                  "browser_download_url": "https://github.com/mattalter2024/meta-glasses-hub/releases/download/v1.2.0/meta-glasses-hub-debug.apk"
                }
              ]
            }
        """.trimIndent()

        val artifact = GitHubReleaseParser.parseLatestReleaseApk(json)
        assertNotNull(artifact)
        assertEquals(ArtifactSource.GITHUB_RELEASE, artifact!!.source)
        assertEquals("meta-glasses-hub-debug.apk", artifact.fileName)
        assertEquals("v1.2.0", artifact.shortVersionLabel)
        assertTrue(artifact.isApiAssetDownload)
        assertTrue(artifact.updatedAtEpochMs > 0L)
    }

    @Test
    fun parsesDistDirectoryAndLatestCommit() {
        val distJson = """
            [
              {"type": "file", "name": "README.txt", "path": "dist/README.txt", "sha": "abc", "size": 100},
              {
                "type": "file",
                "name": "meta-glasses-hub-debug.apk",
                "path": "dist/meta-glasses-hub-debug.apk",
                "sha": "deadbeef1234",
                "size": 79115151,
                "download_url": "https://raw.githubusercontent.com/mattalter2024/meta-glasses-hub/main/dist/meta-glasses-hub-debug.apk"
              }
            ]
        """.trimIndent()

        val listing = GitHubReleaseParser.parseDistDirectoryApk(distJson)
        assertNotNull(listing)
        assertEquals("meta-glasses-hub-debug.apk", listing!!.fileName)
        assertEquals("deadbeef1234", listing.sha)

        val commitsJson = """
            [
              {
                "sha": "9ecea8d111222333",
                "commit": {
                  "message": "Initial build\nMore details",
                  "committer": {"date": "2026-11-27T20:26:54Z"}
                }
              }
            ]
        """.trimIndent()
        val commit = GitHubReleaseParser.parseLatestCommit(commitsJson)
        assertNotNull(commit)
        assertEquals("9ecea8d111222333", commit!!.sha)
        assertEquals("Initial build", commit.message)
        assertTrue(commit.epochMs > 0L)
    }

    @Test
    fun picksNewestArtifactBetweenReleaseAndDist() {
        val olderRelease = RemoteApkArtifact(
            source = ArtifactSource.GITHUB_RELEASE,
            fileName = "v1.apk",
            downloadUrl = "https://example.com/v1.apk",
            versionTagOrSha = "v1:1",
            shortVersionLabel = "v1",
            sizeBytes = 100,
            updatedAtEpochMs = 1_000_000L,
            updatedAtIso = "2026-11-26T00:00:00Z"
        )
        val newerDist = RemoteApkArtifact(
            source = ArtifactSource.DIST_BRANCH,
            fileName = "debug.apk",
            downloadUrl = "https://example.com/debug.apk",
            versionTagOrSha = "sha2:commit2",
            shortVersionLabel = "main@commit2",
            sizeBytes = 200,
            updatedAtEpochMs = 2_000_000L,
            updatedAtIso = "2026-11-27T00:00:00Z"
        )
        assertEquals(newerDist, GitHubReleaseParser.pickNewestArtifact(olderRelease, newerDist))
    }

    @Test
    fun evaluatesInstalledVsRemoteUpdateStatus() {
        val remoteDist = RemoteApkArtifact(
            source = ArtifactSource.DIST_BRANCH,
            fileName = "app-debug.apk",
            downloadUrl = "https://example.com/app.apk",
            versionTagOrSha = "sha_new:c2",
            shortVersionLabel = "main@c2",
            sizeBytes = 1024,
            updatedAtEpochMs = 99_999_999_999_999L, // Future clock skew!
            updatedAtIso = "",
            gitBlobSha = "f5fce3ca1cad3b96ab4207a67a8cad5e860ebf25"
        )

        // Not installed
        assertEquals(
            AppUpdateStatus.NOT_INSTALLED,
            GitHubReleaseParser.evaluateUpdateStatus(isInstalled = false, remote = remoteDist)
        )

        // Exact Git Blob SHA-1 match -> UP_TO_DATE even with extreme clock skew & no recorded prefs!
        assertEquals(
            AppUpdateStatus.UP_TO_DATE,
            GitHubReleaseParser.evaluateUpdateStatus(
                isInstalled = true,
                installedVersionName = "1.0.5",
                installedApkSizeBytes = 1024,
                installedApkGitBlobSha = "f5fce3ca1cad3b96ab4207a67a8cad5e860ebf25",
                installedLastUpdateMs = 1_000L,
                lastRecordedRemoteId = null,
                remote = remoteDist
            )
        )

        // Different Git Blob SHA-1 -> UPDATE_AVAILABLE even if recorded prefs claimed old match
        assertEquals(
            AppUpdateStatus.UPDATE_AVAILABLE,
            GitHubReleaseParser.evaluateUpdateStatus(
                isInstalled = true,
                installedVersionName = "1.0.5",
                installedApkSizeBytes = 1024,
                installedApkGitBlobSha = "0000000000000000000000000000000000000000",
                installedLastUpdateMs = 99_999_999_999_999L,
                lastRecordedRemoteId = "sha_new:c2",
                remote = remoteDist
            )
        )

        // GitHub Release with matching tag & size -> UP_TO_DATE even with clock skew
        val remoteRelease = RemoteApkArtifact(
            source = ArtifactSource.GITHUB_RELEASE,
            fileName = "gemini-vision-debug.apk",
            downloadUrl = "https://example.com/rel.apk",
            versionTagOrSha = "v1.0.5:99",
            shortVersionLabel = "v1.0.5",
            sizeBytes = 84_820_852L,
            updatedAtEpochMs = 99_999_999_999_999L,
            updatedAtIso = "",
            releaseTag = "v1.0.5"
        )
        assertEquals(
            AppUpdateStatus.UP_TO_DATE,
            GitHubReleaseParser.evaluateUpdateStatus(
                isInstalled = true,
                installedVersionName = "1.0.5",
                installedApkSizeBytes = 84_820_852L,
                installedLastUpdateMs = 1_000L,
                remote = remoteRelease
            )
        )

        // Newer release tag -> UPDATE_AVAILABLE
        val newerRelease = remoteRelease.copy(releaseTag = "v1.0.6", shortVersionLabel = "v1.0.6")
        assertEquals(
            AppUpdateStatus.UPDATE_AVAILABLE,
            GitHubReleaseParser.evaluateUpdateStatus(
                isInstalled = true,
                installedVersionName = "1.0.5",
                installedApkSizeBytes = 84_820_852L,
                remote = newerRelease
            )
        )

        // Canonical git blob sha1 check ("hello" -> b6fc4c620b67d95f953a5c1c1230aaab5db5a1b0)
        assertEquals(
            "b6fc4c620b67d95f953a5c1c1230aaab5db5a1b0",
            GitHubReleaseParser.computeGitBlobSha1("hello".toByteArray())
        )
    }

    @Test
    fun discoversFutureMetaGlassesRepos() {
        val reposJson = """
            [
              {"name": "meta-glasses-hub", "description": "Hub", "owner": {"login": "mattalter2024"}},
              {"name": "meta-voice-notes", "description": "Voice memo app for Ray-Ban Meta glasses", "owner": {"login": "mattalter2024"}},
              {"name": "Powershell", "description": "Scripts", "owner": {"login": "mattalter2024"}}
            ]
        """.trimIndent()

        val found = GitHubReleaseParser.parseDiscoveredGlassesRepos(
            reposJson = reposJson,
            ownerFilter = "mattalter2024",
            existingRepoKeys = setOf("mattalter2024/meta-glasses-hub")
        )
        assertEquals(1, found.size)
        assertEquals("meta-voice-notes", found.first().repo)
        assertEquals("Meta Voice Notes", found.first().displayName)
    }
}
