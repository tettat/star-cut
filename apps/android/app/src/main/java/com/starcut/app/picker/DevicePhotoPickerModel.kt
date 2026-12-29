package com.starcut.app.picker

import com.starcut.app.model.formatBadgeForName
import java.util.Locale

internal enum class StarPickerMode(val title: String) {
    LIGHT_FRAMES("选择星轨原片"),
    DARK_FRAMES("选择暗场降噪片"),
    FOREGROUND_FRAME("选择干净地景底图")
}

internal enum class DevicePhotoAlbumKind { ALL, FAVORITES, SYSTEM_COMMON, USER_ALBUM, FOLDER }

internal enum class DevicePhotoAlbumFilterTab { ALL, ALBUMS, FOLDERS }

internal data class DevicePhotoMediaRow(
    val id: Long,
    val bucketId: Long,
    val bucketName: String,
    val relativePath: String,
    val dateModifiedSec: Long,
    val dateTakenMs: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val sizeBytes: Long = 0L,
    val isFavorite: Boolean = false,
    val displayName: String = ""
) {
    val formatBadge: String?
        get() = formatBadgeForName(displayName)

    val sortTimestampSec: Long
        get() = when {
            dateTakenMs > 0L -> dateTakenMs / 1000L
            dateModifiedSec > 0L -> dateModifiedSec
            else -> 0L
        }
}

internal data class DevicePhotoAlbum(
    val key: String,
    val bucketId: Long?,
    val kind: DevicePhotoAlbumKind,
    val title: String,
    val rawName: String,
    val relativePath: String,
    val rootGroup: String,
    val count: Int,
    val coverPhotoId: Long,
    val latestModifiedSec: Long
) {
    val showPathSubtitle: Boolean
        get() = kind != DevicePhotoAlbumKind.ALL &&
            kind != DevicePhotoAlbumKind.FAVORITES &&
            relativePath.isNotBlank()
}

internal data class DevicePhotoIndex(
    val photos: List<DevicePhotoMediaRow> = emptyList(),
    val albums: List<DevicePhotoAlbum> = emptyList(),
    val byAlbumKey: Map<String, List<DevicePhotoMediaRow>> = emptyMap(),
    val quickAlbums: List<DevicePhotoAlbum> = emptyList(),
    val photoById: Map<Long, DevicePhotoMediaRow> = emptyMap()
) {
    companion object {
        const val KEY_ALL = "virtual:all"
        const val KEY_FAVORITES = "virtual:favorites"
        fun bucketKey(bucketId: Long): String = "bucket:$bucketId"
    }
}

internal data class DevicePhotoFolderSection(
    val rootLabel: String,
    val albums: List<DevicePhotoAlbum>
)

internal fun normalizeRelativePath(raw: String): String =
    raw.replace('\\', '/').trim().trim('/')

internal fun devicePhotoAlbumRootGroup(relativePath: String): String {
    val clean = normalizeRelativePath(relativePath)
    if (clean.isEmpty()) return "其他目录"
    val lower = clean.lowercase(Locale.ROOT)
    return when {
        lower.startsWith("pictures/gallery/owner") || lower.startsWith("pictures/albums") -> "手机自建相册"
        lower == "dcim" || lower.startsWith("dcim/") -> "DCIM（相机与截图）"
        lower == "pictures" || lower.startsWith("pictures/") -> "Pictures（图片与应用）"
        lower == "download" || lower.startsWith("download/") || lower == "downloads" || lower.startsWith("downloads/") -> "Download（下载）"
        else -> clean.substringBefore('/')
    }
}

internal fun friendlyDeviceAlbumTitle(rawName: String, relativePath: String): String {
    val cleanName = rawName.trim()
    val cleanPath = normalizeRelativePath(relativePath)
    val pathLower = cleanPath.lowercase(Locale.ROOT)
    val nameLower = cleanName.lowercase(Locale.ROOT)

    if (cleanName.isEmpty()) {
        val tail = cleanPath.substringAfterLast('/', "")
        return tail.ifBlank { "未命名文件夹" }
    }
    return when {
        nameLower == "camera" && (pathLower.startsWith("dcim/") || pathLower == "dcim") -> "相机"
        nameLower == "screenshots" || nameLower == "screenshot" -> "截图"
        nameLower == "weixin" || nameLower == "wechat" -> "微信"
        nameLower == "qq" -> "QQ"
        nameLower == "download" || nameLower == "downloads" -> "下载"
        nameLower == "pictures" && pathLower == "pictures" -> "图片"
        nameLower == "dcim" && pathLower == "dcim" -> "DCIM"
        else -> cleanName
    }
}

