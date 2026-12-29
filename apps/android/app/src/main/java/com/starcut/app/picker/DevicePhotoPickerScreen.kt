package com.starcut.app.picker

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.starcut.app.ui.StarCutPalette

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun DevicePhotoPickerScreen(
    vm: DevicePhotoPickerViewModel,
    mode: StarPickerMode,
    onClose: () -> Unit,
    onConfirm: (List<DevicePhotoMediaRow>) -> Unit,
    onUseSystemPicker: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var permanentlyDenied by remember { mutableStateOf(false) }
    var inspectPhoto by remember { mutableStateOf<DevicePhotoMediaRow?>(null) }

    LaunchedEffect(mode) {
        vm.ensureModeSynced(mode)
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        vm.refreshPermissionAndLoad(force = true)
        if (vm.permissionState == DevicePhotoPermissionState.DENIED) {
            val activity = context as? Activity
            val canAskAgain = activity != null && DevicePhotoPermissions.requiredPermissions().any { perm ->
                ActivityCompat.shouldShowRequestPermissionRationale(activity, perm)
            }
            permanentlyDenied = !canAskAgain
        } else {
            permanentlyDenied = false
        }
    }

    LaunchedEffect(vm.permissionState, vm.permissionRequestedOnce) {
        if (vm.permissionState == DevicePhotoPermissionState.DENIED && !vm.permissionRequestedOnce) {
            vm.markPermissionRequested()
            permissionLauncher.launch(DevicePhotoPermissions.requiredPermissions())
        }
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                vm.refreshPermissionAndLoad(force = false)
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    BackHandler {
        when {
            inspectPhoto != null -> inspectPhoto = null
            vm.filterSheetOpen -> vm.setFilterSheet(false)
            vm.albumSheetOpen -> vm.setAlbumSheet(false)
            else -> onClose()
        }
    }

    val rawPhotos = vm.rawAlbumPhotos
    val photos = vm.currentPhotos
    val filter = vm.filterState
    val extensionBuckets = remember(rawPhotos) { extractExtensionBuckets(rawPhotos) }
    val dateBuckets = remember(rawPhotos) { extractDateBuckets(rawPhotos) }
    val selectedOrder = remember(vm.selectedIds) {
        vm.selectedIds.withIndex().associate { (i, id) -> id to (i + 1) }
    }
    val selectedTotalBytes = remember(vm.selectedIds, vm.index, vm.fastFirstPage) {
        vm.selectedRows().sumOf { it.sizeBytes }
    }
    val allVisibleSelected = remember(photos, selectedOrder) {
        photos.isNotEmpty() && photos.all { it.id in selectedOrder }
    }
    val gridState = rememberLazyGridState()
    val canConfirm = vm.selectedIds.size >= StarPickerSelectionPolicy.minCount(mode)

    Scaffold(
        modifier = modifier.fillMaxSize(),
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
                        .height(54.dp)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = StarCutPalette.TextPrimary)
                    }
                    Surface(
                        onClick = { vm.setAlbumSheet(true) },
                        shape = RoundedCornerShape(20.dp),
                        color = StarCutPalette.SurfaceHigh,
                        border = BorderStroke(1.dp, StarCutPalette.Border)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = vm.currentAlbum?.title ?: mode.title,
                                color = StarCutPalette.TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (filter.hasAnyFilter) "(${photos.size}/${rawPhotos.size})" else "(${photos.size})",
                                color = if (filter.hasAnyFilter) StarCutPalette.CometGold else StarCutPalette.TextSecondary,
                                fontSize = 12.sp
                            )
                            Icon(
                                Icons.Rounded.KeyboardArrowDown,
                                contentDescription = "切换相册",
                                tint = StarCutPalette.TextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    if (vm.permissionState == DevicePhotoPermissionState.LIMITED) {
                        TextButton(
                            onClick = { permissionLauncher.launch(DevicePhotoPermissions.requiredPermissions()) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            Text("扩展权限", color = StarCutPalette.StarBlue, fontSize = 12.sp)
                        }
                    }
                    TextButton(onClick = onUseSystemPicker) {
                        Text("文件管理器", color = StarCutPalette.TextSecondary, fontSize = 12.sp)
                    }
                }

                // Quick album chips + star-trail batch helpers
                if (vm.permissionState != DevicePhotoPermissionState.DENIED) {
                    if (vm.index.quickAlbums.isNotEmpty()) {
                        LazyRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 8.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(vm.index.quickAlbums, key = { it.key }) { album ->
                                val active = album.key == vm.selectedAlbumKey
                                FilterChip(
                                    selected = active,
                                    onClick = { vm.selectAlbum(album.key) },
                                    label = {
                                        Text(
                                            "${album.title} ${album.count}",
                                            fontSize = 12.sp,
                                            maxLines = 1
                                        )
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        containerColor = StarCutPalette.Surface,
                                        labelColor = StarCutPalette.TextSecondary,
                                        selectedContainerColor = StarCutPalette.StarBlueContainer,
                                        selectedLabelColor = StarCutPalette.StarBlue
                                    ),
                                    border = FilterChipDefaults.filterChipBorder(
                                        enabled = true,
                                        selected = active,
                                        borderColor = StarCutPalette.Border,
                                        selectedBorderColor = StarCutPalette.StarBlue.copy(alpha = 0.6f)
                                    )
                                )
                            }
                        }
                    }

                    // Utility bar: Filter & Sort (always available) + Range Select & Select All (multi-select)
                    if (rawPhotos.isNotEmpty()) {
                        LazyRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 8.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            // Filter & Sort Sheet Trigger
                            item {
                                val filterActive = filter.hasAnyFilter || filter.hasCustomSort
                                Surface(
                                    onClick = { vm.setFilterSheet(true) },
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (filterActive) StarCutPalette.CometGoldContainer else StarCutPalette.Surface,
                                    border = BorderStroke(
                                        1.dp,
                                        if (filterActive) StarCutPalette.CometGold else StarCutPalette.Border
                                    )
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Icon(
                                            Icons.Rounded.FilterList,
                                            contentDescription = "筛选与排序",
                                            tint = if (filterActive) StarCutPalette.CometGold else StarCutPalette.TextSecondary,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Text(
                                            text = when {
                                                filter.activeFilterCount > 0 -> "筛选 (${filter.activeFilterCount})"
                                                filter.hasCustomSort -> "已排序"
                                                else -> "筛选"
                                            },
                                            color = if (filterActive) StarCutPalette.CometGold else StarCutPalette.TextSecondary,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                    }
                                }
                            }

                            // Quick 1-tap extension chips when current album mixes multiple formats (e.g. JPG + ARW)
                            if (extensionBuckets.size > 1 && !filter.hasAnyFilter) {
                                items(extensionBuckets.take(3), key = { "quick_ext_${it.extension}" }) { bucket ->
                                    Surface(
                                        onClick = { vm.toggleExtensionFilter(bucket.extension) },
                                        shape = RoundedCornerShape(10.dp),
                                        color = StarCutPalette.Surface,
                                        border = BorderStroke(1.dp, StarCutPalette.Border)
                                    ) {
                                        Text(
                                            text = "${bucket.extension} ${bucket.count}",
                                            color = StarCutPalette.TextSecondary,
                                            fontSize = 12.sp,
                                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)
                                        )
                                    }
                                }
                            }

                            if (!StarPickerSelectionPolicy.isSingleSelect(mode) && photos.isNotEmpty()) {
                                item {
                                    Surface(
                                        onClick = { vm.toggleRangeMode() },
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (vm.rangeModeActive) StarCutPalette.CometGoldContainer else StarCutPalette.Surface,
                                        border = BorderStroke(
                                            1.dp,
                                            if (vm.rangeModeActive) StarCutPalette.CometGold else StarCutPalette.Border
                                        )
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Icon(
                                                Icons.Rounded.LinearScale,
                                                contentDescription = null,
                                                tint = if (vm.rangeModeActive) StarCutPalette.CometGold else StarCutPalette.TextSecondary,
                                                modifier = Modifier.size(15.dp)
                                            )
                                            Text(
                                                text = when {
                                                    vm.rangeModeActive && vm.rangeAnchorId == null -> "点选连选起点"
                                                    vm.rangeModeActive -> "点选连选终点"
                                                    else -> "范围连选"
                                                },
                                                color = if (vm.rangeModeActive) StarCutPalette.CometGold else StarCutPalette.TextSecondary,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Medium
                                            )
                                        }
                                    }
                                }

                                item {
                                    Surface(
                                        onClick = { vm.selectAllInCurrentAlbum() },
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (allVisibleSelected) StarCutPalette.StarBlueContainer else StarCutPalette.Surface,
                                        border = BorderStroke(
                                            1.dp,
                                            if (allVisibleSelected) StarCutPalette.StarBlue else StarCutPalette.Border
                                        )
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Icon(
                                                if (allVisibleSelected) Icons.Rounded.Deselect else Icons.Rounded.SelectAll,
                                                contentDescription = null,
                                                tint = if (allVisibleSelected) StarCutPalette.StarBlue else StarCutPalette.TextSecondary,
                                                modifier = Modifier.size(15.dp)
                                            )
                                            Text(
                                                text = when {
                                                    allVisibleSelected -> "取消全选"
                                                    filter.hasAnyFilter -> "全选筛选结果 (${photos.size})"
                                                    else -> "全选当前相册 (${photos.size})"
                                                },
                                                color = if (allVisibleSelected) StarCutPalette.StarBlue else StarCutPalette.TextSecondary,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Medium
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Active filter tags bar with 1-tap removal
                        if (filter.hasAnyFilter || filter.hasCustomSort) {
                            ActiveFilterTagsStrip(
                                filter = filter,
                                onRemoveExt = vm::toggleExtensionFilter,
                                onClearSize = { vm.updateFilter { it.copy(sizePreset = PickerSizePreset.ANY) } },
                                onClearRecency = { vm.updateFilter { it.copy(recencyPreset = PickerRecencyPreset.ALL) } },
                                onRemoveDate = vm::toggleDateFilter,
                                onClearHour = { vm.updateFilter { it.copy(hourPreset = PickerHourPreset.ALL_DAY) } },
                                onClearName = { vm.updateFilter { it.copy(nameQuery = "") } },
                                onClearSort = { vm.updateFilter { it.copy(sortOrder = PickerSortOrder.NEWEST_FIRST) } },
                                onResetAll = vm::resetAllFilterAndSort
                            )
                        }
                    }
                }
                HorizontalDivider(color = StarCutPalette.Border, thickness = 0.5.dp)
            }
        },
        bottomBar = {
            Surface(
                color = StarCutPalette.SurfaceLow,
                tonalElevation = 0.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.navigationBarsPadding()) {
                    HorizontalDivider(color = StarCutPalette.Border, thickness = 0.5.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = mode.title,
                                color = StarCutPalette.TextSecondary,
                                fontSize = 11.sp
                            )
                            Text(
                                text = if (vm.selectedIds.isEmpty()) {
                                    "长按缩略图可放大核对"
                                } else {
                                    val sizeHint = if (selectedTotalBytes > 0L) " · 共 ${formatSizeShort(selectedTotalBytes)}" else ""
                                    "已选 ${vm.selectedIds.size} 张$sizeHint"
                                },
                                color = StarCutPalette.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (vm.selectedIds.isNotEmpty()) {
                            TextButton(onClick = { vm.clearSelection() }) {
                                Text("清空", color = StarCutPalette.TextSecondary)
                            }
                        }
                        Button(
                            onClick = { onConfirm(vm.selectedRows()) },
                            enabled = canConfirm,
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = StarCutPalette.StarBlue,
                                contentColor = StarCutPalette.StarBlueDark,
                                disabledContainerColor = StarCutPalette.SurfaceHighest,
                                disabledContentColor = StarCutPalette.TextMuted
                            )
                        ) {
                            Text(
                                text = StarPickerSelectionPolicy.confirmLabel(mode, vm.selectedIds.size),
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp
                            )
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
        ) {
            when {
                vm.permissionState == DevicePhotoPermissionState.DENIED -> {
                    PickerPermissionPrompt(
                        permanentlyDenied = permanentlyDenied,
                        onRequest = {
                            vm.markPermissionRequested()
                            permissionLauncher.launch(DevicePhotoPermissions.requiredPermissions())
                        },
                        onOpenSettings = {
                            context.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                    data = Uri.fromParts("package", context.packageName, null)
                                }
                            )
                        },
                        onUseSystemPicker = onUseSystemPicker
                    )
                }

                vm.loadingInitial && photos.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = StarCutPalette.StarBlue, strokeWidth = 2.5.dp)
                    }
                }

                vm.loadError != null && photos.isEmpty() -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(vm.loadError.orEmpty(), color = StarCutPalette.TextSecondary)
                        Spacer(Modifier.height(12.dp))
                        FilledTonalButton(onClick = { vm.refreshPermissionAndLoad(force = true) }) {
                            Text("重新加载")
                        }
                    }
                }

                photos.isEmpty() -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            if (filter.hasAnyFilter) Icons.Rounded.FilterListOff else Icons.Rounded.PhotoLibrary,
                            contentDescription = null,
                            tint = StarCutPalette.TextMuted,
                            modifier = Modifier.size(44.dp)
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = if (filter.hasAnyFilter) "当前筛选条件下没有匹配的照片" else "当前相册暂无照片",
                            color = StarCutPalette.TextSecondary
                        )
                        if (filter.hasAnyFilter) {
                            Spacer(Modifier.height(14.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedButton(onClick = { vm.setFilterSheet(true) }) {
                                    Text("调整筛选", color = StarCutPalette.TextPrimary)
                                }
                                FilledTonalButton(
                                    onClick = vm::clearFilters,
                                    colors = ButtonDefaults.filledTonalButtonColors(
                                        containerColor = StarCutPalette.StarBlueContainer,
                                        contentColor = StarCutPalette.StarBlue
                                    )
                                ) {
                                    Text("清空筛选")
                                }
                            }
                        }
                    }
                }

                else -> {
                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Fixed(4),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(2.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        itemsIndexed(
                            items = photos,
                            key = { _, row -> row.id }
                        ) { _, photo ->
                            val order = selectedOrder[photo.id]
                            val isRangeAnchor = vm.rangeAnchorId == photo.id
                            PickerPhotoCell(
                                photo = photo,
                                selectionOrder = order,
                                isRangeAnchor = isRangeAnchor,
                                imageLoader = vm.imageLoader,
                                onClick = { vm.onPhotoTap(photo.id) },
                                onLongClick = { inspectPhoto = photo }
                            )
                        }
                    }
                }
            }

            // Fullscreen quick-inspect lightbox
            AnimatedVisibility(
                visible = inspectPhoto != null,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                inspectPhoto?.let { photo ->
                    val order = selectedOrder[photo.id]
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xF2080A0D))
                            .clickable { inspectPhoto = null }
                    ) {
                        AsyncImage(
                            model = ImageRequest.Builder(context)
                                .data(devicePhotoContentUri(photo.id))
                                .crossfade(true)
                                .build(),
                            imageLoader = vm.imageLoader,
                            contentDescription = photo.displayName,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.TopCenter)
                                .background(Color(0xB30B0D11))
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = photo.displayName.ifBlank { "照片 #${photo.id}" },
                                    color = StarCutPalette.TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (photo.width > 0 && photo.height > 0) {
                                    Text(
                                        text = "${photo.width}×${photo.height} · ${formatSizeShort(photo.sizeBytes)}",
                                        color = StarCutPalette.TextSecondary,
                                        fontSize = 11.sp
                                    )
                                }
                            }
                            FilledTonalButton(
                                onClick = { vm.onPhotoTap(photo.id) },
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = if (order != null) StarCutPalette.StarBlue else StarCutPalette.SurfaceHigh,
                                    contentColor = if (order != null) StarCutPalette.StarBlueDark else StarCutPalette.TextPrimary
                                )
                            ) {
                                Text(if (order != null) "已选 #$order" else "选中此张", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }

    if (vm.albumSheetOpen) {
        ModalBottomSheet(
            onDismissRequest = { vm.setAlbumSheet(false) },
            containerColor = StarCutPalette.SurfaceLow,
            contentColor = StarCutPalette.TextPrimary
        ) {
            AlbumPickerSheetContent(vm = vm)
        }
    }

    if (vm.filterSheetOpen) {
        ModalBottomSheet(
            onDismissRequest = { vm.setFilterSheet(false) },
            containerColor = StarCutPalette.SurfaceLow,
            contentColor = StarCutPalette.TextPrimary
        ) {
            PhotoFilterSheetContent(
                filter = filter,
                extensionBuckets = extensionBuckets,
                dateBuckets = dateBuckets,
                matchedCount = photos.size,
                totalCount = rawPhotos.size,
                onToggleExtension = vm::toggleExtensionFilter,
                onToggleDate = vm::toggleDateFilter,
                onUpdateFilter = vm::updateFilter,
                onResetAll = vm::resetAllFilterAndSort,
                onDone = { vm.setFilterSheet(false) }
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PickerPhotoCell(
    photo: DevicePhotoMediaRow,
    selectionOrder: Int?,
    isRangeAnchor: Boolean,
    imageLoader: coil.ImageLoader,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val context = LocalContext.current
    val isSelected = selectionOrder != null
    val request = remember(photo.id, photo.dateModifiedSec) {
        ImageRequest.Builder(context)
            .data(MediaStoreThumbKey(photo.id, photo.dateModifiedSec, 280))
            .build()
    }
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .background(StarCutPalette.Surface)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .then(
                when {
                    isRangeAnchor -> Modifier.border(2.dp, StarCutPalette.CometGold)
                    isSelected -> Modifier.border(2.dp, StarCutPalette.StarBlue)
                    else -> Modifier
                }
            )
    ) {
        AsyncImage(
            model = request,
            imageLoader = imageLoader,
            contentDescription = photo.displayName,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
        if (isSelected) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(StarCutPalette.StarBlue.copy(alpha = 0.14f))
            )
        }
        // Non-JPG format badge (e.g. ARW / DNG / PNG / HEIF)
        photo.formatBadge?.let { badge ->
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = Color(0xCC0D1117),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(4.dp)
            ) {
                Text(
                    text = badge,
                    color = StarCutPalette.CometGold,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                )
            }
        }
        // Compact file-size tag when >= 1 MB so photographers can spot full-res vs compressed shots at a glance
        if (photo.sizeBytes >= 1024L * 1024L) {
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = Color(0xB30D1117),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
            ) {
                Text(
                    text = formatSizeShort(photo.sizeBytes).replace(" MB", "M").replace(" GB", "G"),
                    color = StarCutPalette.TextSecondary,
                    fontSize = 8.5.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                )
            }
        }
        // Selection order circle
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(5.dp)
                .size(22.dp)
                .clip(CircleShape)
                .background(
                    when {
                        isRangeAnchor -> StarCutPalette.CometGold
                        isSelected -> StarCutPalette.StarBlue
                        else -> Color(0x8814181F)
                    }
                )
                .border(
                    width = 1.dp,
                    color = if (isSelected || isRangeAnchor) Color.Transparent else Color(0x99FFFFFF),
                    shape = CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            if (isSelected) {
                Text(
                    text = selectionOrder.toString(),
                    color = StarCutPalette.StarBlueDark,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun AlbumPickerSheetContent(vm: DevicePhotoPickerViewModel) {
    val context = LocalContext.current
    val filtered = remember(vm.index.albums, vm.albumQuery, vm.albumFilterTab) {
        filterDevicePhotoAlbums(vm.index.albums, vm.albumQuery, vm.albumFilterTab)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(0.75f)
            .padding(horizontal = 16.dp)
    ) {
        Text(
            text = "选择相册或文件夹 (${vm.totalFolderCount})",
            color = StarCutPalette.TextPrimary,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(10.dp))
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = StarCutPalette.SurfaceHigh,
            border = BorderStroke(1.dp, StarCutPalette.Border),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Rounded.Search, contentDescription = null, tint = StarCutPalette.TextMuted, modifier = Modifier.size(18.dp))
                Box(modifier = Modifier.weight(1f)) {
                    if (vm.albumQuery.isEmpty()) {
                        Text("搜索文件夹名称或路径…", color = StarCutPalette.TextMuted, fontSize = 13.sp)
                    }
                    BasicTextField(
                        value = vm.albumQuery,
                        onValueChange = vm::updateAlbumQuery,
                        singleLine = true,
                        textStyle = TextStyle(color = StarCutPalette.TextPrimary, fontSize = 13.sp),
                        cursorBrush = SolidColor(StarCutPalette.StarBlue),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (vm.albumQuery.isNotEmpty()) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = "清除",
                        tint = StarCutPalette.TextMuted,
                        modifier = Modifier
                            .size(18.dp)
                            .clickable { vm.updateAlbumQuery("") }
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            items(filtered, key = { it.key }) { album ->
                val active = album.key == vm.selectedAlbumKey
                val selectedHere = vm.selectedCountInAlbum(album)
                val coverReq = remember(album.coverPhotoId, album.latestModifiedSec) {
                    ImageRequest.Builder(context)
                        .data(MediaStoreThumbKey(album.coverPhotoId, album.latestModifiedSec, 140))
                        .build()
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (active) StarCutPalette.StarBlueContainer.copy(alpha = 0.5f) else Color.Transparent)
                        .clickable { vm.selectAlbum(album.key) }
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    AsyncImage(
                        model = coverReq,
                        imageLoader = vm.imageLoader,
                        contentDescription = album.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(StarCutPalette.SurfaceHigh)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = album.title,
                            color = StarCutPalette.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (album.showPathSubtitle) {
                            Text(
                                text = album.relativePath,
                                color = StarCutPalette.TextMuted,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (selectedHere > 0) {
                        Surface(shape = CircleShape, color = StarCutPalette.StarBlue) {
                            Text(
                                text = selectedHere.toString(),
                                color = StarCutPalette.StarBlueDark,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Text(
                        text = "${album.count}",
                        color = StarCutPalette.TextSecondary,
                        fontSize = 13.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun PickerPermissionPrompt(
    permanentlyDenied: Boolean,
    onRequest: () -> Unit,
    onOpenSettings: () -> Unit,
    onUseSystemPicker: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            Icons.Rounded.PermMedia,
            contentDescription = null,
            tint = StarCutPalette.StarBlue,
            modifier = Modifier.size(44.dp)
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = "需要相册访问权限以批量导入星轨序列",
            color = StarCutPalette.TextPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "授权后可按文件夹全选或范围连选上百张星轨原片；你也可以直接使用系统文件管理器选择。",
            color = StarCutPalette.TextSecondary,
            fontSize = 13.sp
        )
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = if (permanentlyDenied) onOpenSettings else onRequest,
                colors = ButtonDefaults.buttonColors(
                    containerColor = StarCutPalette.StarBlue,
                    contentColor = StarCutPalette.StarBlueDark
                )
            ) {
                Text(if (permanentlyDenied) "前往系统设置" else "授予相册权限")
            }
            OutlinedButton(onClick = onUseSystemPicker) {
                Text("系统选择", color = StarCutPalette.TextPrimary)
            }
        }
    }
}

internal fun formatSizeShort(bytes: Long): String = when {
    bytes <= 0L -> ""
    bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
    bytes < 1024L * 1024L * 1024L -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
    else -> String.format("%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
}
