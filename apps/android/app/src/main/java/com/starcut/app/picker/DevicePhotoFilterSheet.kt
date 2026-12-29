package com.starcut.app.picker

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.starcut.app.ui.StarCutPalette
import kotlin.math.roundToInt

/**
 * Compact active-filter pill strip rendered directly above the photo grid
 * so every active condition can be seen and removed in 1 tap.
 */
@Composable
internal fun ActiveFilterTagsStrip(
    filter: DevicePhotoFilterState,
    onRemoveExt: (String) -> Unit,
    onClearSize: () -> Unit,
    onClearRecency: () -> Unit,
    onRemoveDate: (String) -> Unit,
    onClearHour: () -> Unit,
    onClearName: () -> Unit,
    onClearSort: () -> Unit,
    onResetAll: () -> Unit
) {
    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
        contentPadding = PaddingValues(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        items(filter.extensions.sorted(), key = { "tag_ext_$it" }) { ext ->
            RemovableTag(label = ".$ext", onRemove = { onRemoveExt(ext) })
        }
        if (filter.sizePreset != PickerSizePreset.ANY) {
            item(key = "tag_size") {
                val label = if (filter.sizePreset == PickerSizePreset.CUSTOM) {
                    "${filter.customMinMb.roundToInt()}–${filter.customMaxMb.roundToInt()} MB"
                } else filter.sizePreset.label
                RemovableTag(label = label, onRemove = onClearSize)
            }
        }
        if (filter.recencyPreset != PickerRecencyPreset.ALL) {
            item(key = "tag_recency") {
                RemovableTag(label = filter.recencyPreset.label, onRemove = onClearRecency)
            }
        }
        items(filter.selectedDateKeys.sortedDescending(), key = { "tag_date_$it" }) { dateKey ->
            RemovableTag(label = dateKey.removePrefix("20").replace('-', '/'), onRemove = { onRemoveDate(dateKey) })
        }
        if (filter.hourPreset != PickerHourPreset.ALL_DAY) {
            item(key = "tag_hour") {
                val label = if (filter.hourPreset == PickerHourPreset.NIGHT_ONLY) {
                    "夜间 18:00–06:00"
                } else {
                    String.format("%02d:00–%02d:59", filter.customStartHour, filter.customEndHour)
                }
                RemovableTag(label = label, onRemove = onClearHour)
            }
        }
        if (filter.nameQuery.isNotBlank()) {
            item(key = "tag_name") {
                RemovableTag(label = "名称:${filter.nameQuery.trim()}", onRemove = onClearName)
            }
        }
        if (filter.hasCustomSort) {
            item(key = "tag_sort") {
                RemovableTag(label = filter.sortOrder.label, onRemove = onClearSort, isSort = true)
            }
        }
        item(key = "tag_reset") {
            Text(
                text = "清空",
                color = StarCutPalette.TextSecondary,
                fontSize = 11.sp,
                modifier = Modifier
                    .clickable(onClick = onResetAll)
                    .padding(horizontal = 6.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun RemovableTag(
    label: String,
    onRemove: () -> Unit,
    isSort: Boolean = false
) {
    val bg = if (isSort) StarCutPalette.StarBlueContainer else StarCutPalette.CometGoldContainer
    val fg = if (isSort) StarCutPalette.StarBlue else StarCutPalette.CometGold
    Surface(
        onClick = onRemove,
        shape = RoundedCornerShape(8.dp),
        color = bg,
        border = BorderStroke(0.6.dp, fg.copy(alpha = 0.6f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(text = label, color = fg, fontSize = 11.sp, fontWeight = FontWeight.Medium)
            Icon(Icons.Rounded.Close, contentDescription = "移除", tint = fg, modifier = Modifier.size(12.dp))
        }
    }
}

/**
 * Commercial-grade darkroom Filter & Sort ModalBottomSheet:
 * Extension, File Size (presets + MB range slider), Capture Time (recency, date buckets,
 * night/custom hour window with overnight wrap), Filename keyword, and Sort order.
 */
@Composable
internal fun PhotoFilterSheetContent(
    filter: DevicePhotoFilterState,
    extensionBuckets: List<PickerExtensionBucket>,
    dateBuckets: List<PickerDateBucket>,
    matchedCount: Int,
    totalCount: Int,
    onToggleExtension: (String) -> Unit,
    onToggleDate: (String) -> Unit,
    onUpdateFilter: ((DevicePhotoFilterState) -> DevicePhotoFilterState) -> Unit,
    onResetAll: () -> Unit,
    onDone: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(0.84f)
            .padding(horizontal = 16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    text = "筛选与排序",
                    color = StarCutPalette.TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "当前相册匹配 $matchedCount / $totalCount 张",
                    color = StarCutPalette.TextSecondary,
                    fontSize = 11.sp
                )
            }
            if (filter.hasAnyFilter || filter.hasCustomSort) {
                TextButton(onClick = onResetAll) {
                    Text("重置全部", color = StarCutPalette.StarBlue, fontSize = 12.sp)
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(bottom = 16.dp)
        ) {
            // 1. File Extension (multi-select, dynamically shows real extensions in current album)
            if (extensionBuckets.isNotEmpty()) {
                item {
                    FilterSection(
                        title = "文件后缀",
                        hint = if (filter.extensions.isEmpty()) "不限（可多选，例如仅选 JPG 排除 ARW）"
                        else "已选 ${filter.extensions.sorted().joinToString(" / ")}"
                    ) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(extensionBuckets, key = { it.extension }) { bucket ->
                                val selected = bucket.extension in filter.extensions
                                SheetChoiceChip(
                                    label = "${bucket.extension} (${bucket.count})",
                                    selected = selected,
                                    accentGold = bucket.extension != "JPG",
                                    onClick = { onToggleExtension(bucket.extension) }
                                )
                            }
                        }
                    }
                }
            }

            // 2. File Size (quick presets + custom MB range slider)
            item {
                FilterSection(
                    title = "文件大小",
                    hint = when (filter.sizePreset) {
                        PickerSizePreset.ANY -> "过滤缩略图或按体积挑出相机原片"
                        PickerSizePreset.CUSTOM -> "当前区间：${filter.customMinMb.roundToInt()} MB ~ " +
                            if (filter.customMaxMb >= 79.95f) "不限上限" else "${filter.customMaxMb.roundToInt()} MB"
                        else -> filter.sizePreset.label
                    }
                ) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(PickerSizePreset.entries, key = { it.name }) { preset ->
                            SheetChoiceChip(
                                label = preset.label,
                                selected = filter.sizePreset == preset,
                                onClick = { onUpdateFilter { it.copy(sizePreset = preset) } }
                            )
                        }
                    }
                    if (filter.sizePreset == PickerSizePreset.CUSTOM) {
                        Spacer(Modifier.height(10.dp))
                        RangeSlider(
                            value = filter.customMinMb..filter.customMaxMb,
                            onValueChange = { range ->
                                val lo = range.start.roundToInt().toFloat().coerceIn(0f, 80f)
                                val hi = range.endInclusive.roundToInt().toFloat().coerceIn(lo, 80f)
                                onUpdateFilter { it.copy(customMinMb = lo, customMaxMb = hi) }
                            },
                            valueRange = 0f..80f,
                            colors = SliderDefaults.colors(
                                thumbColor = StarCutPalette.StarBlue,
                                activeTrackColor = StarCutPalette.StarBlue,
                                inactiveTrackColor = StarCutPalette.SurfaceHighest
                            )
                        )
                    }
                }
            }

            // 3. Capture Time (recency + actual shooting dates + night / custom hour window)
            item {
                FilterSection(
                    title = "拍摄时间",
                    hint = "支持按最近时间、具体拍摄日期及夜间/自定义时段组合筛选"
                ) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(PickerRecencyPreset.entries, key = { it.name }) { preset ->
                            SheetChoiceChip(
                                label = preset.label,
                                selected = filter.recencyPreset == preset,
                                onClick = { onUpdateFilter { it.copy(recencyPreset = preset) } }
                            )
                        }
                    }

                    if (dateBuckets.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = "按拍摄日期（可多选，跨零点星轨可连选两天）",
                            color = StarCutPalette.TextMuted,
                            fontSize = 11.sp
                        )
                        Spacer(Modifier.height(6.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(dateBuckets, key = { it.dateKey }) { bucket ->
                                SheetChoiceChip(
                                    label = "${bucket.displayLabel} (${bucket.count})",
                                    selected = bucket.dateKey in filter.selectedDateKeys,
                                    accentGold = true,
                                    onClick = { onToggleDate(bucket.dateKey) }
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "按拍摄时段（支持跨午夜，如 21:00–03:59）",
                        color = StarCutPalette.TextMuted,
                        fontSize = 11.sp
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PickerHourPreset.entries.forEach { preset ->
                            SheetChoiceChip(
                                label = preset.label,
                                selected = filter.hourPreset == preset,
                                accentGold = preset != PickerHourPreset.ALL_DAY,
                                onClick = { onUpdateFilter { it.copy(hourPreset = preset) } }
                            )
                        }
                    }

                    if (filter.hourPreset == PickerHourPreset.CUSTOM) {
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            HourStepperBox(
                                label = "起始小时",
                                hour = filter.customStartHour,
                                onDelta = { d ->
                                    onUpdateFilter { it.copy(customStartHour = (it.customStartHour + d + 24) % 24) }
                                },
                                modifier = Modifier.weight(1f)
                            )
                            HourStepperBox(
                                label = "结束小时（含）",
                                hour = filter.customEndHour,
                                onDelta = { d ->
                                    onUpdateFilter { it.copy(customEndHour = (it.customEndHour + d + 24) % 24) }
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            // 4. Filename keyword filter
            item {
                FilterSection(title = "文件名关键词", hint = "例如 DSC、IMG、STAR，不区分大小写") {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = StarCutPalette.SurfaceHigh,
                        border = BorderStroke(1.dp, StarCutPalette.Border),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Rounded.Search, contentDescription = null, tint = StarCutPalette.TextMuted, modifier = Modifier.size(16.dp))
                            Box(modifier = Modifier.weight(1f)) {
                                if (filter.nameQuery.isEmpty()) {
                                    Text("输入文件名关键字…", color = StarCutPalette.TextMuted, fontSize = 13.sp)
                                }
                                BasicTextField(
                                    value = filter.nameQuery,
                                    onValueChange = { q -> onUpdateFilter { it.copy(nameQuery = q) } },
                                    singleLine = true,
                                    textStyle = TextStyle(color = StarCutPalette.TextPrimary, fontSize = 13.sp),
                                    cursorBrush = SolidColor(StarCutPalette.StarBlue),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            if (filter.nameQuery.isNotEmpty()) {
                                Icon(
                                    Icons.Rounded.Close,
                                    contentDescription = "清除",
                                    tint = StarCutPalette.TextMuted,
                                    modifier = Modifier
                                        .size(16.dp)
                                        .clickable { onUpdateFilter { it.copy(nameQuery = "") } }
                                )
                            }
                        }
                    }
                }
            }

            // 5. Sort Order
            item {
                FilterSection(title = "排列顺序") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(PickerSortOrder.entries, key = { it.name }) { order ->
                            SheetChoiceChip(
                                label = order.label,
                                selected = filter.sortOrder == order,
                                onClick = { onUpdateFilter { it.copy(sortOrder = order) } }
                            )
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = StarCutPalette.Border, thickness = 0.5.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = onResetAll,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, StarCutPalette.BorderStrong),
                modifier = Modifier
                    .weight(0.36f)
                    .height(46.dp)
            ) {
                Text("清空筛选", color = StarCutPalette.TextSecondary, fontSize = 13.sp)
            }
            Button(
                onClick = onDone,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = StarCutPalette.StarBlue,
                    contentColor = StarCutPalette.StarBlueDark
                ),
                modifier = Modifier
                    .weight(0.64f)
                    .height(46.dp)
            ) {
                Text(
                    text = "查看匹配结果 ($matchedCount)",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun FilterSection(
    title: String,
    hint: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title,
            color = StarCutPalette.TextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold
        )
        if (!hint.isNullOrBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(text = hint, color = StarCutPalette.TextMuted, fontSize = 11.sp)
        }
        Spacer(Modifier.height(8.dp))
        content()
    }
}

@Composable
private fun SheetChoiceChip(
    label: String,
    selected: Boolean,
    accentGold: Boolean = false,
    onClick: () -> Unit
) {
    val activeBg = if (accentGold) StarCutPalette.CometGoldContainer else StarCutPalette.StarBlueContainer
    val activeFg = if (accentGold) StarCutPalette.CometGold else StarCutPalette.StarBlue
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = if (selected) activeBg else StarCutPalette.Surface,
        border = BorderStroke(1.dp, if (selected) activeFg.copy(alpha = 0.7f) else StarCutPalette.Border)
    ) {
        Text(
            text = label,
            color = if (selected) activeFg else StarCutPalette.TextSecondary,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp)
        )
    }
}

@Composable
private fun HourStepperBox(
    label: String,
    hour: Int,
    onDelta: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = StarCutPalette.Surface,
        border = BorderStroke(1.dp, StarCutPalette.Border),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(onClick = { onDelta(-1) }, modifier = Modifier.size(30.dp)) {
                Icon(Icons.Rounded.Remove, contentDescription = "减1小时", tint = StarCutPalette.TextSecondary, modifier = Modifier.size(16.dp))
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(label, color = StarCutPalette.TextMuted, fontSize = 10.sp)
                Text(
                    text = String.format("%02d:00", hour),
                    color = StarCutPalette.CometGold,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            IconButton(onClick = { onDelta(1) }, modifier = Modifier.size(30.dp)) {
                Icon(Icons.Rounded.Add, contentDescription = "加1小时", tint = StarCutPalette.TextSecondary, modifier = Modifier.size(16.dp))
            }
        }
    }
}