internal fun classifyDeviceAlbumKind(rawName: String, relativePath: String): DevicePhotoAlbumKind {
    val nameLower = rawName.trim().lowercase(Locale.ROOT)
    val pathLower = normalizeRelativePath(relativePath).lowercase(Locale.ROOT)
    val isCamera = nameLower == "camera" || nameLower == "相机"
    val isScreenshot = nameLower == "screenshots" || nameLower == "screenshot" || nameLower == "截屏" || nameLower == "截图"
    if (isCamera || isScreenshot) return DevicePhotoAlbumKind.SYSTEM_COMMON

    if (pathLower.startsWith("pictures/gallery/owner/") ||
        pathLower.startsWith("pictures/albums/") ||
        pathLower.startsWith("dcim/albums/") ||
        pathLower == "pictures/starcut" ||
        nameLower == "starcut" ||
        nameLower == "imaging edge mobile" ||
        nameLower == "lightroom" ||
        pathLower.startsWith("dcim/")
    ) {
        return DevicePhotoAlbumKind.USER_ALBUM
    }
    return DevicePhotoAlbumKind.FOLDER
}

private fun systemCommonPriority(album: DevicePhotoAlbum): Int {
    val nameLower = album.rawName.trim().lowercase(Locale.ROOT)
    val pathLower = album.relativePath.lowercase(Locale.ROOT)
    return when {
        nameLower == "camera" && pathLower == "dcim/camera" -> 0
        nameLower == "camera" || nameLower == "相机" -> 1
        nameLower == "screenshots" || nameLower == "screenshot" || nameLower == "截图" || nameLower == "截屏" -> 2
        else -> 3
    }
}

internal val DEVICE_PHOTO_NEWEST_FIRST_COMPARATOR: Comparator<DevicePhotoMediaRow> =
    compareByDescending<DevicePhotoMediaRow> { it.sortTimestampSec }
        .thenByDescending { it.dateTakenMs }
        .thenByDescending { it.id }

