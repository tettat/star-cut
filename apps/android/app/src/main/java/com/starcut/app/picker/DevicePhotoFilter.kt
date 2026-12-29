package com.starcut.app.picker

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal enum class PickerSizePreset(val label: String, val minBytes: Long?, val maxBytes: Long?) {
    ANY("不限大小", null, null),
    OVER_1MB("≥ 1 MB", 1L * 1024 * 1024, null),
    OVER_5MB("≥ 5 MB", 5L * 1024 * 1024, null),
    OVER_10MB("≥ 10 MB", 10L * 1024 * 1024, null),
    OVER_20MB("≥ 20 MB", 20L * 1024 * 1024, null),
    UNDER_5MB("≤ 5 MB", null, 5L * 1024 * 1024),
    CUSTOM("自定义", null, null)
}

internal enum class PickerRecencyPreset(val label: String, val windowMs: Long?) {
    ALL("不限时间", null),
    LAST_24H("近 24 小时", 24L * 3600_000L),
    LAST_3D("近 3 天", 3L * 24L * 3600_000L),
    LAST_7D("近 7 天", 7L * 24L * 3600_000L),
    LAST_30D("近 30 天", 30L * 24L * 3600_000L)
}

internal enum class PickerHourPreset(val label: String) {
    ALL_DAY("全天"),
    NIGHT_ONLY("夜间 18–06时"),
    CUSTOM("自定义时段")
}

internal enum class PickerSortOrder(val label: String) {
    NEWEST_FIRST("最新优先"),
    OLDEST_FIRST("最早优先（拍摄顺序）"),
    SIZE_DESC("体积从大到小"),
    NAME_ASC("文件名 A→Z")
}

internal data class PickerExtensionBucket(
    val extension: String,
    val count: Int
)

internal data class PickerDateBucket(
    val dateKey: String,     // yyyy-MM-dd
    val displayLabel: String, // MM-dd
    val count: Int
)

internal data class DevicePhotoFilterState(
    val extensions: Set<String> = emptySet(),
    val sizePreset: PickerSizePreset = PickerSizePreset.ANY,
    val customMinMb: Float = 0f,
    val customMaxMb: Float = 80f,
    val recencyPreset: PickerRecencyPreset = PickerRecencyPreset.ALL,
    val selectedDateKeys: Set<String> = emptySet(),
    val hourPreset: PickerHourPreset = PickerHourPreset.ALL_DAY,
    val customStartHour: Int = 20, // inclusive 0..23, supports overnight wrap (e.g. 20 -> 4)
    val customEndHour: Int = 5,    // inclusive 0..23
    val nameQuery: String = "",
    val sortOrder: PickerSortOrder = PickerSortOrder.NEWEST_FIRST
) {
    val activeFilterCount: Int
        get() {
            var count = 0
            if (extensions.isNotEmpty()) count++
            if (sizePreset != PickerSizePreset.ANY) count++
            if (recencyPreset != PickerRecencyPreset.ALL) count++
            if (selectedDateKeys.isNotEmpty()) count++
            if (hourPreset != PickerHourPreset.ALL_DAY) count++
            if (nameQuery.isNotBlank()) count++
            return count
        }

    val hasAnyFilter: Boolean
        get() = activeFilterCount > 0

    val hasCustomSort: Boolean
        get() = sortOrder != PickerSortOrder.NEWEST_FIRST

    val effectiveMinBytes: Long?
        get() = when (sizePreset) {
            PickerSizePreset.ANY -> null
            PickerSizePreset.CUSTOM -> if (customMinMb > 0.05f) (customMinMb * 1024f * 1024f).toLong() else null
            else -> sizePreset.minBytes
        }

    val effectiveMaxBytes: Long?
        get() = when (sizePreset) {
            PickerSizePreset.ANY -> null
            PickerSizePreset.CUSTOM -> if (customMaxMb < 79.95f) (customMaxMb * 1024f * 1024f).toLong() else null
            else -> sizePreset.maxBytes
        }
}

private val DATE_KEY_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)
private val DATE_LABEL_FMT = DateTimeFormatter.ofPattern("MM月dd日", Locale.CHINA)

/** Canonical uppercase extension for filtering (normalizes JPEG->JPG, HEIC->HEIF, TIF->TIFF). */
internal fun canonicalExtension(displayName: String): String {
    val dot = displayName.lastIndexOf('.')
    if (dot < 0 || dot >= displayName.lastIndex) return "其他"
    val raw = displayName.substring(dot + 1).trim().uppercase(Locale.ROOT)
    return when (raw) {
        "" -> "其他"
        "JPG", "JPEG", "JPE" -> "JPG"
        "HEIC", "HEIF" -> "HEIF"
        "TIF", "TIFF" -> "TIFF"
        else -> raw.take(6)
    }
}

internal fun photoTimestampMs(row: DevicePhotoMediaRow): Long = when {
    row.dateTakenMs > 0L -> row.dateTakenMs
    row.dateModifiedSec > 0L -> row.dateModifiedSec * 1000L
    else -> 0L
}

