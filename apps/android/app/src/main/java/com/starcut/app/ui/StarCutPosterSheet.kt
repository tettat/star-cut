package com.starcut.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.oxtelemetry.sdk.OxTelemetry
import com.starcut.app.model.StackResult
import com.starcut.app.poster.StarCutExifSummary
import com.starcut.app.poster.StarCutPosterData
import com.starcut.app.poster.StarCutPosterRenderer
import com.starcut.app.poster.StarCutPosterShareHelper
import com.starcut.app.poster.StarCutPosterStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StarCutPosterSheet(
    result: StackResult,
    onShareRawImage: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var posterStyle by remember { mutableStateOf(StarCutPosterStyle.OBSIDIAN) }
    var headlineIndex by remember(result.jobId) { mutableIntStateOf(0) }
    var exifSummary by remember(result.firstFrameUri) { mutableStateOf(StarCutExifSummary()) }
    var renderedBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var isRendering by remember { mutableStateOf(true) }
    var isSaving by remember { mutableStateOf(false) }
    var isSharing by remember { mutableStateOf(false) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(result.jobId) {
        OxTelemetry.track("poster_opened", mapOf("frames" to result.usedFrames, "mode" to result.stackMode.name))
    }

    LaunchedEffect(result.firstFrameUri) {
        exifSummary = withContext(Dispatchers.IO) {
            StarCutPosterRenderer.extractCameraExifSummary(context, result.firstFrameUri)
        }
    }

    val posterData = remember(result, exifSummary) {
        StarCutPosterData.fromResult(result, exifSummary)
    }

    LaunchedEffect(posterData, posterStyle, headlineIndex) {
        isRendering = true
        statusBanner = null
        errorMessage = null
        val renderResult = runCatching {
            withContext(Dispatchers.Default) {
                StarCutPosterRenderer.renderPoster(context, posterData, posterStyle, headlineIndex)
            }
        }
        renderResult.onSuccess { nextBitmap ->
            renderedBitmap = nextBitmap
            isRendering = false
        }.onFailure { err ->
            if (err is CancellationException) throw err
            isRendering = false
            errorMessage = "海报渲染失败，请重试"
        }
    }

    // Let GC collect superseded bitmaps safely after Compose draw passes complete.

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = StarCutPalette.SurfaceLow,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "星轨分享海报",
                        color = StarCutPalette.TextPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "1080 × 1440 高清画框 · 附带扫码下载二维码",
                        color = StarCutPalette.TextSecondary,
                        fontSize = 12.sp
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = StarCutPalette.TextSecondary)
                }
            }

            // 3:4 Crisp Poster Preview Frame
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = StarCutPalette.BgDeep,
                border = BorderStroke(1.dp, StarCutPalette.BorderStrong),
                shadowElevation = 8.dp,
                modifier = Modifier
                    .fillMaxWidth(0.84f)
                    .aspectRatio(3f / 4f)
            ) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    val bmp = renderedBitmap
                    if (bmp != null && !bmp.isRecycled) {
                        val imageBitmap = remember(bmp) { bmp.asImageBitmap() }
                        Image(
                            bitmap = imageBitmap,
                            contentDescription = "星轨海报预览",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(18.dp))
                        )
                    }
                    if (isRendering) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(StarCutPalette.BgDeep.copy(alpha = 0.55f)),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(color = StarCutPalette.StarBlue, strokeWidth = 2.5.dp)
                        }
                    }
                }
            }

            // Style & Caption Toolbar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StarCutPosterStyle.entries.forEach { style ->
                    val selected = posterStyle == style
                    FilterChip(
                        selected = selected,
                        onClick = {
                            if (!selected) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                posterStyle = style
                            }
                        },
                        label = { Text(style.label, fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = StarCutPalette.Surface,
                            labelColor = StarCutPalette.TextSecondary,
                            selectedContainerColor = StarCutPalette.StarBlueContainer,
                            selectedLabelColor = StarCutPalette.StarBlue
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = selected,
                            borderColor = StarCutPalette.Border,
                            selectedBorderColor = StarCutPalette.StarBlue
                        )
                    )
                }

                OutlinedButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        headlineIndex = (headlineIndex + 1) % posterData.headlines.size
                    },
                    enabled = !isRendering && !isSaving && !isSharing,
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.dp, StarCutPalette.BorderStrong)
                ) {
                    Icon(
                        Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = StarCutPalette.CometGold,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = "换文案 (${headlineIndex + 1}/${posterData.headlines.size})",
                        color = StarCutPalette.TextPrimary,
                        fontSize = 12.sp
                    )
                }
            }

            if (statusBanner != null) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = StarCutPalette.StarBlueContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = StarCutPalette.Success,
                            modifier = Modifier.size(17.dp)
                        )
                        Text(
                            text = statusBanner.orEmpty(),
                            color = StarCutPalette.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            if (errorMessage != null) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = StarCutPalette.DangerContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = errorMessage.orEmpty(),
                        color = StarCutPalette.Danger,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                    )
                }
            }

            // Primary Save + Share Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        val bmp = renderedBitmap ?: return@OutlinedButton
                        if (isSaving || bmp.isRecycled) return@OutlinedButton
                        isSaving = true
                        errorMessage = null
                        scope.launch {
                            val res = StarCutPosterShareHelper.savePosterToAlbum(context, bmp)
                            isSaving = false
                            res.onSuccess {
                                statusBanner = "已保存海报至相册 Pictures/StarCut"
                                OxTelemetry.track("poster_saved", mapOf("style" to posterStyle.name))
                            }.onFailure { err ->
                                errorMessage = "保存失败：${err.message ?: "请检查存储权限"}"
                            }
                        }
                    },
                    enabled = !isRendering && renderedBitmap != null && !isSaving && !isSharing,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, StarCutPalette.BorderStrong),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                ) {
                    if (isSaving) {
                        CircularProgressIndicator(color = StarCutPalette.StarBlue, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                    } else {
                        Icon(Icons.Rounded.Download, contentDescription = null, tint = StarCutPalette.TextPrimary, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("保存海报", color = StarCutPalette.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    }
                }

                Button(
                    onClick = {
                        val bmp = renderedBitmap ?: return@Button
                        if (isSharing || bmp.isRecycled) return@Button
                        isSharing = true
                        errorMessage = null
                        scope.launch {
                            val uriRes = StarCutPosterShareHelper.prepareSharedPosterUri(context, bmp)
                            isSharing = false
                            uriRes.onSuccess { uri ->
                                val launchRes = StarCutPosterShareHelper.launchSystemImageShare(context, uri, result.usedFrames)
                                launchRes.onSuccess {
                                    OxTelemetry.track("poster_shared", mapOf("style" to posterStyle.name))
                                }.onFailure {
                                    errorMessage = "调起系统分享失败，可先保存海报到相册"
                                }
                            }.onFailure { err ->
                                errorMessage = "分享准备失败：${err.message ?: "请重试"}"
                            }
                        }
                    },
                    enabled = !isRendering && renderedBitmap != null && !isSaving && !isSharing,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = StarCutPalette.StarBlue,
                        contentColor = StarCutPalette.StarBlueDark
                    ),
                    modifier = Modifier
                        .weight(1.15f)
                        .height(48.dp)
                ) {
                    if (isSharing) {
                        CircularProgressIndicator(color = StarCutPalette.StarBlueDark, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                    } else {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("分享海报", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            // Secondary Convenience Strip: Raw Image Share + Copy Download Link
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onShareRawImage) {
                    Icon(Icons.Rounded.Image, contentDescription = null, tint = StarCutPalette.TextSecondary, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("仅分享原图", color = StarCutPalette.TextSecondary, fontSize = 12.sp)
                }
                TextButton(onClick = {
                    if (StarCutPosterShareHelper.copyDownloadLink(context)) {
                        statusBanner = "已复制下载链接：${StarCutPosterData.DOWNLOAD_URL}"
                        OxTelemetry.track("poster_link_copied")
                    }
                }) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, tint = StarCutPalette.TextSecondary, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("复制下载链接", color = StarCutPalette.TextSecondary, fontSize = 12.sp)
                }
            }
        }
    }
}
