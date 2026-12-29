package com.starcut.app

import com.starcut.app.update.StarCutUpdateEvaluation
import com.starcut.app.update.StarCutUpdateValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class StarCutUpdaterTest {

    private val validCert = "a".repeat(64)
    private val validSha = "b".repeat(64)

    private fun sampleJson(
        ok: Boolean = true,
        version: String = "0.2.0",
        versionCode: Int = 10,
        pkg: String = "com.starcut.app",
        cert: String = validCert,
        sha: String = validSha,
        bytes: Long = 50_000_000L,
        downloadUrl: String = "https://updates.example.com/apps/starcut/apk"
    ): String = """
        {
          "ok": $ok,
          "app": "starcut",
          "name": "StarCut",
          "version": "$version",
          "versionCode": $versionCode,
          "sha256": "$sha",
          "bytes": $bytes,
          "package": "$pkg",
          "certSha256": "$cert",
          "downloadUrl": "$downloadUrl",
          "releasePageUrl": "https://example.com/starcut"
        }
    """.trimIndent()

    @Test
    fun evaluatesValidNewerManifestAsUpdateAvailable() {
        val manifest = StarCutUpdateValidator.parseManifest(sampleJson())
        val eval = StarCutUpdateValidator.evaluate(
            manifest = manifest,
            currentVersionCode = 7,
            expectedPackageName = "com.starcut.app",
            expectedCertSha256 = validCert
        )
        assertTrue(eval is StarCutUpdateEvaluation.UpdateAvailable)
        assertEquals("0.2.0", (eval as StarCutUpdateEvaluation.UpdateAvailable).manifest.version)
    }

    @Test
    fun evaluatesSameOrOlderVersionAsUpToDate() {
        val manifest = StarCutUpdateValidator.parseManifest(sampleJson(versionCode = 7))
        val eval = StarCutUpdateValidator.evaluate(
            manifest = manifest,
            currentVersionCode = 7,
            expectedPackageName = "com.starcut.app",
            expectedCertSha256 = validCert
        )
        assertEquals(StarCutUpdateEvaluation.UpToDate, eval)
    }

    @Test
    fun rejectsPackageCertAndHttpTampering() {
        val badPkg = StarCutUpdateValidator.parseManifest(sampleJson(pkg = "com.evil.fake"))
        val pkgEval = StarCutUpdateValidator.evaluate(badPkg, 7, "com.starcut.app", validCert)
        assertTrue(pkgEval is StarCutUpdateEvaluation.Rejected)
        assertEquals("package_mismatch", (pkgEval as StarCutUpdateEvaluation.Rejected).reason)

        val badCert = StarCutUpdateValidator.parseManifest(sampleJson(cert = "c".repeat(64)))
        val certEval = StarCutUpdateValidator.evaluate(badCert, 7, "com.starcut.app", validCert)
        assertTrue(certEval is StarCutUpdateEvaluation.Rejected)
        assertEquals("cert_mismatch", (certEval as StarCutUpdateEvaluation.Rejected).reason)

        val httpUrl = StarCutUpdateValidator.parseManifest(sampleJson(downloadUrl = "http://insecure.example.com/app.apk"))
        val urlEval = StarCutUpdateValidator.evaluate(httpUrl, 7, "com.starcut.app", validCert)
        assertTrue(urlEval is StarCutUpdateEvaluation.Rejected)
        assertEquals("invalid_manifest", (urlEval as StarCutUpdateEvaluation.Rejected).reason)
    }

    @Test
    fun verifiesFileSha256AndArchiveMetadataStrictly() {
        val tmp = File.createTempFile("starcut_upd_test", ".bin")
        try {
            tmp.writeBytes("starcut-release-payload".toByteArray())
            val expected = StarCutUpdateValidator.sha256Hex("starcut-release-payload".toByteArray())
            assertTrue(StarCutUpdateValidator.verifyFileSha256(tmp, expected))
            assertFalse(StarCutUpdateValidator.verifyFileSha256(tmp, "0".repeat(64)))
        } finally {
            tmp.delete()
        }

        val ok = StarCutUpdateValidator.verifyArchiveMetadata(
            archivePackageName = "com.starcut.app",
            signingCertSha256s = listOf(validCert.uppercase()),
            expectedPackageName = "com.starcut.app",
            expectedCertSha256 = validCert,
            archiveVersionCode = 10L,
            minVersionCode = 10L,
            hasMultipleSigners = false
        )
        assertTrue(ok.isSuccess)

        val downgrade = StarCutUpdateValidator.verifyArchiveMetadata(
            archivePackageName = "com.starcut.app",
            signingCertSha256s = listOf(validCert),
            expectedPackageName = "com.starcut.app",
            expectedCertSha256 = validCert,
            archiveVersionCode = 6L,
            minVersionCode = 10L,
            hasMultipleSigners = false
        )
        assertEquals("archive_version_downgrade", downgrade.exceptionOrNull()?.message)

        val multi = StarCutUpdateValidator.verifyArchiveMetadata(
            archivePackageName = "com.starcut.app",
            signingCertSha256s = listOf(validCert, validCert),
            expectedPackageName = "com.starcut.app",
            expectedCertSha256 = validCert,
            archiveVersionCode = 10L,
            minVersionCode = 10L,
            hasMultipleSigners = true
        )
        assertEquals("archive_multiple_signers", multi.exceptionOrNull()?.message)
    }

    @Test
    fun resolvesSafeHttpsFallbackUrl() {
        assertEquals(
            "https://example.com/releases",
            StarCutUpdateValidator.resolveFallbackUrl("https://example.com/releases", "https://fallback.example.com")
        )
        assertEquals(
            "https://fallback.example.com",
            StarCutUpdateValidator.resolveFallbackUrl("http://insecure.local", "https://fallback.example.com")
        )
    }
}