internal fun extractExtensionBuckets(rows: List<DevicePhotoMediaRow>): List<PickerExtensionBucket> {
    if (rows.isEmpty()) return emptyList()
    val counts = LinkedHashMap<String, Int>()
    for (row in rows) {
        val ext = canonicalExtension(row.displayName)
        counts[ext] = (counts[ext] ?: 0) + 1
    }
    return counts.entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        .map { PickerExtensionBucket(it.key, it.value) }
}

internal fun extractDateBuckets(
    rows: List<DevicePhotoMediaRow>,
    zoneId: ZoneId = ZoneId.systemDefault(),
    maxDates: Int = 20
): List<PickerDateBucket> {
    if (rows.isEmpty()) return emptyList()
    val counts = LinkedHashMap<String, Pair<String, Int>>()
    for (row in rows) {
        val ts = photoTimestampMs(row)
        if (ts <= 0L) continue
        val zdt = Instant.ofEpochMilli(ts).atZone(zoneId)
        val key = DATE_KEY_FMT.format(zdt)
        val cur = counts[key]
        if (cur == null) {
            counts[key] = DATE_LABEL_FMT.format(zdt) to 1
        } else {
            counts[key] = cur.first to (cur.second + 1)
        }
    }
    return counts.entries
        .sortedByDescending { it.key }
        .take(maxDates)
        .map { (key, pair) -> PickerDateBucket(key, pair.first, pair.second) }
}

internal fun hourMatchesWindow(hour: Int, startHour: Int, endHour: Int): Boolean {
    val s = startHour.coerceIn(0, 23)
    val e = endHour.coerceIn(0, 23)
    return if (s <= e) {
        hour in s..e
    } else {
        // Overnight wrap-around (e.g. 20:00 -> 05:59)
        hour >= s || hour <= e
    }
}

internal fun applyDevicePhotoFilter(
    rows: List<DevicePhotoMediaRow>,
    filter: DevicePhotoFilterState,
    nowMs: Long = System.currentTimeMillis(),
    zoneId: ZoneId = ZoneId.systemDefault()
): List<DevicePhotoMediaRow> {
    if (rows.isEmpty()) return emptyList()

    val minBytes = filter.effectiveMinBytes
    val maxBytes = filter.effectiveMaxBytes
    val recencyCutoffMs = filter.recencyPreset.windowMs?.let { nowMs - it }
    val needDate = filter.selectedDateKeys.isNotEmpty()
    val needHour = filter.hourPreset != PickerHourPreset.ALL_DAY
    val hourStart = if (filter.hourPreset == PickerHourPreset.NIGHT_ONLY) 18 else filter.customStartHour
    val hourEnd = if (filter.hourPreset == PickerHourPreset.NIGHT_ONLY) 5 else filter.customEndHour
    val needle = filter.nameQuery.trim().lowercase(Locale.ROOT)

    val filtered = if (!filter.hasAnyFilter) {
        rows
    } else {
        rows.filter { row ->
            if (filter.extensions.isNotEmpty() && canonicalExtension(row.displayName) !in filter.extensions) {
                return@filter false
            }
            if (minBytes != null && row.sizeBytes < minBytes) return@filter false
            if (maxBytes != null && row.sizeBytes > maxBytes) return@filter false

            if (needle.isNotEmpty() && !row.displayName.lowercase(Locale.ROOT).contains(needle)) {
                return@filter false
            }

            if (recencyCutoffMs != null || needDate || needHour) {
                val ts = photoTimestampMs(row)
                if (ts <= 0L) return@filter false
                if (recencyCutoffMs != null && ts < recencyCutoffMs) return@filter false
                if (needDate || needHour) {
                    val zdt = Instant.ofEpochMilli(ts).atZone(zoneId)
                    if (needDate && DATE_KEY_FMT.format(zdt) !in filter.selectedDateKeys) return@filter false
                    if (needHour && !hourMatchesWindow(zdt.hour, hourStart, hourEnd)) return@filter false
                }
            }
            true
        }
    }

    return when (filter.sortOrder) {
        PickerSortOrder.NEWEST_FIRST -> if (filtered === rows) rows else filtered
        PickerSortOrder.OLDEST_FIRST -> filtered.sortedWith(
            compareBy<DevicePhotoMediaRow> { it.sortTimestampSec }
                .thenBy { it.dateTakenMs }
                .thenBy { it.id }
        )
        PickerSortOrder.SIZE_DESC -> filtered.sortedWith(
            compareByDescending<DevicePhotoMediaRow> { it.sizeBytes }
                .thenByDescending { it.sortTimestampSec }
        )
        PickerSortOrder.NAME_ASC -> filtered.sortedWith(
            compareBy<DevicePhotoMediaRow> { it.displayName.lowercase(Locale.ROOT) }
                .thenBy { it.id }
        )
    }
}
