package com.ikykalok.notype

import com.ikykalok.notype.data.CrashDiagnostics
import com.ikykalok.notype.data.GitHubUpdateChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HardeningAndUpdateTests {

    @Test
    fun sanitizeDiagnosticsRedactsTokensKeysEmailsAndPaths() {
        val raw = """
            Authorization: Bearer super_secret_token_999
            Key: gsk_1234567890abcdef and sk-live99887766
            User: alice@example.com
            Path: /data/user/0/com.ikykalok.notype/files/models/secret.bin
        """.trimIndent()
        val scrubbed = CrashDiagnostics.sanitize(raw)
        assertFalse(scrubbed.contains("super_secret_token_999"))
        assertFalse(scrubbed.contains("1234567890abcdef"))
        assertFalse(scrubbed.contains("live99887766"))
        assertFalse(scrubbed.contains("alice@example.com"))
        assertFalse(scrubbed.contains("/data/user/0/"))
        assertTrue(scrubbed.contains("[REDACTED]"))
    }

    @Test
    fun updateCheckerComparesSemVerAndExtractsApkAsset() {
        assertTrue(GitHubUpdateChecker.compareSemVer("1.0.1", "1.0.0") > 0)
        assertTrue(GitHubUpdateChecker.compareSemVer("v1.1.0", "1.0.9") > 0)
        assertEquals(0, GitHubUpdateChecker.compareSemVer("v1.0.0", "1.0.0"))
        assertTrue(GitHubUpdateChecker.compareSemVer("0.9.9", "1.0.0") < 0)

        val payload = """
            {
              "tag_name": "v1.0.1",
              "name": "Notype v1.0.1",
              "body": "### Highlights\n- Faster offline VAD",
              "html_url": "https://github.com/ikykalok/Notype-App/releases/tag/v1.0.1",
              "assets": [
                {
                  "name": "Notype v1.0.1.apk",
                  "browser_download_url": "https://github.com/ikykalok/Notype-App/releases/download/v1.0.1/Notype.v1.0.1.apk"
                }
              ]
            }
        """.trimIndent()
        val parsed = GitHubUpdateChecker.parseReleaseJson(payload, "1.0.0")
        assertTrue(parsed.hasUpdate)
        assertEquals("1.0.1", parsed.latestVersion)
        assertEquals("Notype v1.0.1", parsed.releaseTitle)
        assertTrue(parsed.apkDownloadUrl!!.endsWith(".apk"))
    }
}