internal fun buildDevicePhotoIndex(rows: List<DevicePhotoMediaRow>): DevicePhotoIndex {
    if (rows.isEmpty()) return DevicePhotoIndex()
    val photoById = LinkedHashMap<Long, DevicePhotoMediaRow>(rows.size)
    for (row in rows) {
        if (!photoById.containsKey(row.id)) {
            photoById[row.id] = row
        }
    }

    val dedupedPhotos = photoById.values.sortedWith(DEVICE_PHOTO_NEWEST_FIRST_COMPARATOR)
    val byBucket = LinkedHashMap<Long, MutableList<DevicePhotoMediaRow>>()
    val favorites = ArrayList<DevicePhotoMediaRow>()
    for (row in dedupedPhotos) {
        if (row.isFavorite) favorites += row
        byBucket.getOrPut(row.bucketId) { ArrayList() } += row
    }

    val byAlbumKey = LinkedHashMap<String, List<DevicePhotoMediaRow>>(byBucket.size + 2)
    byAlbumKey[DevicePhotoIndex.KEY_ALL] = dedupedPhotos

    val allAlbum = DevicePhotoAlbum(
        key = DevicePhotoIndex.KEY_ALL,
        bucketId = null,
        kind = DevicePhotoAlbumKind.ALL,
        title = "全部照片",
        rawName = "All",
        relativePath = "",
        rootGroup = "快捷视图",
        count = dedupedPhotos.size,
        coverPhotoId = dedupedPhotos.first().id,
        latestModifiedSec = dedupedPhotos.first().sortTimestampSec
    )

    val favoriteAlbum = favorites.takeIf { it.isNotEmpty() }?.let { favList ->
        byAlbumKey[DevicePhotoIndex.KEY_FAVORITES] = favList
        DevicePhotoAlbum(
            key = DevicePhotoIndex.KEY_FAVORITES,
            bucketId = null,
            kind = DevicePhotoAlbumKind.FAVORITES,
            title = "收藏",
            rawName = "Favorites",
            relativePath = "",
            rootGroup = "快捷视图",
            count = favList.size,
            coverPhotoId = favList.first().id,
            latestModifiedSec = favList.first().sortTimestampSec
        )
    }

    val realAlbums = byBucket.map { (bucketId, list) ->
        val first = list.first()
        val cleanPath = normalizeRelativePath(first.relativePath)
        val rawName = first.bucketName.trim().ifEmpty { cleanPath.substringAfterLast('/', "未命名文件夹") }
        val key = DevicePhotoIndex.bucketKey(bucketId)
        byAlbumKey[key] = list
        DevicePhotoAlbum(
            key = key,
            bucketId = bucketId,
            kind = classifyDeviceAlbumKind(rawName, cleanPath),
            title = friendlyDeviceAlbumTitle(rawName, cleanPath),
            rawName = rawName,
            relativePath = cleanPath,
            rootGroup = devicePhotoAlbumRootGroup(cleanPath),
            count = list.size,
            coverPhotoId = first.id,
            latestModifiedSec = first.sortTimestampSec
        )
    }

    val systemCommon = realAlbums
        .filter { it.kind == DevicePhotoAlbumKind.SYSTEM_COMMON }
        .sortedWith(compareBy<DevicePhotoAlbum> { systemCommonPriority(it) }.thenByDescending { it.count }.thenByDescending { it.latestModifiedSec })

    val userAlbums = realAlbums
        .filter { it.kind == DevicePhotoAlbumKind.USER_ALBUM }
        .sortedWith(
            compareByDescending<DevicePhotoAlbum> {
                val p = it.relativePath.lowercase(Locale.ROOT)
                p.startsWith("pictures/gallery/owner/") || p.startsWith("pictures/albums/")
            }.thenByDescending { it.count }.thenByDescending { it.latestModifiedSec }
        )

    val folders = realAlbums
        .filter { it.kind == DevicePhotoAlbumKind.FOLDER }
        .sortedWith(compareByDescending<DevicePhotoAlbum> { it.count }.thenByDescending { it.latestModifiedSec })

    val orderedAlbums = buildList(realAlbums.size + 2) {
        add(allAlbum)
        if (favoriteAlbum != null) add(favoriteAlbum)
        addAll(systemCommon)
        addAll(userAlbums)
        addAll(folders)
    }

    val quickSeen = LinkedHashSet<String>()
    val quickTitles = LinkedHashSet<String>()
    val quickAlbums = ArrayList<DevicePhotoAlbum>(10)
    fun pushQuick(album: DevicePhotoAlbum?) {
        if (album == null || quickAlbums.size >= 10) return
        val titleKey = album.title.lowercase(Locale.ROOT)
        if (titleKey !in quickTitles && quickSeen.add(album.key)) {
            quickTitles += titleKey
            quickAlbums += album
        }
    }
    pushQuick(allAlbum)
    systemCommon.forEach { pushQuick(it) }
    pushQuick(favoriteAlbum)
    val remainingByUtility = realAlbums
        .filter { it.key !in quickSeen }
        .sortedWith(compareByDescending<DevicePhotoAlbum> { it.count }.thenByDescending { it.latestModifiedSec })
    for (album in remainingByUtility) {
        if (quickAlbums.size >= 10) break
        pushQuick(album)
    }

    return DevicePhotoIndex(
        photos = dedupedPhotos,
        albums = orderedAlbums,
        byAlbumKey = byAlbumKey,
        quickAlbums = quickAlbums,
        photoById = photoById
    )
}

