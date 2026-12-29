package com.starcut.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.oxtelemetry.sdk.OxTelemetry
import com.starcut.app.BuildConfig
import com.starcut.app.R
import com.starcut.app.StarCutViewModel
import com.starcut.app.WorkspaceTab
import com.starcut.app.diagnostics.DiagConsentState
import com.starcut.app.diagnostics.StarCutDiagnostics
import com.starcut.app.engine.StarStackSession
import com.starcut.app.model.StackProgress
import com.starcut.app.picker.DevicePhotoPickerScreen
import com.starcut.app.picker.DevicePhotoPickerViewModel
import com.starcut.app.picker.StarPickerMode
import com.starcut.app.update.StarCutReleaseManifest
import com.starcut.app.update.StarCutUpdateCheckResult
import com.starcut.app.update.StarCutUpdatePrefs
import com.starcut.app.update.StarCutUpdater
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private enum class PickerPurpose {
    LIGHT_REPLACE,
    LIGHT_APPEND,
    DARK_FRAMES,
    FOREGROUND_FRAME
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StarCutApp(
    vm: StarCutViewModel = viewModel(),
    pickerVm: DevicePhotoPickerViewModel = viewModel()
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sessionState by vm.sessionState.collectAsState()
    var pickerPurpose by rememberSaveable { mutableStateOf<PickerPurpose?>(null) }
    var showConsentDialog by remember {
        mutableStateOf(
            StarCutDiagnostics.isRemoteUploadConfigured &&
                StarCutDiagnostics.getConsent(context) == DiagConsentState.UNSET
        )
    }
    var showDiagnosticsSheet by remember { mutableStateOf(false) }
    var showSharePosterSheet by remember { mutableStateOf(false) }
    var localToast by remember { mutableStateOf<String?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }

    val updatePrefs = remember(context) { StarCutUpdatePrefs(context) }
    var availableUpdate by remember { mutableStateOf<StarCutReleaseManifest?>(null) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var checkingUpdate by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (!StarCutUpdater.isUpdateCheckConfigured) return@LaunchedEffect
        if (!updatePrefs.shouldAutoCheck()) return@LaunchedEffect
        updatePrefs.recordCheckAttempt()
        when (val res = StarCutUpdater.checkForUpdate(source = "auto")) {
            is StarCutUpdateCheckResult.Available -> {
                availableUpdate = res.manifest
                if (updatePrefs.dismissedVersionCode() != res.manifest.versionCode) {
                    showUpdateDialog = true
                }
            }
            else -> Unit
        }
    }

    fun triggerManualUpdateCheck() {
        if (!StarCutUpdater.isUpdateCheckConfigured || checkingUpdate) return
        val known = availableUpdate
        if (known != null) {
            showUpdateDialog = true
            return
        }
        checkingUpdate = true
        scope.launch {
            updatePrefs.recordCheckAttempt()
            val res = StarCutUpdater.checkForUpdate(source = "manual")
            checkingUpdate = false
            when (res) {
                is StarCutUpdateCheckResult.Available -> {
                    availableUpdate = res.manifest
                    showUpdateDialog = true
                }
                StarCutUpdateCheckResult.UpToDate -> {
                    localToast = "已是最新版本 v${BuildConfig.VERSION_NAME}"
                }
                is StarCutUpdateCheckResult.Failed -> {
                    localToast = res.userMessage
                }
            }
        }
    }

    // Request POST_NOTIFICATIONS gently on Android 13+ before starting a long foreground stack
    var pendingStartAfterNotify by rememberSaveable { mutableStateOf(false) }
    val notifyPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        if (pendingStartAfterNotify) {
            pendingStartAfterNotify = false
            vm.startStacking()
        }
    }

    fun launchStackSafely() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingStartAfterNotify = true
            notifyPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            vm.startStacking()
        }
    }

    val systemDocPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        val purpose = pickerPurpose
        if (uris.isNotEmpty()) {
            when (purpose) {
                PickerPurpose.LIGHT_APPEND -> vm.importLightUris(uris, append = true)
                PickerPurpose.DARK_FRAMES -> vm.importDarkUris(uris)
                PickerPurpose.FOREGROUND_FRAME -> vm.setCleanForegroundUri(uris.first())
                PickerPurpose.LIGHT_REPLACE, null -> vm.importLightUris(uris, append = false)
            }
        }
        pickerPurpose = null
    }

    LaunchedEffect(vm.toastMessage, localToast) {
        val msg = localToast ?: vm.toastMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg, duration = SnackbarDuration.Short)
            if (localToast != null) localToast = null else vm.consumeToast()
        }
    }

    val currentScreenName = when {
        pickerPurpose != null -> "picker"
        sessionState is StarStackSession.State.Running -> "stacking"
        vm.activeResult != null -> "result"
        vm.lightFrames.isEmpty() -> "home"
        else -> when (vm.activeTab) {
            WorkspaceTab.FRAMES -> "workbench_sequence"
            WorkspaceTab.PREPROCESS -> "workbench_preprocess"
            WorkspaceTab.STACK -> "workbench_stack"
        }
    }
    LaunchedEffect(currentScreenName) {
        OxTelemetry.trackScreen(currentScreenName)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(StarCutPalette.BgDeep)
    ) {
        when {
            pickerPurpose != null -> {
                val purpose = pickerPurpose!!
                val mode = when (purpose) {
                    PickerPurpose.LIGHT_REPLACE, PickerPurpose.LIGHT_APPEND -> StarPickerMode.LIGHT_FRAMES
                    PickerPurpose.DARK_FRAMES -> StarPickerMode.DARK_FRAMES
                    PickerPurpose.FOREGROUND_FRAME -> StarPickerMode.FOREGROUND_FRAME
                }
                DevicePhotoPickerScreen(
                    vm = pickerVm,
                    mode = mode,
                    onClose = { pickerPurpose = null },
                    onConfirm = { rows ->
                        val filterActive = pickerVm.filterState.hasAnyFilter
                        when (purpose) {
                            PickerPurpose.LIGHT_REPLACE -> vm.importLightRows(rows, append = false, filterActive = filterActive)
                            PickerPurpose.LIGHT_APPEND -> vm.importLightRows(rows, append = true, filterActive = filterActive)
                            PickerPurpose.DARK_FRAMES -> vm.importDarkRows(rows, filterActive = filterActive)
                            PickerPurpose.FOREGROUND_FRAME -> rows.firstOrNull()?.let(vm::setCleanForegroundRow)
                        }
                        pickerPurpose = null
                    },
                    onUseSystemPicker = {
                        systemDocPicker.launch(arrayOf("image/*"))
                    }
                )
            }

            sessionState is StarStackSession.State.Running -> {
                ProcessingStudioScreen(
                    progress = (sessionState as StarStackSession.State.Running).progress,
                    onCancel = vm::cancelStacking
                )
            }

            vm.activeResult != null -> {
                val activeRes = vm.activeResult!!
                ResultStudioScreen(
                    result = activeRes,
                    savingGallery = vm.savingGallery,
                    savingVideo = vm.savingVideo,
                    onSaveGallery = vm::saveResultImageToGallery,
                    onSaveVideo = vm::saveTimelapseToGallery,
                    onOpenSharePoster = { showSharePosterSheet = true },
                    onShareVideo = {
                        val path = vm.activeResult?.timelapseVideoPath ?: return@ResultStudioScreen
                        vm.buildShareIntent(path, "video/mp4")?.let {
                            context.startActivity(android.content.Intent.createChooser(it, "分享星轨生长视频"))
                        }
                    },
                    onBackToWorkspace = {
                        showSharePosterSheet = false
                        vm.dismissResultToWorkspace()
                    },
                    onStartNewProject = {
                        showSharePosterSheet = false
                        vm.clearWorkspace()
                        pickerVm.openSession(StarPickerMode.LIGHT_FRAMES)
                        pickerPurpose = PickerPurpose.LIGHT_REPLACE
                    }
                )
                if (showSharePosterSheet) {
                    StarCutPosterSheet(
                        result = activeRes,
                        onShareRawImage = {
                            vm.buildShareIntent(activeRes.resultImagePath, activeRes.outputFormat.mimeType)?.let {
                                OxTelemetry.track("poster_raw_shared")
                                context.startActivity(android.content.Intent.createChooser(it, "分享星轨原图"))
                            }
                        },
                        onDismiss = { showSharePosterSheet = false }
                    )
                }
            }

            vm.lightFrames.isEmpty() -> {
                HomeLandingScreen(
                    pendingDiagCount = StarCutDiagnostics.pendingCount(context),
                    updateCheckEnabled = StarCutUpdater.isUpdateCheckConfigured,
                    hasAvailableUpdate = availableUpdate != null,
                    checkingUpdate = checkingUpdate,
                    onOpenDiagnostics = { showDiagnosticsSheet = true },
                    onCheckUpdate = ::triggerManualUpdateCheck,
                    onPickLightFrames = {
                        pickerVm.openSession(StarPickerMode.LIGHT_FRAMES)
                        pickerPurpose = PickerPurpose.LIGHT_REPLACE
                    },
                    onOpenSystemFiles = {
                        pickerPurpose = PickerPurpose.LIGHT_REPLACE
                        systemDocPicker.launch(arrayOf("image/*"))
                    }
                )
            }

            else -> {
                WorkspaceScreen(
                    vm = vm,
                    imageLoader = pickerVm.imageLoader,
                    onAddMoreFrames = {
                        pickerVm.openSession(StarPickerMode.LIGHT_FRAMES)
                        pickerPurpose = PickerPurpose.LIGHT_APPEND
                    },
                    onPickDarkFrames = {
                        pickerVm.openSession(StarPickerMode.DARK_FRAMES)
                        pickerPurpose = PickerPurpose.DARK_FRAMES
                    },
                    onPickForegroundFrame = {
                        pickerVm.openSession(StarPickerMode.FOREGROUND_FRAME)
                        pickerPurpose = PickerPurpose.FOREGROUND_FRAME
                    },
                    onStartStacking = ::launchStackSafely
                )
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 84.dp, start = 16.dp, end = 16.dp)
        ) { data ->
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = StarCutPalette.SurfaceHighest,
                border = BorderStroke(1.dp, StarCutPalette.BorderStrong),
                shadowElevation = 6.dp
            ) {
                Text(
                    text = data.visuals.message,
                    color = StarCutPalette.TextPrimary,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 11.dp)
                )
            }
        }
    }

    if (showConsentDialog) {
        DiagnosticsConsentDialog(
            onEnableAuto = {
                StarCutDiagnostics.setConsent(context, DiagConsentState.AUTO_UPLOAD)
                showConsentDialog = false
                localToast = "已开启异常自动上报"
            },
            onLocalOnly = {
                StarCutDiagnostics.setConsent(context, DiagConsentState.LOCAL_ONLY)
                showConsentDialog = false
            }
        )
    }

    vm.failureDialogMessage?.let { errMsg ->
        val autoOn = StarCutDiagnostics.getConsent(context) == DiagConsentState.AUTO_UPLOAD
        AlertDialog(
            onDismissRequest = vm::dismissFailureDialog,
            containerColor = StarCutPalette.Surface,
            title = { Text("星轨合成失败", color = StarCutPalette.TextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(errMsg, color = StarCutPalette.TextPrimary, fontSize = 13.sp)
                    Text(
                        text = if (autoOn) "本次异常的脱敏堆栈已自动上报，便于快速定位修复。"
                        else "本次异常已记录在本地诊断日志中，可点击下方「查看/上报」上传排查。",
                        color = StarCutPalette.TextSecondary,
                        fontSize = 11.sp
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.dismissFailureDialog()
                    showDiagnosticsSheet = true
                }) {
                    Text("查看/上报诊断", color = StarCutPalette.StarBlue)
                }
            },
            dismissButton = {
                TextButton(onClick = vm::dismissFailureDialog) {
                    Text("知道了", color = StarCutPalette.TextSecondary)
                }
            }
        )
    }

    if (showDiagnosticsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showDiagnosticsSheet = false },
            containerColor = StarCutPalette.SurfaceLow,
            contentColor = StarCutPalette.TextPrimary
        ) {
            DiagnosticsSheetContent(onToast = { localToast = it })
        }
    }

    val pendingUpdate = availableUpdate
    if (showUpdateDialog && !showConsentDialog && pendingUpdate != null) {
        StarCutUpdateDialog(
            manifest = pendingUpdate,
            onDismissLater = {
                updatePrefs.dismissVersion(pendingUpdate.versionCode)
                showUpdateDialog = false
            },
            onToast = { localToast = it }
        )
    }
}

