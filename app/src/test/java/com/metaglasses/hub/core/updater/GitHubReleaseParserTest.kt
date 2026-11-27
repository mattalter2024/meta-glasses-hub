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
        val remote = RemoteApkArtifact(
            source = ArtifactSource.DIST_BRANCH,
            fileName = "app-debug.apk",
            downloadUrl = "https://example.com/app.apk",
            versionTagOrSha = "sha_new:c2",
            shortVersionLabel = "main@c2",
            sizeBytes = 1024,
            updatedAtEpochMs = 10_000_000L,
            updatedAtIso = ""
        )

        assertEquals(
            AppUpdateStatus.NOT_INSTALLED,
            GitHubReleaseParser.evaluateUpdateStatus(false, 0L, null, remote)
        )
        assertEquals(
            AppUpdateStatus.UP_TO_DATE,
            GitHubReleaseParser.evaluateUpdateStatus(true, 10_000_000L, "sha_new:c2", remote)
        )
        assertEquals(
            AppUpdateStatus.UPDATE_AVAILABLE,
            GitHubReleaseParser.evaluateUpdateStatus(true, 10_000_000L, "sha_old:c1", remote)
        )
        assertEquals(
            AppUpdateStatus.UPDATE_AVAILABLE,
            GitHubReleaseParser.evaluateUpdateStatus(true, 1_000_000L, null, remote)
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