internal fun filterDevicePhotoAlbums(
    albums: List<DevicePhotoAlbum>,
    query: String,
    tab: DevicePhotoAlbumFilterTab
): List<DevicePhotoAlbum> {
    val tabFiltered = when (tab) {
        DevicePhotoAlbumFilterTab.ALL -> albums
        DevicePhotoAlbumFilterTab.ALBUMS -> albums.filter {
            it.kind == DevicePhotoAlbumKind.ALL ||
                it.kind == DevicePhotoAlbumKind.FAVORITES ||
                it.kind == DevicePhotoAlbumKind.SYSTEM_COMMON ||
                it.kind == DevicePhotoAlbumKind.USER_ALBUM
        }
        DevicePhotoAlbumFilterTab.FOLDERS -> albums.filter {
            it.kind != DevicePhotoAlbumKind.ALL && it.kind != DevicePhotoAlbumKind.FAVORITES
        }
    }
    val needle = query.trim().lowercase(Locale.ROOT)
    if (needle.isEmpty()) return tabFiltered
    return tabFiltered.filter { album ->
        album.title.lowercase(Locale.ROOT).contains(needle) ||
            album.rawName.lowercase(Locale.ROOT).contains(needle) ||
            album.relativePath.lowercase(Locale.ROOT).contains(needle) ||
            album.rootGroup.lowercase(Locale.ROOT).contains(needle)
    }
}

internal fun groupDeviceAlbumsByRootFolder(albums: List<DevicePhotoAlbum>): List<DevicePhotoFolderSection> {
    val realOnly = albums.filter { it.kind != DevicePhotoAlbumKind.ALL && it.kind != DevicePhotoAlbumKind.FAVORITES }
    if (realOnly.isEmpty()) return emptyList()
    val grouped = LinkedHashMap<String, MutableList<DevicePhotoAlbum>>()
    for (album in realOnly) {
        grouped.getOrPut(album.rootGroup) { ArrayList() } += album
    }
    val rootOrder = listOf("手机自建相册", "DCIM（相机与截图）", "Pictures（图片与应用）", "Download（下载）")
    return grouped.entries
        .sortedWith(
            compareBy<Map.Entry<String, MutableList<DevicePhotoAlbum>>> { entry ->
                val idx = rootOrder.indexOf(entry.key)
                if (idx >= 0) idx else rootOrder.size
            }.thenByDescending { entry -> entry.value.sumOf { it.count } }
        )
        .map { (root, list) ->
            DevicePhotoFolderSection(
                rootLabel = root,
                albums = list.sortedWith(compareByDescending<DevicePhotoAlbum> { it.count }.thenByDescending { it.latestModifiedSec })
            )
        }
}

internal object StarPickerSelectionPolicy {
    fun isSingleSelect(mode: StarPickerMode): Boolean = mode == StarPickerMode.FOREGROUND_FRAME

    fun minCount(mode: StarPickerMode): Int = when (mode) {
        StarPickerMode.LIGHT_FRAMES -> 2
        StarPickerMode.DARK_FRAMES -> 1
        StarPickerMode.FOREGROUND_FRAME -> 1
    }

    fun toggle(current: List<Long>, photoId: Long, mode: StarPickerMode): List<Long> {
        if (isSingleSelect(mode)) {
            return if (current.size == 1 && current.first() == photoId) emptyList() else listOf(photoId)
        }
        return if (photoId in current) current.filterNot { it == photoId } else current + photoId
    }

    fun selectRange(
        current: List<Long>,
        visiblePhotos: List<DevicePhotoMediaRow>,
        anchorId: Long,
        targetId: Long
    ): List<Long> {
        val a = visiblePhotos.indexOfFirst { it.id == anchorId }
        val b = visiblePhotos.indexOfFirst { it.id == targetId }
        if (a < 0 || b < 0) return current
        val lo = minOf(a, b)
        val hi = maxOf(a, b)
        val existing = current.toHashSet()
        val result = ArrayList<Long>(current.size + (hi - lo + 1))
        result.addAll(current)
        for (idx in lo..hi) {
            val id = visiblePhotos[idx].id
            if (existing.add(id)) result.add(id)
        }
        return result
    }

    fun confirmLabel(mode: StarPickerMode, count: Int): String = when (mode) {
        StarPickerMode.LIGHT_FRAMES -> when {
            count <= 0 -> "至少选择 2 张星轨原片"
            count == 1 -> "再选至少 1 张 ($count)"
            else -> "导入 $count 张原片"
        }
        StarPickerMode.DARK_FRAMES -> if (count <= 0) "选择暗场片" else "导入 $count 张暗场"
        StarPickerMode.FOREGROUND_FRAME -> if (count <= 0) "选择 1 张地景" else "设为干净地景"
    }
}
