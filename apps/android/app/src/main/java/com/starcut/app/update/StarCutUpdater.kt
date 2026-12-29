package com.starcut.app.update

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.oxtelemetry.sdk.OxTelemetry
import com.starcut.app.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNames
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class StarCutReleaseManifest(
    val ok: Boolean = false,
    val app: String = "",
    val name: String = "",
    val version: String = "",
    val versionCode: Int = 0,
    val sha256: String = "",
    val bytes: Long = 0L,
    @SerialName("package")
    val packageName: String = "",
    val certSha256: String = "",
    val downloadUrl: String = "",
    @JsonNames("fallbackUrl", "pageUrl", "releaseUrl")
    val releasePageUrl: String = ""
)

sealed interface StarCutUpdateEvaluation {
    data class UpdateAvailable(val manifest: StarCutReleaseManifest) : StarCutUpdateEvaluation
    data object UpToDate : StarCutUpdateEvaluation
    data class Rejected(val reason: String, val userMessage: String) : StarCutUpdateEvaluation
}

sealed interface StarCutUpdateCheckResult {
    data class Available(val manifest: StarCutReleaseManifest) : StarCutUpdateCheckResult
    data object UpToDate : StarCutUpdateCheckResult
    data class Failed(val reason: String, val userMessage: String) : StarCutUpdateCheckResult
}

sealed interface StarCutApkDownloadResult {
    data class Verified(val apkFile: File, val durationMs: Long) : StarCutApkDownloadResult
    data class Failed(val reason: String, val userMessage: String) : StarCutApkDownloadResult
}

sealed interface StarCutInstallLaunchResult {
    data object Launched : StarCutInstallLaunchResult
    data object NeedsUnknownSourcesPermission : StarCutInstallLaunchResult
    data class Failed(val userMessage: String) : StarCutInstallLaunchResult
}

/**
 * Pure-Kotlin update manifest and APK integrity validator (100% JVM unit-testable).
 */
object StarCutUpdateValidator {
    private val HEX_64 = Regex("^[a-fA-F0-9]{64}$")

    val json: Json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    fun parseManifest(rawJson: String): StarCutReleaseManifest =
        json.decodeFromString(rawJson)