@Composable
private fun HomeLandingScreen(
    pendingDiagCount: Int,
    updateCheckEnabled: Boolean,
    hasAvailableUpdate: Boolean,
    checkingUpdate: Boolean,
    onOpenDiagnostics: () -> Unit,
    onCheckUpdate: () -> Unit,
    onPickLightFrames: () -> Unit,
    onOpenSystemFiles: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xFF0E1420), StarCutPalette.BgDeep, StarCutPalette.BgDeep)
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "STARCUT",
                    color = StarCutPalette.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 2.4.sp
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        onClick = onOpenDiagnostics,
                        shape = RoundedCornerShape(8.dp),
                        color = if (pendingDiagCount > 0) StarCutPalette.CometGoldContainer else StarCutPalette.Surface,
                        border = BorderStroke(
                            1.dp,
                            if (pendingDiagCount > 0) StarCutPalette.CometGold else StarCutPalette.Border
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                Icons.Rounded.BugReport,
                                contentDescription = "诊断上报",
                                tint = if (pendingDiagCount > 0) StarCutPalette.CometGold else StarCutPalette.TextMuted,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = if (pendingDiagCount > 0) "诊断 ($pendingDiagCount)" else "诊断",
                                color = if (pendingDiagCount > 0) StarCutPalette.CometGold else StarCutPalette.TextSecondary,
                                fontSize = 11.sp
                            )
                        }
                    }
                    if (updateCheckEnabled) {
                        Surface(
                            onClick = onCheckUpdate,
                            enabled = !checkingUpdate,
                            shape = RoundedCornerShape(8.dp),
                            color = if (hasAvailableUpdate) StarCutPalette.CometGoldContainer else StarCutPalette.Surface,
                            border = BorderStroke(
                                1.dp,
                                if (hasAvailableUpdate) StarCutPalette.CometGold else StarCutPalette.Border
                            )
                        ) {
                            Text(
                                text = when {
                                    checkingUpdate -> "检查中…"
                                    hasAvailableUpdate -> "发现新版本"
                                    else -> "v${BuildConfig.VERSION_NAME}"
                                },
                                color = if (hasAvailableUpdate) StarCutPalette.CometGold else StarCutPalette.TextMuted,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    } else {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = StarCutPalette.Surface,
                            border = BorderStroke(1.dp, StarCutPalette.Border)
                        ) {
                            Text(
                                text = "v${BuildConfig.VERSION_NAME}",
                                color = StarCutPalette.TextMuted,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.weight(1f))

            // Iconic StarCut impasto emblem
            Image(
                painter = painterResource(id = R.drawable.starcut_icon_imagegen),
                contentDescription = "StarCut Logo",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(104.dp)
                    .clip(RoundedCornerShape(26.dp))
                    .border(1.dp, StarCutPalette.BorderStrong, RoundedCornerShape(26.dp))
            )

            Spacer(Modifier.height(22.dp))

            Text(
                text = "StarCut",
                color = StarCutPalette.TextPrimary,
                fontSize = 28.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.5).sp
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "专业移动星轨堆栈工作台",
                color = StarCutPalette.TextSecondary,
                fontSize = 14.sp,
                textAlign = TextAlign.Center
            )

            Spacer(Modifier.height(34.dp))

            // Crisp 2x2 capability overview — restrained, informative, zero marketing fluff
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FeatureTile(
                        icon = Icons.Rounded.AutoAwesome,
                        title = "变亮 / 彗星 / 断轨填补",
                        subtitle = "16-bit 柔和拖尾与智能断隙修补",
                        modifier = Modifier.weight(1f)
                    )
                    FeatureTile(
                        icon = Icons.Rounded.Tune,
                        title = "批量缩放与统一调色",
                        subtitle = "支持像素减半 / 4K 与自动清缓存",
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FeatureTile(
                        icon = Icons.Rounded.Flare,
                        title = "车灯强光自动检出",
                        subtitle = "一键剔除污染帧，保护地景降噪",
                        modifier = Modifier.weight(1f)
                    )
                    FeatureTile(
                        icon = Icons.Rounded.SlowMotionVideo,
                        title = "星轨生长延时视频",
                        subtitle = "堆栈同时直出高清 MP4 动画",
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Spacer(Modifier.weight(1.2f))

            Button(
                onClick = onPickLightFrames,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = StarCutPalette.StarBlue,
                    contentColor = StarCutPalette.StarBlueDark
                )
            ) {
                Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, modifier = Modifier.size(19.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "选择星轨原片",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            Spacer(Modifier.height(10.dp))

            TextButton(onClick = onOpenSystemFiles) {
                Text(
                    text = "或从系统文件管理器导入",
                    color = StarCutPalette.TextSecondary,
                    fontSize = 13.sp
                )
            }
        }
    }
}

@Composable
private fun FeatureTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = StarCutPalette.Surface,
        border = BorderStroke(1.dp, StarCutPalette.Border)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = StarCutPalette.StarBlue,
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = title,
                color = StarCutPalette.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = subtitle,
                color = StarCutPalette.TextSecondary,
                fontSize = 11.sp,
                lineHeight = 15.sp
            )
        }
    }
}

