package com.starcut.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.starcut.app.StarCutViewModel
import com.starcut.app.WorkspaceTab
import com.starcut.app.model.*
import com.starcut.app.picker.MediaStoreThumbKey
import kotlin.math.roundToInt

@Composable
internal fun WorkspaceScreen(
    vm: StarCutViewModel,
    imageLoader: ImageLoader,
    onAddMoreFrames: () -> Unit,
    onPickDarkFrames: () -> Unit,
    onPickForegroundFrame: () -> Unit,
    onStartStacking: () -> Unit
) {
    var confirmClear by remember { mutableStateOf(false) }
    var holdingCompare by remember { mutableStateOf(false) }

    BackHandler { confirmClear = true }

    val sampleFrame = vm.selectedSampleFrame
    val sampleIndex = remember(vm.lightFrames, sampleFrame) {
        if (sampleFrame == null) -1 else vm.lightFrames.indexOfFirst { it.id == sampleFrame.id }
    }
    val outputDims = vm.resolvedOutputDimensions
    val showHorizonGuide = vm.activeTab == WorkspaceTab.STACK && vm.config.foregroundMode != ForegroundMode.NONE

    Scaffold(
        containerColor = StarCutPalette.BgCanvas,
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
                    IconButton(onClick = { confirmClear = true }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = StarCutPalette.TextPrimary)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "星轨工作台",
                            color = StarCutPalette.TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        val dimSummary = outputDims?.let { "${it.width}×${it.height}" } ?: "解析尺寸中…"
                        Text(
                            text = "${vm.activeLightCount}/${vm.lightFrames.size} 有效帧 · 输出 $dimSummary",
                            color = StarCutPalette.TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                    IconButton(onClick = onAddMoreFrames) {
                        Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = "追加原片", tint = StarCutPalette.StarBlue)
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
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${vm.config.mode.label} · ${vm.config.scalePreset.shortLabel}",
                                color = StarCutPalette.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            val extras = buildList {
                                if (vm.config.gapFillingEnabled) add("断轨填补")
                                if (vm.darkFrames.isNotEmpty() && vm.config.darkFrameSubtraction) add("${vm.darkFrames.size}暗场")
                                if (vm.config.foregroundMode != ForegroundMode.NONE) add("地景保护")
                                if (vm.config.exportTimelapse) add("延时MP4")
                            }.joinToString(" · ")
                            Text(
                                text = extras.ifBlank {
                                    outputDims?.let { "预计 ${it.width}×${it.height} (${String.format("%.1f", it.megapixels)} MP)" }
                                        ?: "临时文件合成后自动清理"
                                },
                                color = StarCutPalette.TextSecondary,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Button(
                            onClick = onStartStacking,
                            enabled = vm.activeLightCount >= 2,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = StarCutPalette.StarBlue,
                                contentColor = StarCutPalette.StarBlueDark,
                                disabledContainerColor = StarCutPalette.SurfaceHighest,
                                disabledContentColor = StarCutPalette.TextMuted
                            )
                        ) {
                            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "开始合成 (${vm.activeLightCount})",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Top Darkroom Preview Stage (~36% height)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.38f)
                    .background(StarCutPalette.BgDeep)
                    .pointerInput(vm.config.preprocess.isIdentity) {
                        detectTapGestures(
                            onPress = {
                                if (!vm.config.preprocess.isIdentity) {
                                    holdingCompare = true
                                    try {
                                        tryAwaitRelease()
                                    } finally {
                                        holdingCompare = false
                                    }
                                }
                            }
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                val showingQuickStack = vm.quickStackPreviewBitmap != null && !holdingCompare
                val activeBitmap = when {
                    holdingCompare -> vm.sampleOriginalBitmap
                    vm.quickStackPreviewBitmap != null -> vm.quickStackPreviewBitmap
                    else -> vm.sampleAdjustedBitmap
                }
                val imgBmp = remember(activeBitmap) { activeBitmap?.asImageBitmap() }

                if (imgBmp != null) {
                    val imgAspect = remember(imgBmp) {
                        imgBmp.width.toFloat() / imgBmp.height.coerceAtLeast(1).toFloat()
                    }
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Image(
                            bitmap = imgBmp,
                            contentDescription = if (showingQuickStack) "抽样星轨效果预览" else "样张实时预览",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                        // Interactive horizon & feather overlay mapped strictly onto the fitted image rect
                        if (showHorizonGuide) {
                            HorizonFeatherOverlay(
                                imageAspect = imgAspect,
                                horizonPosition = vm.config.horizonPosition,
                                horizonFeather = vm.config.horizonFeather,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                } else if (vm.previewLoading || vm.quickStackPreviewLoading) {
                    CircularProgressIndicator(color = StarCutPalette.StarBlue, strokeWidth = 2.dp)
                }

                // Bottom-right one-tap fast sampled star-trail preview pill
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (vm.quickStackPreviewBitmap != null) {
                        Surface(
                            onClick = vm::clearQuickStackPreview,
                            shape = RoundedCornerShape(18.dp),
                            color = Color(0xCC0B0D11),
                            border = BorderStroke(0.8.dp, StarCutPalette.BorderStrong)
                        ) {
                            Text(
                                text = "回单帧",
                                color = StarCutPalette.TextSecondary,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                    Surface(
                        onClick = { if (!vm.quickStackPreviewLoading) vm.generateQuickStackPreview() },
                        shape = RoundedCornerShape(18.dp),
                        color = when {
                            vm.quickStackPreviewBitmap != null && !vm.quickStackPreviewStale -> StarCutPalette.CometGoldContainer
                            else -> Color(0xCC121926)
                        },
                        border = BorderStroke(
                            0.8.dp,
                            if (vm.quickStackPreviewBitmap != null && !vm.quickStackPreviewStale)
                                StarCutPalette.CometGold else StarCutPalette.StarBlue.copy(alpha = 0.7f)
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            if (vm.quickStackPreviewLoading) {
                                CircularProgressIndicator(
                                    color = StarCutPalette.StarBlue,
                                    strokeWidth = 1.6.dp,
                                    modifier = Modifier.size(12.dp)
                                )
                            } else {
                                Icon(
                                    Icons.Rounded.AutoAwesome,
                                    contentDescription = null,
                                    tint = if (vm.quickStackPreviewBitmap != null && !vm.quickStackPreviewStale)
                                        StarCutPalette.CometGold else StarCutPalette.StarBlue,
                                    modifier = Modifier.size(13.dp)
                                )
                            }
                            Text(
                                text = when {
                                    vm.quickStackPreviewLoading -> "抽样预览中…"
                                    vm.quickStackPreviewBitmap != null && vm.quickStackPreviewStale -> "刷新星轨预览"
                                    vm.quickStackPreviewBitmap != null -> "抽样预览中"
                                    else -> "快速预览星轨"
                                },
                                color = if (vm.quickStackPreviewBitmap != null && !vm.quickStackPreviewStale)
                                    StarCutPalette.CometGold else StarCutPalette.StarBlue,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                // Unified non-colliding top bar over preview stage
                sampleFrame?.let { frame ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopCenter)
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = Color(0xBF0B0D11),
                                border = BorderStroke(0.5.dp, StarCutPalette.BorderStrong),
                                modifier = Modifier.weight(1f, fill = false)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Text(
                                        text = "#${sampleIndex + 1}",
                                        color = StarCutPalette.StarBlue,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = frame.displayName.ifBlank { "样张" },
                                        color = StarCutPalette.TextPrimary,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    frame.formatBadge?.let { badge ->
                                        Text(
                                            text = badge,
                                            color = StarCutPalette.CometGold,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                            if (frame.anomalyFlag) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = StarCutPalette.CometGoldContainer,
                                    border = BorderStroke(0.5.dp, StarCutPalette.CometGold)
                                ) {
                                    Text(
                                        text = "强光异常",
                                        color = StarCutPalette.CometGold,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }

                        Surface(
                            onClick = { vm.toggleFrameExcluded(frame.id) },
                            shape = RoundedCornerShape(8.dp),
                            color = if (frame.excluded) StarCutPalette.DangerContainer else Color(0xBF0B0D11),
                            border = BorderStroke(
                                0.5.dp,
                                if (frame.excluded) StarCutPalette.Danger else StarCutPalette.BorderStrong
                            )
                        ) {
                            Text(
                                text = if (frame.excluded) "已剔除 · 恢复" else "剔除此帧",
                                color = if (frame.excluded) StarCutPalette.Danger else StarCutPalette.TextSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }

                // Bottom-left compare hint when adjustments are non-identity
                if (!vm.config.preprocess.isIdentity) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xB80B0D11),
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(10.dp)
                    ) {
                        Text(
                            text = if (holdingCompare) "原片对比中" else "长按画面对比预处理前",
                            color = if (holdingCompare) StarCutPalette.CometGold else StarCutPalette.TextSecondary,
                            fontSize = 10.sp,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            // Segmented 3-Tab Switcher
            Surface(color = StarCutPalette.SurfaceLow, modifier = Modifier.fillMaxWidth()) {
                Column {
                    HorizontalDivider(color = StarCutPalette.Border, thickness = 0.5.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        WorkspaceTab.entries.forEach { tab ->
                            val selected = vm.activeTab == tab
                            val badge = when (tab) {
                                WorkspaceTab.FRAMES -> if (vm.anomalyFrames.isNotEmpty()) "${vm.anomalyFrames.size}异常" else null
                                WorkspaceTab.PREPROCESS -> if (!vm.config.preprocess.isIdentity || vm.config.scalePreset != ScalePreset.ORIGINAL) "已设" else null
                                WorkspaceTab.STACK -> vm.config.mode.label.take(2)
                            }
                            Surface(
                                onClick = { vm.selectTab(tab) },
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) StarCutPalette.StarBlueContainer else StarCutPalette.Surface,
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) StarCutPalette.StarBlue.copy(alpha = 0.65f) else StarCutPalette.Border
                                ),
                                modifier = Modifier.weight(1f)
                            ) {
                                Row(
                                    modifier = Modifier.padding(vertical = 8.dp, horizontal = 6.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = tab.label,
                                        color = if (selected) StarCutPalette.StarBlue else StarCutPalette.TextSecondary,
                                        fontSize = 13.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                    )
                                    if (badge != null) {
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            text = badge,
                                            color = if (tab == WorkspaceTab.FRAMES && vm.anomalyFrames.isNotEmpty())
                                                StarCutPalette.CometGold else StarCutPalette.TextMuted,
                                            fontSize = 10.sp
                                        )
                                    }
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = StarCutPalette.Border, thickness = 0.5.dp)
                }
            }

            // Tab Control Deck (~62% height)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.62f)
            ) {
                when (vm.activeTab) {
                    WorkspaceTab.FRAMES -> FramesTabContent(
                        vm = vm,
                        imageLoader = imageLoader,
                        onAddMoreFrames = onAddMoreFrames,
                        onPickDarkFrames = onPickDarkFrames,
                        onPickForegroundFrame = onPickForegroundFrame
                    )
                    WorkspaceTab.PREPROCESS -> PreprocessTabContent(vm = vm)
                    WorkspaceTab.STACK -> StackTabContent(
                        vm = vm,
                        onPickDarkFrames = onPickDarkFrames,
                        onPickForegroundFrame = onPickForegroundFrame
                    )
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = StarCutPalette.Surface,
            title = { Text("清空当前星轨序列？", color = StarCutPalette.TextPrimary) },
            text = { Text("返回首页将移除当前已导入的序列列表（不会影响手机相册原图）。", color = StarCutPalette.TextSecondary) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    vm.clearWorkspace()
                }) {
                    Text("清空返回", color = StarCutPalette.Danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text("继续编辑", color = StarCutPalette.StarBlue)
                }
            }
        )
    }
}

@Composable
private fun HorizonFeatherOverlay(
    imageAspect: Float,
    horizonPosition: Float,
    horizonFeather: Float,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val boxW = size.width
        val boxH = size.height
        if (boxW <= 1f || boxH <= 1f || imageAspect <= 0.01f) return@Canvas

        // Compute exact ContentScale.Fit image rectangle so the horizon indicator matches actual pixels 1:1
        val boxAspect = boxW / boxH
        val imgW: Float
        val imgH: Float
        if (imageAspect > boxAspect) {
            imgW = boxW
            imgH = boxW / imageAspect
        } else {
            imgH = boxH
            imgW = boxH * imageAspect
        }
        val imgLeft = (boxW - imgW) * 0.5f
        val imgTop = (boxH - imgH) * 0.5f
        val imgBottom = imgTop + imgH

        val yCenter = imgTop + horizonPosition.coerceIn(0.05f, 0.95f) * imgH
        val bandHalf = horizonFeather.coerceIn(0.01f, 0.40f) * imgH * 0.5f
        val yTop = (yCenter - bandHalf).coerceIn(imgTop, imgBottom)
        val yBot = (yCenter + bandHalf).coerceIn(imgTop, imgBottom)

        drawRect(
            brush = Brush.verticalGradient(
                0f to Color.Transparent,
                1f to Color(0x408CC4F5),
                startY = yTop,
                endY = yBot
            ),
            topLeft = Offset(imgLeft, yTop),
            size = Size(imgW, (yBot - yTop).coerceAtLeast(1f))
        )
        drawRect(
            color = Color(0x338CC4F5),
            topLeft = Offset(imgLeft, yBot),
            size = Size(imgW, (imgBottom - yBot).coerceAtLeast(0f))
        )
        drawLine(
            color = StarCutPalette.CometGold,
            start = Offset(imgLeft, yCenter),
            end = Offset(imgLeft + imgW, yCenter),
            strokeWidth = 2.5f,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f))
        )
    }
}

@Composable
private fun FramesTabContent(
    vm: StarCutViewModel,
    imageLoader: ImageLoader,
    onAddMoreFrames: () -> Unit,
    onPickDarkFrames: () -> Unit,
    onPickForegroundFrame: () -> Unit
) {
    val context = LocalContext.current
    val excludedCount = vm.lightFrames.count { it.excluded }
    val anomalies = vm.anomalyFrames
    val railState = rememberLazyListState()

    LaunchedEffect(vm.selectedSampleFrameId) {
        val targetId = vm.selectedSampleFrameId ?: return@LaunchedEffect
        val idx = vm.lightFrames.indexOfFirst { it.id == targetId }
        if (idx >= 0) {
            railState.animateScrollToItem(idx)
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Anomaly scan status or one-tap cull alert
        if (vm.scanningAnomalies) {
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = StarCutPalette.Surface,
                    border = BorderStroke(1.dp, StarCutPalette.Border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(
                            color = StarCutPalette.StarBlue,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "正在扫描序列亮斑/车灯异常 (${vm.anomalyScanDoneCount}/${vm.lightFrames.size})…",
                            color = StarCutPalette.TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                }
            }
        } else if (anomalies.isNotEmpty()) {
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = StarCutPalette.CometGoldContainer,
                    border = BorderStroke(1.dp, StarCutPalette.CometGold.copy(alpha = 0.65f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = StarCutPalette.CometGold,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "检出 ${anomalies.size} 张强光突变帧",
                                color = StarCutPalette.CometGold,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "疑似车灯、手电筒或过境亮云，建议点击核对或一键剔除",
                                color = StarCutPalette.TextSecondary,
                                fontSize = 11.sp
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            TextButton(
                                onClick = vm::jumpToNextAnomaly,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text("核对", color = StarCutPalette.CometGold, fontSize = 12.sp)
                            }
                            FilledTonalButton(
                                onClick = vm::excludeAllAnomalies,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = StarCutPalette.CometGold,
                                    contentColor = Color(0xFF1F1606)
                                )
                            ) {
                                Text("一键剔除", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }

        // Frame strip header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "星轨原片序列（已按拍摄时间排序）",
                    color = StarCutPalette.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (excludedCount > 0) {
                        Text(
                            text = "恢复全部 ($excludedCount)",
                            color = StarCutPalette.StarBlue,
                            fontSize = 12.sp,
                            modifier = Modifier.clickable(onClick = vm::restoreAllExcluded)
                        )
                    }
                    Text(
                        text = "+ 追加",
                        color = StarCutPalette.StarBlue,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.clickable(onClick = onAddMoreFrames)
                    )
                }
            }
        }

        // Horizontal fast-scrubbing thumbnail rail (click to inspect in stage, corner icon to cull)
        item {
            LazyRow(
                state = railState,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                itemsIndexed(vm.lightFrames, key = { _, f -> f.id }) { idx, frame ->
                    val isSelected = frame.id == vm.selectedSampleFrame?.id
                    val thumbReq = remember(frame.id, frame.uriString) {
                        if (frame.id > 0L) {
                            ImageRequest.Builder(context)
                                .data(MediaStoreThumbKey(frame.id, frame.dateModifiedSec, 220))
                                .build()
                        } else {
                            ImageRequest.Builder(context)
                                .data(frame.uriString)
                                .size(220)
                                .build()
                        }
                    }
                    Box(
                        modifier = Modifier
                            .size(width = 86.dp, height = 104.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(StarCutPalette.Surface)
                            .border(
                                width = if (isSelected) 2.dp else 1.dp,
                                color = when {
                                    isSelected -> StarCutPalette.StarBlue
                                    frame.anomalyFlag && !frame.excluded -> StarCutPalette.CometGold
                                    else -> StarCutPalette.Border
                                },
                                shape = RoundedCornerShape(10.dp)
                            )
                            .clickable { vm.selectSampleFrame(frame.id) }
                    ) {
                        AsyncImage(
                            model = thumbReq,
                            imageLoader = imageLoader,
                            contentDescription = frame.displayName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxSize()
                                .alpha(if (frame.excluded) 0.28f else 1f)
                        )

                        // Sequence index pill
                        Surface(
                            shape = RoundedCornerShape(bottomEnd = 6.dp),
                            color = Color(0xC20B0D11),
                            modifier = Modifier.align(Alignment.TopStart)
                        ) {
                            Text(
                                text = "#${idx + 1}",
                                color = if (frame.excluded) StarCutPalette.TextMuted else StarCutPalette.TextPrimary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                            )
                        }

                        // Exclude / Include quick toggle dot
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(4.dp)
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(
                                    if (frame.excluded) StarCutPalette.Danger else Color(0x9912161E)
                                )
                                .clickable { vm.toggleFrameExcluded(frame.id) },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (frame.excluded) Icons.Rounded.Close else Icons.Rounded.Check,
                                contentDescription = if (frame.excluded) "恢复" else "剔除",
                                tint = Color.White,
                                modifier = Modifier.size(13.dp)
                            )
                        }

                        // Anomaly or format badge at bottom
                        if (frame.anomalyFlag && !frame.excluded) {
                            Surface(
                                color = Color(0xD938290C),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .align(Alignment.BottomCenter)
                            ) {
                                Text(
                                    text = "强光异常",
                                    color = StarCutPalette.CometGold,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                )
                            }
                        } else if (frame.excluded) {
                            Surface(
                                color = Color(0xD9351615),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .align(Alignment.BottomCenter)
                            ) {
                                Text(
                                    text = "已剔除",
                                    color = StarCutPalette.Danger,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Quick helper: set inspected frame as clean foreground
        vm.selectedSampleFrame?.let { current ->
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { vm.setCleanForegroundFromLightFrame(current) },
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, StarCutPalette.BorderStrong),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.Landscape, contentDescription = null, tint = StarCutPalette.StarBlue, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("将当前样张设为干净地景", color = StarCutPalette.TextPrimary, fontSize = 12.sp)
                    }
                }
            }
        }

        // Dark frames card
        item {
            SectionCard(title = "暗场降噪片（可选）", subtitle = "盖镜头盖同参数拍摄的全黑片，用于扣减热噪点") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (vm.darkFrames.isEmpty()) "未导入暗场（不影响常规合成）"
                        else "已导入 ${vm.darkFrames.size} 张暗场帧",
                        color = if (vm.darkFrames.isEmpty()) StarCutPalette.TextSecondary else StarCutPalette.Success,
                        fontSize = 12.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (vm.darkFrames.isNotEmpty()) {
                            TextButton(onClick = vm::clearDarkFrames) {
                                Text("清除", color = StarCutPalette.TextMuted, fontSize = 12.sp)
                            }
                        }
                        FilledTonalButton(
                            onClick = onPickDarkFrames,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = StarCutPalette.SurfaceHighest,
                                contentColor = StarCutPalette.TextPrimary
                            )
                        ) {
                            Text(if (vm.darkFrames.isEmpty()) "导入暗场" else "重选", fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // Clean Foreground Frame card
        item {
            SectionCard(title = "指定干净地景底图（可选）", subtitle = "单独保护无车灯/低噪点的地景，与星轨平滑融合") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = vm.foregroundFrame?.displayName ?: "未指定（可在「合成」开启地景均值降噪）",
                        color = if (vm.foregroundFrame == null) StarCutPalette.TextSecondary else StarCutPalette.StarBlue,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (vm.foregroundFrame != null) {
                            TextButton(onClick = vm::clearForegroundFrame) {
                                Text("清除", color = StarCutPalette.TextMuted, fontSize = 12.sp)
                            }
                        }
                        FilledTonalButton(
                            onClick = onPickForegroundFrame,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = StarCutPalette.SurfaceHighest,
                                contentColor = StarCutPalette.TextPrimary
                            )
                        ) {
                            Text("从相册选", fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreprocessTabContent(vm: StarCutViewModel) {
    val cfg = vm.config
    val adj = cfg.preprocess
    val srcDims = vm.sourceDimensions
    val dstDims = vm.resolvedOutputDimensions

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Batch scaling & temp cache format
        item {
            SectionCard(
                title = "批量缩放与临时缓存",
                subtitle = "大图自动先按比例缩小并统一转换到临时目录，合成完成后立即自动删除"
            ) {
                if (srcDims != null && dstDims != null) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = StarCutPalette.SurfaceLow,
                        border = BorderStroke(0.5.dp, StarCutPalette.Border),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = if (vm.hasRawFrames) "RAW 原图 ${srcDims.width}×${srcDims.height}" else "原图 ${srcDims.width}×${srcDims.height}",
                                color = StarCutPalette.TextSecondary,
                                fontSize = 12.sp
                            )
                            Icon(
                                Icons.AutoMirrored.Rounded.ArrowForward,
                                contentDescription = null,
                                tint = StarCutPalette.StarBlue,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "合成 ${dstDims.width}×${dstDims.height} (${String.format("%.1f", dstDims.megapixels)}MP)",
                                color = StarCutPalette.StarBlue,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    if (dstDims.megapixels > 24f) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = StarCutPalette.CometGoldContainer,
                            border = BorderStroke(0.5.dp, StarCutPalette.CometGold.copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "当前目标分辨率超过 2400 万像素，百张合成建议选择「像素减半 50%」或「4K」以大幅提速并降低内存压力。",
                                color = StarCutPalette.CometGold,
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                }

                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(ScalePreset.entries) { _, preset ->
                        val active = cfg.scalePreset == preset
                        ChoicePill(
                            label = preset.label,
                            selected = active,
                            onClick = { vm.updateConfig { it.copy(scalePreset = preset) } }
                        )
                    }
                }

                if (cfg.scalePreset == ScalePreset.CUSTOM) {
                    Spacer(Modifier.height(8.dp))
                    ProSliderRow(
                        label = "自定义长边像素",
                        value = cfg.customMaxEdge.toFloat(),
                        valueRange = 1024f..6144f,
                        displayValue = "${cfg.customMaxEdge} px",
                        onValueChange = { v -> vm.updateConfig { it.copy(customMaxEdge = (v / 64f).roundToInt() * 64) } }
                    )
                }

                Spacer(Modifier.height(12.dp))
                Text("临时中间格式", color = StarCutPalette.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    TempCacheFormat.entries.forEach { fmt ->
                        val selected = cfg.tempCacheFormat == fmt
                        Surface(
                            onClick = { vm.updateConfig { it.copy(tempCacheFormat = fmt) } },
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) StarCutPalette.StarBlueContainer.copy(alpha = 0.7f) else StarCutPalette.SurfaceLow,
                            border = BorderStroke(
                                1.dp,
                                if (selected) StarCutPalette.StarBlue.copy(alpha = 0.65f) else StarCutPalette.Border
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = fmt.label,
                                        color = if (selected) StarCutPalette.StarBlue else StarCutPalette.TextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        text = fmt.subtitle,
                                        color = StarCutPalette.TextMuted,
                                        fontSize = 11.sp
                                    )
                                }
                                if (selected) {
                                    Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = StarCutPalette.StarBlue, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. Unified darkroom pre-processing adjustments with instant sample preview
        item {
            SectionCard(
                title = "统一预处理调色（实时预览）",
                subtitle = "对全部原片施加一致的基础光影与白平衡调整，长按上方画面可对比原片",
                trailingAction = if (!adj.isIdentity) {
                    {
                        Text(
                            text = "全部重置",
                            color = StarCutPalette.StarBlue,
                            fontSize = 12.sp,
                            modifier = Modifier.clickable { vm.updatePreprocess { PreprocessAdjustments.IDENTITY } }
                        )
                    }
                } else null
            ) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(AstroPreset.entries) { _, preset ->
                        val active = adj == preset.adjustments
                        ChoicePill(
                            label = preset.label,
                            selected = active,
                            accentGold = preset != AstroPreset.ORIGINAL,
                            onClick = { vm.updatePreprocess { preset.adjustments } }
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                Text("点击参数名可快速归零", color = StarCutPalette.TextMuted, fontSize = 10.sp)
                Spacer(Modifier.height(4.dp))
                ProSliderRow(
                    label = "曝光",
                    value = adj.exposure,
                    valueRange = -2.5f..2.5f,
                    displayValue = String.format("%+.2f EV", adj.exposure),
                    defaultValue = 0f,
                    onValueChange = { v -> vm.updatePreprocess { it.copy(exposure = (v * 20f).roundToInt() / 20f) } }
                )
                ProSliderRow(
                    label = "对比度",
                    value = adj.contrast,
                    valueRange = -80f..80f,
                    displayValue = "${adj.contrast.roundToInt()}",
                    defaultValue = 0f,
                    onValueChange = { v -> vm.updatePreprocess { it.copy(contrast = v.roundToInt().toFloat()) } }
                )
                ProSliderRow(
                    label = "去光害 / 去雾",
                    value = adj.dehaze,
                    valueRange = 0f..80f,
                    displayValue = "${adj.dehaze.roundToInt()}",
                    defaultValue = 0f,
                    onValueChange = { v -> vm.updatePreprocess { it.copy(dehaze = v.roundToInt().toFloat()) } }
                )
                ProSliderRow(
                    label = "高光",
                    value = adj.highlights,
                    valueRange = -100f..100f,
                    displayValue = "${adj.highlights.roundToInt()}",
                    defaultValue = 0f,
                    onValueChange = { v -> vm.updatePreprocess { it.copy(highlights = v.roundToInt().toFloat()) } }
                )
                ProSliderRow(
                    label = "阴影",
                    value = adj.shadows,
                    valueRange = -100f..100f,
                    displayValue = "${adj.shadows.roundToInt()}",
                    defaultValue = 0f,
                    onValueChange = { v -> vm.updatePreprocess { it.copy(shadows = v.roundToInt().toFloat()) } }
                )
                ProSliderRow(
                    label = "白色色阶",
                    value = adj.whites,
                    valueRange = -100f..100f,
                    displayValue = "${adj.whites.roundToInt()}",
                    defaultValue = 0f,
                    onValueChange = { v -> vm.updatePreprocess { it.copy(whites = v.roundToInt().toFloat()) } }
                )
                ProSliderRow(
                    label = "黑色色阶",
                    value = adj.blacks,
                    valueRange = -100f..100f,
                    displayValue = "${adj.blacks.roundToInt()}",
                    defaultValue = 0f,
                    onValueChange = { v -> vm.updatePreprocess { it.copy(blacks = v.roundToInt().toFloat()) } }
                )
                ProSliderRow(
                    label = "色温",
                    value = adj.temperature,
                    valueRange = -100f..100f,
                    displayValue = "${adj.temperature.roundToInt()}",
                    defaultValue = 0f,
                    onValueChange = { v -> vm.updatePreprocess { it.copy(temperature = v.roundToInt().toFloat()) } }
                )
                ProSliderRow(
                    label = "色调",
                    value = adj.tint,
                    valueRange = -100f..100f,
                    displayValue = "${adj.tint.roundToInt()}",
                    defaultValue = 0f,
                    onValueChange = { v -> vm.updatePreprocess { it.copy(tint = v.roundToInt().toFloat()) } }
                )
                ProSliderRow(
                    label = "自然饱和度",
                    value = adj.vibrance,
                    valueRange = -100f..100f,
                    displayValue = "${adj.vibrance.roundToInt()}",
                    defaultValue = 0f,
                    onValueChange = { v -> vm.updatePreprocess { it.copy(vibrance = v.roundToInt().toFloat()) } }
                )
                ProSliderRow(
                    label = "饱和度",
                    value = adj.saturation,
                    valueRange = -100f..100f,
                    displayValue = "${adj.saturation.roundToInt()}",
                    defaultValue = 0f,
                    onValueChange = { v -> vm.updatePreprocess { it.copy(saturation = v.roundToInt().toFloat()) } }
                )
            }
        }
    }
}

@Composable
private fun StackTabContent(
    vm: StarCutViewModel,
    onPickDarkFrames: () -> Unit,
    onPickForegroundFrame: () -> Unit
) {
    val cfg = vm.config

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Blending mode + Comet parameters
        item {
            SectionCard(title = "星轨堆栈模式", subtitle = cfg.mode.subtitle) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StackMode.entries.forEach { mode ->
                        val active = cfg.mode == mode
                        ChoicePill(
                            label = mode.label,
                            selected = active,
                            accentGold = mode == StackMode.COMET,
                            modifier = Modifier.weight(1f),
                            onClick = { vm.updateConfig { it.copy(mode = mode) } }
                        )
                    }
                }

                if (cfg.mode == StackMode.COMET) {
                    Spacer(Modifier.height(12.dp))
                    ProSliderRow(
                        label = "彗星拖尾长度",
                        value = cfg.cometLength,
                        valueRange = 0.15f..0.95f,
                        displayValue = "${(cfg.cometLength * 100f).roundToInt()}%",
                        onValueChange = { v -> vm.updateConfig { it.copy(cometLength = v) } }
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("拖尾方向", color = StarCutPalette.TextSecondary, fontSize = 12.sp)
                        Spacer(Modifier.weight(1f))
                        CometDirection.entries.forEach { dir ->
                            ChoicePill(
                                label = dir.label,
                                selected = cfg.cometDirection == dir,
                                accentGold = true,
                                onClick = { vm.updateConfig { it.copy(cometDirection = dir) } }
                            )
                        }
                    }
                }
            }
        }

        // 2. Gap Filling & Dark Frame Subtraction
        item {
            SectionCard(title = "星轨修补与暗场降噪") {
                ToggleSettingRow(
                    title = "断轨智能填补（Gap Filling）",
                    subtitle = "拍摄间隔偏长或剔除废片后，自动沿星轨方向平滑修补小缺口",
                    checked = cfg.gapFillingEnabled,
                    onCheckedChange = { on -> vm.updateConfig { it.copy(gapFillingEnabled = on) } }
                )
                if (cfg.gapFillingEnabled) {
                    Spacer(Modifier.height(6.dp))
                    ProSliderRow(
                        label = "填补触发阈值（越低越积极）",
                        value = cfg.gapFillThreshold,
                        valueRange = 0.03f..0.30f,
                        displayValue = "${(cfg.gapFillThreshold * 100f).roundToInt()}%",
                        onValueChange = { v -> vm.updateConfig { it.copy(gapFillThreshold = v) } }
                    )
                }

                HorizontalDivider(
                    color = StarCutPalette.Border,
                    thickness = 0.5.dp,
                    modifier = Modifier.padding(vertical = 10.dp)
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("暗场热噪扣减", color = StarCutPalette.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text(
                            text = if (vm.darkFrames.isEmpty()) "尚未导入暗场片" else "将使用 ${vm.darkFrames.size} 张暗场平均扣减",
                            color = StarCutPalette.TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                    if (vm.darkFrames.isEmpty()) {
                        TextButton(onClick = onPickDarkFrames) {
                            Text("导入暗场", color = StarCutPalette.StarBlue, fontSize = 12.sp)
                        }
                    } else {
                        Switch(
                            checked = cfg.darkFrameSubtraction,
                            onCheckedChange = { on -> vm.updateConfig { it.copy(darkFrameSubtraction = on) } }
                        )
                    }
                }
            }
        }

        // 3. Foreground Protection
        item {
            SectionCard(title = "地景保护与融合", subtitle = cfg.foregroundMode.subtitle) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ForegroundMode.entries.forEach { fm ->
                        ChoicePill(
                            label = fm.label,
                            selected = cfg.foregroundMode == fm,
                            modifier = Modifier.weight(1f),
                            onClick = { vm.updateConfig { it.copy(foregroundMode = fm) } }
                        )
                    }
                }

                if (cfg.foregroundMode == ForegroundMode.CLEAN_FRAME) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = vm.foregroundFrame?.let { "当前底图：${it.displayName}" }
                                ?: "未指定，将默认使用第 1 张原片作为地景",
                            color = StarCutPalette.TextSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onPickForegroundFrame) {
                            Text("选择地景图", color = StarCutPalette.StarBlue, fontSize = 12.sp)
                        }
                    }
                }

                if (cfg.foregroundMode != ForegroundMode.NONE) {
                    Spacer(Modifier.height(8.dp))
                    ProSliderRow(
                        label = "地平线位置（上方虚线实时指示）",
                        value = cfg.horizonPosition,
                        valueRange = 0.20f..0.88f,
                        displayValue = "${(cfg.horizonPosition * 100f).roundToInt()}%",
                        onValueChange = { v -> vm.updateConfig { it.copy(horizonPosition = v) } }
                    )
                    ProSliderRow(
                        label = "过渡羽化宽度",
                        value = cfg.horizonFeather,
                        valueRange = 0.02f..0.28f,
                        displayValue = "${(cfg.horizonFeather * 100f).roundToInt()}%",
                        onValueChange = { v -> vm.updateConfig { it.copy(horizonFeather = v) } }
                    )
                }
            }
        }

        // 4. Output format & Timelapse MP4 export
        item {
            SectionCard(title = "输出格式与延时视频") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("成片格式", color = StarCutPalette.TextSecondary, fontSize = 12.sp)
                    Spacer(Modifier.weight(1f))
                    OutputFormat.entries.forEach { fmt ->
                        ChoicePill(
                            label = fmt.label,
                            selected = cfg.outputFormat == fmt,
                            onClick = { vm.updateConfig { it.copy(outputFormat = fmt) } }
                        )
                    }
                }
                if (cfg.outputFormat == OutputFormat.JPEG) {
                    Spacer(Modifier.height(6.dp))
                    ProSliderRow(
                        label = "JPEG 画质",
                        value = cfg.outputJpegQuality.toFloat(),
                        valueRange = 82f..100f,
                        displayValue = "${cfg.outputJpegQuality}%",
                        onValueChange = { v -> vm.updateConfig { it.copy(outputJpegQuality = v.roundToInt()) } }
                    )
                }

                HorizontalDivider(
                    color = StarCutPalette.Border,
                    thickness = 0.5.dp,
                    modifier = Modifier.padding(vertical = 10.dp)
                )

                ToggleSettingRow(
                    title = "同步生成星轨生长延时视频 (MP4)",
                    subtitle = "每叠一帧实时写入 H.264 1080p 动画，合成完毕可直接保存分享",
                    checked = cfg.exportTimelapse,
                    onCheckedChange = { on -> vm.updateConfig { it.copy(exportTimelapse = on) } }
                )

                if (cfg.exportTimelapse) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("视频帧率", color = StarCutPalette.TextSecondary, fontSize = 12.sp)
                        Spacer(Modifier.weight(1f))
                        listOf(15, 24, 30).forEach { fps ->
                            ChoicePill(
                                label = "${fps} fps",
                                selected = cfg.timelapseFps == fps,
                                onClick = { vm.updateConfig { it.copy(timelapseFps = fps) } }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    subtitle: String? = null,
    trailingAction: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = StarCutPalette.Surface,
        border = BorderStroke(1.dp, StarCutPalette.Border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = title,
                    color = StarCutPalette.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                )
                trailingAction?.invoke()
            }
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = subtitle,
                    color = StarCutPalette.TextSecondary,
                    fontSize = 11.sp,
                    lineHeight = 15.sp
                )
            }
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun ChoicePill(
    label: String,
    selected: Boolean,
    accentGold: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val activeBg = if (accentGold) StarCutPalette.CometGoldContainer else StarCutPalette.StarBlueContainer
    val activeFg = if (accentGold) StarCutPalette.CometGold else StarCutPalette.StarBlue
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = if (selected) activeBg else StarCutPalette.SurfaceLow,
        border = BorderStroke(1.dp, if (selected) activeFg.copy(alpha = 0.7f) else StarCutPalette.Border),
        modifier = modifier
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                color = if (selected) activeFg else StarCutPalette.TextSecondary,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ToggleSettingRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = StarCutPalette.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = StarCutPalette.TextSecondary, fontSize = 11.sp, lineHeight = 15.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = StarCutPalette.StarBlueDark,
                checkedTrackColor = StarCutPalette.StarBlue,
                uncheckedThumbColor = StarCutPalette.TextSecondary,
                uncheckedTrackColor = StarCutPalette.SurfaceHighest
            )
        )
    }
}

@Composable
private fun ProSliderRow(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    displayValue: String,
    defaultValue: Float? = null,
    onValueChange: (Float) -> Unit
) {
    val modified = defaultValue != null && kotlin.math.abs(value - defaultValue) > 0.001f
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = if (defaultValue != null && modified) {
                    Modifier.clickable { onValueChange(defaultValue) }
                } else Modifier
            ) {
                if (modified) {
                    Box(
                        modifier = Modifier
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(StarCutPalette.StarBlue)
                    )
                }
                Text(
                    text = label,
                    color = if (modified) StarCutPalette.TextPrimary else StarCutPalette.TextSecondary,
                    fontSize = 12.sp
                )
            }
            Text(
                text = displayValue,
                color = if (modified) StarCutPalette.StarBlue else StarCutPalette.TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = StarCutPalette.StarBlue,
                activeTrackColor = StarCutPalette.StarBlue,
                inactiveTrackColor = StarCutPalette.SurfaceHighest
            ),
            modifier = Modifier.height(30.dp)
        )
    }
}
