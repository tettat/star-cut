package com.starcut.app.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.starcut.app.model.StackResult
import com.starcut.app.picker.formatSizeShort
import kotlin.math.max

/**
 * Full-bleed darkroom result studio with pinch-to-zoom, double-tap zoom (1x / 2.5x / 4x),
 * hold-to-compare against frame #1, and one-tap Gallery/Share export for photo & timelapse MP4.
 */
@Composable
internal fun ResultStudioScreen(
    result: StackResult,
    savingGallery: Boolean,
    savingVideo: Boolean,
    onSaveGallery: () -> Unit,
    onSaveVideo: () -> Unit,
    onOpenSharePoster: () -> Unit,
    onShareVideo: () -> Unit,
    onBackToWorkspace: () -> Unit,
    onStartNewProject: () -> Unit
) {
    BackHandler { onBackToWorkspace() }

    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var comparing by remember { mutableStateOf(false) }
    var confirmNewProject by remember { mutableStateOf(false) }

    var resultBitmap by remember(result.resultImagePath) { mutableStateOf<ImageBitmap?>(null) }
    var loadingResult by remember(result.resultImagePath) { mutableStateOf(true) }
    var compareBitmap by remember(result.compareFramePath) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(result.resultImagePath) {
        loadingResult = true
        resultBitmap = withContext(Dispatchers.IO) {
            decodeDisplayBounded(result.resultImagePath, 2400)?.asImageBitmap()
        }
        loadingResult = false
    }
    LaunchedEffect(result.compareFramePath) {
        val path = result.compareFramePath
        compareBitmap = if (path != null) {
            withContext(Dispatchers.IO) { decodeDisplayBounded(path, 1800)?.asImageBitmap() }
        } else null
    }

    Scaffold(
        containerColor = StarCutPalette.BgDeep,
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(StarCutPalette.SurfaceLow)
                    .statusBarsPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBackToWorkspace) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回调整", tint = StarCutPalette.TextPrimary)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "星轨成片",
                            color = StarCutPalette.TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "${result.width}×${result.height} · ${result.usedFrames} 帧 · 耗时 ${formatDurationShort(result.elapsedMs)}",
                            color = StarCutPalette.TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                    if (scale > 1.02f) {
                        TextButton(onClick = {
                            scale = 1f
                            offset = Offset.Zero
                        }) {
                            Text("${String.format("%.1f", scale)}× 复位", color = StarCutPalette.StarBlue, fontSize = 12.sp)
                        }
                    }
                    IconButton(onClick = onOpenSharePoster) {
                        Icon(Icons.Rounded.Share, contentDescription = "生成分享海报", tint = StarCutPalette.CometGold)
                    }
                    TextButton(onClick = {
                        if (result.savedGalleryUri == null) confirmNewProject = true else onStartNewProject()
                    }) {
                        Text("新序列", color = StarCutPalette.StarBlue, fontSize = 12.sp)
                    }
                }
                HorizontalDivider(color = StarCutPalette.Border, thickness = 0.5.dp)
            }
        },
        bottomBar = {
            Surface(
                color = StarCutPalette.SurfaceLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.navigationBarsPadding()) {
                    HorizontalDivider(color = StarCutPalette.Border, thickness = 0.5.dp)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        // Telemetry / cleanup confirmation strip
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val details = buildList {
                                add("有效 ${result.usedFrames} 帧")
                                if (result.excludedFrames > 0) add("已剔除 ${result.excludedFrames}")
                                if (result.darkFramesUsed > 0) add("暗场 ${result.darkFramesUsed}")
                                if (result.tempBytesCleaned > 0L) add("已自动清理 ${formatSizeShort(result.tempBytesCleaned)} 缓存")
                            }.joinToString(" · ")
                            Text(
                                text = details,
                                color = StarCutPalette.TextSecondary,
                                fontSize = 11.sp
                            )
                        }

                        // Primary actions
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = onBackToWorkspace,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, StarCutPalette.BorderStrong),
                                contentPadding = PaddingValues(horizontal = 10.dp),
                                modifier = Modifier
                                    .weight(0.28f)
                                    .height(48.dp)
                            ) {
                                Text("微调", color = StarCutPalette.TextPrimary, fontSize = 13.sp)
                            }

                            FilledTonalButton(
                                onClick = onOpenSharePoster,
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = StarCutPalette.CometGoldContainer,
                                    contentColor = StarCutPalette.CometGold
                                ),
                                modifier = Modifier
                                    .weight(0.34f)
                                    .height(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.QrCode2,
                                    contentDescription = null,
                                    modifier = Modifier.size(17.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text("分享海报", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            }

                            Button(
                                onClick = onSaveGallery,
                                enabled = !savingGallery && result.savedGalleryUri == null,
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = StarCutPalette.StarBlue,
                                    contentColor = StarCutPalette.StarBlueDark,
                                    disabledContainerColor = if (result.savedGalleryUri != null) StarCutPalette.Success else StarCutPalette.SurfaceHighest,
                                    disabledContentColor = StarCutPalette.StarBlueDark
                                ),
                                modifier = Modifier
                                    .weight(0.38f)
                                    .height(48.dp)
                            ) {
                                if (savingGallery) {
                                    CircularProgressIndicator(
                                        color = StarCutPalette.StarBlueDark,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(16.dp)
                                    )
                                } else {
                                    Icon(
                                        imageVector = if (result.savedGalleryUri != null) Icons.Rounded.CheckCircle else Icons.Rounded.Download,
                                        contentDescription = null,
                                        modifier = Modifier.size(17.dp)
                                    )
                                    Spacer(Modifier.width(5.dp))
                                    Text(
                                        text = if (result.savedGalleryUri != null) "已保存" else "保存原图",
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 13.sp
                                    )
                                }
                            }
                        }

                        // Optional Timelapse MP4 action bar
                        if (result.timelapseVideoPath != null) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = StarCutPalette.Surface,
                                border = BorderStroke(1.dp, StarCutPalette.Border),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.SlowMotionVideo,
                                        contentDescription = null,
                                        tint = StarCutPalette.CometGold,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "星轨生长延时视频已生成",
                                            color = StarCutPalette.TextPrimary,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                        Text(
                                            text = if (result.savedVideoUri != null) "已保存至 Movies/StarCut" else "MP4 高清动画",
                                            color = StarCutPalette.TextSecondary,
                                            fontSize = 11.sp
                                        )
                                    }
                                    TextButton(onClick = onShareVideo) {
                                        Text("分享", color = StarCutPalette.TextSecondary, fontSize = 12.sp)
                                    }
                                    FilledTonalButton(
                                        onClick = onSaveVideo,
                                        enabled = !savingVideo && result.savedVideoUri == null,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                        colors = ButtonDefaults.filledTonalButtonColors(
                                            containerColor = StarCutPalette.CometGoldContainer,
                                            contentColor = StarCutPalette.CometGold,
                                            disabledContainerColor = StarCutPalette.SurfaceHighest,
                                            disabledContentColor = StarCutPalette.Success
                                        )
                                    ) {
                                        Text(
                                            text = if (result.savedVideoUri != null) "已保存" else "存视频",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .clipToBounds()
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val nextScale = (scale * zoom).coerceIn(1f, 5f)
                        scale = nextScale
                        offset = if (nextScale <= 1.01f) {
                            Offset.Zero
                        } else {
                            val maxX = size.width * (nextScale - 1f) * 0.55f
                            val maxY = size.height * (nextScale - 1f) * 0.55f
                            Offset(
                                (offset.x + pan.x).coerceIn(-maxX, maxX),
                                (offset.y + pan.y).coerceIn(-maxY, maxY)
                            )
                        }
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = {
                            if (scale < 1.8f) {
                                scale = 2.5f
                            } else if (scale < 3.5f) {
                                scale = 4.0f
                            } else {
                                scale = 1f
                                offset = Offset.Zero
                            }
                        }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            val activeImg = if (comparing && compareBitmap != null) compareBitmap else resultBitmap
            when {
                activeImg != null -> {
                    Image(
                        bitmap = activeImg,
                        contentDescription = "星轨合成结果",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer(
                                scaleX = scale,
                                scaleY = scale,
                                translationX = offset.x,
                                translationY = offset.y
                            )
                    )
                }
                loadingResult -> {
                    CircularProgressIndicator(color = StarCutPalette.StarBlue, strokeWidth = 2.5.dp)
                }
                else -> {
                    Text("无法加载预览图像", color = StarCutPalette.TextSecondary)
                }
            }

            // Hold-to-compare single-frame button
            if (compareBitmap != null) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = if (comparing) StarCutPalette.CometGoldContainer else Color(0xCC12161E),
                    border = BorderStroke(
                        1.dp,
                        if (comparing) StarCutPalette.CometGold else StarCutPalette.BorderStrong
                    ),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(14.dp)
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onPress = {
                                    comparing = true
                                    try {
                                        tryAwaitRelease()
                                    } finally {
                                        comparing = false
                                    }
                                }
                            )
                        }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Compare,
                            contentDescription = null,
                            tint = if (comparing) StarCutPalette.CometGold else StarCutPalette.TextPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (comparing) "单帧原片" else "按住对比单帧",
                            color = if (comparing) StarCutPalette.CometGold else StarCutPalette.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            // Subtle zoom hint
            if (scale <= 1.02f) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0x990B0D11),
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(14.dp)
                ) {
                    Text(
                        text = "双指缩放 / 双击放大检查星轨细节",
                        color = StarCutPalette.TextSecondary,
                        fontSize = 10.sp,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }

    if (confirmNewProject) {
        AlertDialog(
            onDismissRequest = { confirmNewProject = false },
            containerColor = StarCutPalette.Surface,
            title = { Text("当前星轨尚未保存到相册", color = StarCutPalette.TextPrimary) },
            text = { Text("开始新序列将清空当前成片，建议先点「保存原图到相册」。确认直接离开吗？", color = StarCutPalette.TextSecondary) },
            confirmButton = {
                TextButton(onClick = {
                    confirmNewProject = false
                    onStartNewProject()
                }) {
                    Text("直接新建", color = StarCutPalette.Danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmNewProject = false }) {
                    Text("留下保存", color = StarCutPalette.StarBlue)
                }
            }
        )
    }
}

private fun decodeDisplayBounded(path: String, maxLongEdge: Int): android.graphics.Bitmap? {
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        val longEdge = max(bounds.outWidth, bounds.outHeight)
        if (longEdge <= 0) return null
        var sample = 1
        while (longEdge / sample > maxLongEdge) {
            sample *= 2
        }
        BitmapFactory.decodeFile(
            path,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
            }
        )
    } catch (_: Throwable) {
        null
    }
}