@Composable
private fun ProcessingStudioScreen(
    progress: StackProgress,
    onCancel: () -> Unit
) {
    var confirmCancel by remember { mutableStateOf(false) }
    BackHandler { confirmCancel = true }

    // Decode live preview bitmap off the Main thread whenever previewRevision ticks
    var liveBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(progress.previewFilePath, progress.previewRevision) {
        val path = progress.previewFilePath ?: return@LaunchedEffect
        val decoded = withContext(Dispatchers.IO) {
            try {
                BitmapFactory.decodeFile(path)?.asImageBitmap()
            } catch (_: Throwable) {
                null
            }
        }
        if (decoded != null) liveBitmap = decoded
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(StarCutPalette.BgDeep)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(StarCutPalette.CometGold)
                )
                Text(
                    text = "前台安全堆栈运行中",
                    color = StarCutPalette.TextSecondary,
                    fontSize = 12.sp
                )
            }
            Text(
                text = "${(progress.overallProgress * 100f).roundToInt().coerceIn(0, 100)}%",
                color = StarCutPalette.StarBlue,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        Spacer(Modifier.height(20.dp))

        // Live-growing star-trail preview stage
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            shape = RoundedCornerShape(18.dp),
            color = StarCutPalette.SurfaceLow,
            border = BorderStroke(1.dp, StarCutPalette.Border)
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                val previewImg = liveBitmap
                if (previewImg != null) {
                    Image(
                        bitmap = previewImg,
                        contentDescription = "星轨生长实时预览",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xB30B0D11),
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(12.dp)
                    ) {
                        Text(
                            text = "实时生长预览",
                            color = StarCutPalette.CometGold,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(
                            color = StarCutPalette.StarBlue,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(36.dp)
                        )
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = progress.phase.label,
                            color = StarCutPalette.TextSecondary,
                            fontSize = 13.sp
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(20.dp))

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = StarCutPalette.Surface,
            border = BorderStroke(1.dp, StarCutPalette.Border)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = progress.phase.label,
                        color = StarCutPalette.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (progress.totalFrames > 0) {
                        Text(
                            text = "${progress.currentFrame} / ${progress.totalFrames}",
                            color = StarCutPalette.StarBlue,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(
                    progress = { progress.overallProgress.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                    color = StarCutPalette.StarBlue,
                    trackColor = StarCutPalette.SurfaceHighest
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = progress.detail.ifBlank { "正在流式处理像素…" },
                        color = StarCutPalette.TextSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    val etaText = progress.etaMs?.let { "剩余约 ${formatDurationShort(it)}" }
                        ?: "已耗时 ${formatDurationShort(progress.elapsedMs)}"
                    Text(
                        text = etaText,
                        color = StarCutPalette.TextMuted,
                        fontSize = 12.sp
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        OutlinedButton(
            onClick = { confirmCancel = true },
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, StarCutPalette.BorderStrong)
        ) {
            Text("取消并清理临时文件", color = StarCutPalette.TextSecondary, fontSize = 13.sp)
        }
    }

    if (confirmCancel) {
        AlertDialog(
            onDismissRequest = { confirmCancel = false },
            containerColor = StarCutPalette.Surface,
            title = { Text("终止当前星轨合成？", color = StarCutPalette.TextPrimary) },
            text = { Text("终止后会自动删除本次生成的临时预处理小图，不会残留存储占用。", color = StarCutPalette.TextSecondary) },
            confirmButton = {
                TextButton(onClick = {
                    confirmCancel = false
                    onCancel()
                }) {
                    Text("确认取消", color = StarCutPalette.Danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmCancel = false }) {
                    Text("继续合成", color = StarCutPalette.StarBlue)
                }
            }
        )
    }
}

internal fun formatDurationShort(ms: Long): String {
    val sec = (ms / 1000L).coerceAtLeast(0L)
    return if (sec < 60L) "${sec}s" else "${sec / 60}m ${sec % 60}s"
}