    fun evaluate(
        manifest: StarCutReleaseManifest,
        currentVersionCode: Int,
        expectedPackageName: String = BuildConfig.APPLICATION_ID,
        expectedCertSha256: String = BuildConfig.STARCUT_UPDATE_CERT_SHA256
    ): StarCutUpdateEvaluation {
        if (!manifest.ok) {
            return StarCutUpdateEvaluation.Rejected("manifest_not_ok", "暂无可用更新信息")
        }
        if (manifest.packageName != expectedPackageName) {
            return StarCutUpdateEvaluation.Rejected("package_mismatch", "更新包名校验未通过，已拦截")
        }
        if (!HEX_64.matches(expectedCertSha256) || !manifest.certSha256.equals(expectedCertSha256, ignoreCase = true)) {
            return StarCutUpdateEvaluation.Rejected("cert_mismatch", "更新签名指纹校验未通过，已拦截")
        }
        if (manifest.versionCode <= currentVersionCode) {
            return StarCutUpdateEvaluation.UpToDate
        }
        if (manifest.version.isBlank() ||
            !HEX_64.matches(manifest.sha256) ||
            manifest.bytes !in 1L..StarCutUpdater.MAX_APK_BYTES ||
            !manifest.downloadUrl.startsWith("https://", ignoreCase = true)
        ) {
            return StarCutUpdateEvaluation.Rejected("invalid_manifest", "更新清单字段不完整，请前往下载页查看")
        }
        return StarCutUpdateEvaluation.UpdateAvailable(manifest)
    }

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(16 * 1024)
        FileInputStream(file).use { fis ->
            while (true) {
                val read = fis.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return bytesToHexLower(digest.digest())
    }

    fun sha256Hex(bytes: ByteArray): String =
        bytesToHexLower(MessageDigest.getInstance("SHA-256").digest(bytes))

    fun verifyFileSha256(file: File, expectedSha256: String): Boolean {
        if (!file.exists() || !file.isFile || !HEX_64.matches(expectedSha256)) return false
        return sha256Hex(file).equals(expectedSha256, ignoreCase = true)
    }

    fun isSafeHttpsUrl(rawUrl: String): Boolean =
        rawUrl.trim().startsWith("https://", ignoreCase = true)

    fun resolveFallbackUrl(manifestUrl: String, defaultDownloadUrl: String = BuildConfig.STARCUT_DOWNLOAD_URL): String {
        val m = manifestUrl.trim()
        if (isSafeHttpsUrl(m)) return m
        val d = defaultDownloadUrl.trim()
        if (isSafeHttpsUrl(d)) return d
        return ""
    }

    fun verifyArchiveMetadata(
        archivePackageName: String?,
        signingCertSha256s: List<String>,
        expectedPackageName: String = BuildConfig.APPLICATION_ID,
        expectedCertSha256: String = BuildConfig.STARCUT_UPDATE_CERT_SHA256,
        archiveVersionCode: Long? = null,
        minVersionCode: Long = 0L,
        hasMultipleSigners: Boolean = false
    ): Result<Unit> {
        if (archivePackageName != expectedPackageName) {
            return Result.failure(IllegalStateException("archive_package_mismatch"))
        }
        if (minVersionCode > 0L && (archiveVersionCode == null || archiveVersionCode < minVersionCode)) {
            return Result.failure(IllegalStateException("archive_version_downgrade"))
        }
        if (hasMultipleSigners || signingCertSha256s.size != 1) {
            return Result.failure(IllegalStateException("archive_multiple_signers"))
        }
        if (!HEX_64.matches(expectedCertSha256) || !signingCertSha256s.first().equals(expectedCertSha256, ignoreCase = true)) {
            return Result.failure(IllegalStateException("archive_cert_mismatch"))
        }
        return Result.success(Unit)
    }

    private fun bytesToHexLower(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            sb.append(String.format(Locale.US, "%02x", b))
        }
        return sb.toString()
    }
}

class StarCutUpdatePrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun lastCheckAtMs(): Long = prefs.getLong(KEY_LAST_CHECK_MS, 0L)

    fun recordCheckAttempt(nowMs: Long = System.currentTimeMillis()) {
        prefs.edit().putLong(KEY_LAST_CHECK_MS, nowMs).apply()
    }

    fun shouldAutoCheck(nowMs: Long = System.currentTimeMillis()): Boolean {
        val last = lastCheckAtMs()
        return last <= 0L || (nowMs - last) >= StarCutUpdater.AUTO_CHECK_INTERVAL_MS
    }

    fun dismissedVersionCode(): Int = prefs.getInt(KEY_DISMISSED_VERSION_CODE, 0)

    fun dismissVersion(versionCode: Int) {
        prefs.edit().putInt(KEY_DISMISSED_VERSION_CODE, versionCode).apply()
    }

    companion object {
        private const val PREFS_NAME = "starcut_update_prefs"
        private const val KEY_LAST_CHECK_MS = "last_update_check_ms"
        private const val KEY_DISMISSED_VERSION_CODE = "dismissed_version_code"
    }
}

object StarCutUpdater {
    const val AUTO_CHECK_INTERVAL_MS = 6L * 3_600_000L
    const val MAX_APK_BYTES = 160L * 1024L * 1024L

    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 12_000
    private const val DOWNLOAD_READ_TIMEOUT_MS = 20_000
    private const val MAX_MANIFEST_BYTES = 64 * 1024
    private const val MAX_REDIRECTS = 5
    private val HEX_64 = Regex("^[a-fA-F0-9]{64}$")

    val manifestUrl: String
        get() = BuildConfig.STARCUT_UPDATE_MANIFEST_URL.trim()

    val pinnedCertSha256: String
        get() = BuildConfig.STARCUT_UPDATE_CERT_SHA256.trim()

    val isUpdateCheckConfigured: Boolean
        get() = manifestUrl.startsWith("https://", ignoreCase = true) && HEX_64.matches(pinnedCertSha256)

