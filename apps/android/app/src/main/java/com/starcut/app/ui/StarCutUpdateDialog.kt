package com.starcut.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.oxtelemetry.sdk.OxTelemetry
import com.starcut.app.BuildConfig
import com.starcut.app.picker.formatSizeShort
import com.starcut.app.update.StarCutApkDownloadResult
import com.starcut.app.update.StarCutInstallLaunchResult
import com.starcut.app.update.StarCutReleaseManifest
import com.starcut.app.update.StarCutUpdater
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

@Composable
internal fun StarCutUpdateDialog(
    manifest: StarCutReleaseManifest,
    onDismissLater: () -> Unit,
    onToast: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var downloading by remember(manifest.versionCode) { mutableStateOf(false) }
    var progressPct by remember(manifest.versionCode) { mutableIntStateOf(0) }
    var downloadedBytes by remember(manifest.versionCode) { mutableLongStateOf(0L) }
    var verifiedApk by remember(manifest.versionCode) { mutableStateOf<File?>(null) }
    var needsInstallPerm by remember(manifest.versionCode) { mutableStateOf(false) }
    var errorMsg by remember(manifest.versionCode) { mutableStateOf<String?>(null) }
    var downloadJob by remember(manifest.versionCode) { mutableStateOf<Job?>(null) }

    LaunchedEffect(manifest.versionCode) {
        OxTelemetry.track("update_dialog_shown", mapOf("target_version" to manifest.version))
    }

    fun tryLaunchInstall(file: File) {
        when (val res = StarCutUpdater.launchApkInstall(context, file)) {
            StarCutInstallLaunchResult.Launched -> {
                needsInstallPerm = false
                errorMsg = null
                onToast("已拉起系统安装器")
            }
            StarCutInstallLaunchResult.NeedsUnknownSourcesPermission -> {
                needsInstallPerm = true
                errorMsg = null
            }
            is StarCutInstallLaunchResult.Failed -> {
                needsInstallPerm = false
                errorMsg = res.userMessage
            }
        }
    }

    fun startDownload() {
        if (downloading) return
        val existing = verifiedApk
        if (existing != null && existing.exists()) {
            tryLaunchInstall(existing)
            return
        }
        downloading = true
        progressPct = 0
        downloadedBytes = 0L
        needsInstallPerm = false
        errorMsg = null
        downloadJob = scope.launch {
            try {
                when (
                    val res = StarCutUpdater.downloadAndVerifyApk(context, manifest) { dl, _, pct ->
                        downloadedBytes = dl
                        progressPct = pct
                    }
                ) {
                    is StarCutApkDownloadResult.Verified -> {
                        downloading = false
                        verifiedApk = res.apkFile
                        tryLaunchInstall(res.apkFile)
                    }
                    is StarCutApkDownloadResult.Failed -> {
                        downloading = false
                        errorMsg = res.userMessage
                    }
                }
            } catch (_: CancellationException) {
                downloading = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = {
            if (!downloading) {
                OxTelemetry.track("update_dismissed", mapOf("target_version" to manifest.version))
                onDismissLater()
            }
        },
        containerColor = StarCutPalette.Surface,
        icon = {
            Icon(
                imageVector = Icons.Rounded.SystemUpdate,
                contentDescription = null,
                tint = StarCutPalette.StarBlue
            )
        },
        title = {
            Text(
                text = "发现新版本 v${manifest.version}",
                color = StarCutPalette.TextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = StarCutPalette.SurfaceLow,
                    border = BorderStroke(1.dp, StarCutPalette.Border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "v${BuildConfig.VERSION_NAME} → v${manifest.version}",
                            color = StarCutPalette.StarBlue,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (manifest.bytes > 0L) {
                            Text(
                                text = formatSizeShort(manifest.bytes),
                                color = StarCutPalette.TextSecondary,
                                fontSize = 12.sp
                            )
                        }
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Security,
                        contentDescription = null,
                        tint = StarCutPalette.CometGold,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "下载后自动校验 SHA-256 与官方签名证书",
                        color = StarCutPalette.TextSecondary,
                        fontSize = 12.sp
                    )
                }

                if (downloading) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        LinearProgressIndicator(
                            progress = { (progressPct / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp)),
                            color = StarCutPalette.StarBlue,
                            trackColor = StarCutPalette.SurfaceHighest
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = if (progressPct >= 100) "正在校验完整性与签名…" else "正在下载安装包…",
                                color = StarCutPalette.TextSecondary,
                                fontSize = 11.sp
                            )
                            val sizeNote = if (manifest.bytes > 0L) {
                                "${formatSizeShort(downloadedBytes)} / ${formatSizeShort(manifest.bytes)}"
                            } else {
                                "$progressPct%"
                            }
                            Text(
                                text = sizeNote,
                                color = StarCutPalette.StarBlue,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                if (verifiedApk != null && !downloading && errorMsg == null) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = StarCutPalette.StarBlueContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = StarCutPalette.Success,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = if (needsInstallPerm) {
                                    "安装包校验通过，请先允许「安装未知应用」后点击继续安装"
                                } else {
                                    "安装包已通过安全校验，可立即安装"
                                },
                                color = StarCutPalette.TextPrimary,
                                fontSize = 12.sp
                            )
                        }
                    }
                }

                if (errorMsg != null) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = StarCutPalette.DangerContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = errorMsg.orEmpty(),
                            color = StarCutPalette.Danger,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            if (!StarCutUpdater.openDownloadPage(context, manifest.releasePageUrl)) {
                                onToast("未找到可用浏览器下载链接")
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, StarCutPalette.BorderStrong),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.OpenInBrowser,
                            contentDescription = null,
                            tint = StarCutPalette.TextPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("前往浏览器下载", color = StarCutPalette.TextPrimary, fontSize = 13.sp)
                    }
                }
            }
        },
        confirmButton = {
            if (needsInstallPerm) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = { StarCutUpdater.openUnknownSourcesSettings(context) }) {
                        Text("去授权", color = StarCutPalette.CometGold)
                    }
                    Button(
                        onClick = { verifiedApk?.let(::tryLaunchInstall) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = StarCutPalette.StarBlue,
                            contentColor = StarCutPalette.StarBlueDark
                        )
                    ) {
                        Text("继续安装", fontWeight = FontWeight.SemiBold)
                    }
                }
            } else {
                Button(
                    onClick = ::startDownload,
                    enabled = !downloading,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = StarCutPalette.StarBlue,
                        contentColor = StarCutPalette.StarBlueDark
                    )
                ) {
                    Text(
                        text = when {
                            downloading -> "下载中 $progressPct%"
                            verifiedApk != null -> "立即安装"
                            else -> "立即更新"
                        },
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    if (downloading) {
                        downloadJob?.cancel()
                        downloading = false
                    } else {
                        OxTelemetry.track("update_dismissed", mapOf("target_version" to manifest.version))
                        onDismissLater()
                    }
                }
            ) {
                Text(
                    text = if (downloading) "取消下载" else "暂不更新",
                    color = StarCutPalette.TextSecondary
                )
            }
        }
    )
}