    suspend fun checkForUpdate(
        currentVersionCode: Int = BuildConfig.VERSION_CODE,
        expectedPackageName: String = BuildConfig.APPLICATION_ID,
        source: String = "manual"
    ): StarCutUpdateCheckResult = withContext(Dispatchers.IO) {
        if (!isUpdateCheckConfigured) {
            return@withContext StarCutUpdateCheckResult.Failed(
                reason = "not_configured",
                userMessage = "当前构建未配置自动更新源"
            )
        }
        val startMs = System.currentTimeMillis()
        var conn: HttpURLConnection? = null
        val result = try {
            val url = URL(manifestUrl)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                useCaches = false
                setRequestProperty("Accept", "application/json")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                StarCutUpdateCheckResult.Failed(
                    reason = "http_$code",
                    userMessage = "检查更新失败（HTTP $code），可前往下载页查看"
                )
            } else {
                val body = readBoundedBody(conn.inputStream, MAX_MANIFEST_BYTES)
                val manifest = StarCutUpdateValidator.parseManifest(body)
                when (
                    val eval = StarCutUpdateValidator.evaluate(
                        manifest = manifest,
                        currentVersionCode = currentVersionCode,
                        expectedPackageName = expectedPackageName,
                        expectedCertSha256 = pinnedCertSha256
                    )
                ) {
                    is StarCutUpdateEvaluation.UpdateAvailable -> StarCutUpdateCheckResult.Available(eval.manifest)
                    StarCutUpdateEvaluation.UpToDate -> StarCutUpdateCheckResult.UpToDate
                    is StarCutUpdateEvaluation.Rejected -> StarCutUpdateCheckResult.Failed(eval.reason, eval.userMessage)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            StarCutUpdateCheckResult.Failed(
                reason = "network_error",
                userMessage = "网络异常，暂时无法检查更新"
            )
        } finally {
            runCatching { conn?.disconnect() }
        }

        val elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
        val outcome = when (result) {
            is StarCutUpdateCheckResult.Available -> "available"
            StarCutUpdateCheckResult.UpToDate -> "up_to_date"
            is StarCutUpdateCheckResult.Failed -> result.reason
        }
        OxTelemetry.recordPerf(
            opName = "update_check",
            durationMs = elapsedMs,
            success = result !is StarCutUpdateCheckResult.Failed,
            props = mapOf("source" to source, "outcome" to outcome)
        )
        result
    }

    suspend fun downloadAndVerifyApk(
        context: Context,
        manifest: StarCutReleaseManifest,
        onProgress: (downloadedBytes: Long, totalBytes: Long, percent: Int) -> Unit
    ): StarCutApkDownloadResult = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        OxTelemetry.track(
            "update_download_start",
            mapOf("target_version" to manifest.version, "target_code" to manifest.versionCode)
        )
        val updatesDir = File(context.cacheDir, "updates")
        if (!updatesDir.exists() && !updatesDir.mkdirs()) {
            return@withContext StarCutApkDownloadResult.Failed("cache_dir_failed", "无法创建临时下载目录")
        }

        val fileName = "starcut-${manifest.versionCode}.apk"
        updatesDir.listFiles()?.forEach { old ->
            if (old.name != fileName) {
                runCatching { old.delete() }
            }
        }

        val targetApk = File(updatesDir, fileName)
        if (targetApk.exists() && verifyDownloadedApkFile(context, targetApk, manifest).isSuccess) {
            onProgress(targetApk.length(), targetApk.length(), 100)
            val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            OxTelemetry.recordPerf("update_download", elapsed, success = true, props = mapOf("cached" to true))
            return@withContext StarCutApkDownloadResult.Verified(apkFile = targetApk, durationMs = elapsed)
        }
        runCatching { targetApk.delete() }

        val partFile = File(updatesDir, "$fileName.part")
        runCatching { partFile.delete() }

        var conn: HttpURLConnection? = null
        try {
            var currentUrl = manifest.downloadUrl
            var hops = 0
            while (true) {
                if (!currentUrl.startsWith("https://", ignoreCase = true)) {
                    return@withContext StarCutApkDownloadResult.Failed("insecure_url", "下载地址不安全，已拦截")
                }
                conn?.disconnect()
                conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = DOWNLOAD_READ_TIMEOUT_MS
                    instanceFollowRedirects = false
                    useCaches = false
                    setRequestProperty("Accept", "application/vnd.android.package-archive")
                }
                val code = conn.responseCode
                if (code in setOf(301, 302, 303, 307, 308)) {
                    if (++hops > MAX_REDIRECTS) {
                        return@withContext StarCutApkDownloadResult.Failed("too_many_redirects", "下载跳转次数过多")
                    }
                    val location = conn.getHeaderField("Location").orEmpty()
                    if (location.isBlank()) {
                        return@withContext StarCutApkDownloadResult.Failed("bad_redirect", "下载跳转地址无效")
                    }
                    currentUrl = URL(URL(currentUrl), location).toString()
                    continue
                }
                if (code !in 200..299) {
                    return@withContext StarCutApkDownloadResult.Failed("http_$code", "安装包下载失败（HTTP $code），可改用浏览器下载")
                }
                break
            }

            val activeConn = conn ?: return@withContext StarCutApkDownloadResult.Failed("conn_null", "下载连接异常")
            val contentLength = activeConn.contentLengthLong
            val expectedTotal = when {
                manifest.bytes > 0L -> manifest.bytes
                contentLength > 0L -> contentLength
                else -> -1L
            }
            if (contentLength > MAX_APK_BYTES || expectedTotal > MAX_APK_BYTES) {
                return@withContext StarCutApkDownloadResult.Failed("size_limit_exceeded", "安装包体积异常，已中止下载")
            }
            if (manifest.bytes > 0L && contentLength > 0L && contentLength != manifest.bytes) {
                return@withContext StarCutApkDownloadResult.Failed("content_length_mismatch", "安装包大小与清单不一致，已中止")
            }

            var downloaded = 0L
            var lastReportedPct = -1
            val buffer = ByteArray(16 * 1024)
            BufferedInputStream(activeConn.inputStream).use { input ->
                FileOutputStream(partFile).use { output ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n <= 0) break
                        downloaded += n
                        if (downloaded > MAX_APK_BYTES || (manifest.bytes > 0L && downloaded > manifest.bytes)) {
                            runCatching { partFile.delete() }
                            return@withContext StarCutApkDownloadResult.Failed("size_overflow", "下载体积超出声明大小，已中止")
                        }
                        output.write(buffer, 0, n)
                        val pct = if (expectedTotal > 0L) {
                            ((downloaded * 100L) / expectedTotal).toInt().coerceIn(0, 99)
                        } else {
                            0
                        }
                        if (pct != lastReportedPct) {
                            lastReportedPct = pct
                            onProgress(downloaded, expectedTotal, pct)
                        }
                    }
                    output.flush()
                }
            }

            currentCoroutineContext().ensureActive()
            if (manifest.bytes > 0L && downloaded != manifest.bytes) {
                runCatching { partFile.delete() }
                return@withContext StarCutApkDownloadResult.Failed("size_mismatch", "下载文件不完整，请重试")
            }

            onProgress(downloaded, expectedTotal.coerceAtLeast(downloaded), 100)

            val verifyResult = verifyDownloadedApkFile(context, partFile, manifest)
            if (verifyResult.isFailure) {
                val reason = verifyResult.exceptionOrNull()?.message ?: "verify_failed"
                runCatching { partFile.delete() }
                OxTelemetry.recordPerf(
                    "update_download",
                    (System.currentTimeMillis() - startMs).coerceAtLeast(0L),
                    success = false,
                    props = mapOf("reason" to reason)
                )
                val userMsg = when (reason) {
                    "sha256_mismatch" -> "安装包 SHA-256 完整性校验失败，已自动清理"
                    "archive_package_mismatch" -> "安装包应用标识不匹配，已拦截安装"
                    "archive_version_downgrade" -> "安装包版本号低于目标版本，已拦截安装"
                    "archive_multiple_signers", "archive_cert_mismatch" -> "安装包签名证书校验未通过，已拦截安装"
                    else -> "安装包安全校验未通过，已自动清理"
                }
                return@withContext StarCutApkDownloadResult.Failed(reason, userMsg)
            }

            if (!partFile.renameTo(targetApk)) {
                partFile.copyTo(targetApk, overwrite = true)
                runCatching { partFile.delete() }
            }

            val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            OxTelemetry.recordPerf("update_download", elapsed, success = true, props = mapOf("cached" to false))
            StarCutApkDownloadResult.Verified(apkFile = targetApk, durationMs = elapsed)
        } catch (cancelled: CancellationException) {
            runCatching { partFile.delete() }
            throw cancelled
        } catch (_: Throwable) {
            runCatching { partFile.delete() }
            OxTelemetry.recordPerf(
                "update_download",
                (System.currentTimeMillis() - startMs).coerceAtLeast(0L),
                success = false,
                props = mapOf("reason" to "io_error")
            )
            StarCutApkDownloadResult.Failed("download_io_error", "下载中断，请检查网络或改用浏览器下载")
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun verifyDownloadedApkFile(
        context: Context,
        apkFile: File,
        manifest: StarCutReleaseManifest
    ): Result<Unit> {
        if (manifest.bytes > 0L && apkFile.length() != manifest.bytes) {
            return Result.failure(IllegalStateException("size_mismatch"))
        }
        if (!StarCutUpdateValidator.verifyFileSha256(apkFile, manifest.sha256)) {
            return Result.failure(IllegalStateException("sha256_mismatch"))
        }
        val pkgInfo = readArchivePackageInfo(context.packageManager, apkFile.absolutePath)
            ?: return Result.failure(IllegalStateException("archive_parse_failed"))
        val signingInfo = pkgInfo.signingInfo
            ?: return Result.failure(IllegalStateException("archive_cert_mismatch"))
        val hasMulti = signingInfo.hasMultipleSigners()
        val contentSigners = signingInfo.apkContentsSigners.orEmpty()
        val certHashes = contentSigners.map { sig -> StarCutUpdateValidator.sha256Hex(sig.toByteArray()) }
        return StarCutUpdateValidator.verifyArchiveMetadata(
            archivePackageName = pkgInfo.packageName,
            signingCertSha256s = certHashes,
            expectedPackageName = BuildConfig.APPLICATION_ID,
            expectedCertSha256 = pinnedCertSha256,
            archiveVersionCode = pkgInfo.longVersionCode,
            minVersionCode = manifest.versionCode.toLong(),
            hasMultipleSigners = hasMulti
        )
    }

    private fun readArchivePackageInfo(pm: PackageManager, apkPath: String): PackageInfo? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(
                apkPath,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNING_CERTIFICATES)
        }
    }

    fun launchApkInstall(context: Context, apkFile: File): StarCutInstallLaunchResult {
        if (!apkFile.exists() || !apkFile.isFile) {
            return StarCutInstallLaunchResult.Failed("安装包文件不存在，请重新下载")
        }
        if (!context.packageManager.canRequestPackageInstalls()) {
            return StarCutInstallLaunchResult.NeedsUnknownSourcesPermission
        }
        return try {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            OxTelemetry.track("update_install_launched")
            StarCutInstallLaunchResult.Launched
        } catch (_: Throwable) {
            StarCutInstallLaunchResult.Failed("拉起系统安装器失败，可改用浏览器下载安装")
        }
    }

    fun openUnknownSourcesSettings(context: Context): Boolean {
        return runCatching {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).apply {
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun openDownloadPage(context: Context, manifestFallbackUrl: String = ""): Boolean {
        val targetUrl = StarCutUpdateValidator.resolveFallbackUrl(manifestFallbackUrl)
        if (targetUrl.isBlank()) return false
        return runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)).apply {
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(intent)
            OxTelemetry.track("update_fallback_browser")
            true
        }.getOrDefault(false)
    }

    private fun readBoundedBody(stream: java.io.InputStream, maxBytes: Int): String {
        val sb = StringBuilder()
        BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { reader ->
            val buf = CharArray(2048)
            var total = 0
            while (true) {
                val n = reader.read(buf)
                if (n <= 0) break
                val allowed = (maxBytes - total).coerceAtMost(n)
                if (allowed <= 0) break
                sb.append(buf, 0, allowed)
                total += allowed
            }
        }
        return sb.toString()
    }
}
