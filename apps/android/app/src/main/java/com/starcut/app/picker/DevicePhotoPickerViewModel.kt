package com.starcut.app.picker

import android.app.Application
import android.net.Uri
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.annotation.MainThread
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import coil.ImageLoader
import com.oxtelemetry.sdk.OxTelemetry
import com.starcut.app.engine.RawImageDecoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Fast MediaStore indexing + star-trail batch selection (Select All in album, Range Select,
 * and cross-album multi-select with format badges).
 */
internal class DevicePhotoPickerViewModel(application: Application) : AndroidViewModel(application) {
    val imageLoader: ImageLoader = createDevicePhotoImageLoader(application)

    var permissionState by mutableStateOf(DevicePhotoPermissions.check(application))
        private set
    var permissionRequestedOnce by mutableStateOf(false)
        private set
    var mode by mutableStateOf(StarPickerMode.LIGHT_FRAMES)
        private set
    var index by mutableStateOf(DevicePhotoIndex())
        private set
    var fastFirstPage by mutableStateOf<List<DevicePhotoMediaRow>>(emptyList())
        private set
    var loadingInitial by mutableStateOf(false)
        private set
    var refreshing by mutableStateOf(false)
        private set
    var loadError by mutableStateOf<String?>(null)
        private set
    var selectedAlbumKey by mutableStateOf(DevicePhotoIndex.KEY_ALL)
        private set
    var albumSheetOpen by mutableStateOf(false)
        private set
    var albumQuery by mutableStateOf("")
        private set
    var albumFilterTab by mutableStateOf(DevicePhotoAlbumFilterTab.ALL)
        private set
    var selectedIds by mutableStateOf<List<Long>>(emptyList())
        private set
    var rangeAnchorId by mutableStateOf<Long?>(null)
        private set
    var rangeModeActive by mutableStateOf(false)
        private set
    var filterState by mutableStateOf(DevicePhotoFilterState())
        private set
    var filterSheetOpen by mutableStateOf(false)
        private set

    private var loadJob: Job? = null
    private var loadSignal: CancellationSignal? = null
    private var lastLoadedElapsedMs: Long = 0L
    private var cachedRawRef: List<DevicePhotoMediaRow>? = null
    private var cachedFilterRef: DevicePhotoFilterState? = null
    private var cachedFiltered: List<DevicePhotoMediaRow> = emptyList()

    val currentAlbum: DevicePhotoAlbum?
        get() = index.albums.firstOrNull { it.key == selectedAlbumKey } ?: index.albums.firstOrNull()

    /** Unfiltered photos in the active album (used to compute available extension/date facets). */
    val rawAlbumPhotos: List<DevicePhotoMediaRow>
        get() {
            if (index.photos.isNotEmpty()) {
                return index.byAlbumKey[selectedAlbumKey]
                    ?: index.byAlbumKey[DevicePhotoIndex.KEY_ALL].orEmpty()
            }
            return fastFirstPage
        }

    /** Photos visible in the grid after applying extension / size / time / filename filters & sort. */
    val currentPhotos: List<DevicePhotoMediaRow>
        get() {
            val raw = rawAlbumPhotos
            val f = filterState
            if (cachedRawRef === raw && cachedFilterRef == f) {
                return cachedFiltered
            }
            val computed = applyDevicePhotoFilter(raw, f)
            cachedRawRef = raw
            cachedFilterRef = f
            cachedFiltered = computed
            return computed
        }

    val totalFolderCount: Int
        get() = index.albums.count { it.kind != DevicePhotoAlbumKind.ALL && it.kind != DevicePhotoAlbumKind.FAVORITES }

    @MainThread
    fun openSession(pickerMode: StarPickerMode) {
        mode = pickerMode
        selectedIds = emptyList()
        rangeAnchorId = null
        rangeModeActive = false
        albumSheetOpen = false
        filterSheetOpen = false
        albumQuery = ""
        loadError = null
        refreshPermissionAndLoad(force = false)
    }

    @MainThread
    fun ensureModeSynced(pickerMode: StarPickerMode) {
        if (mode != pickerMode) {
            openSession(pickerMode)
        } else if (index.photos.isEmpty() && !loadingInitial && !refreshing) {
            refreshPermissionAndLoad(force = false)
        }
    }

    @MainThread
    fun markPermissionRequested() {
        permissionRequestedOnce = true
    }

    @MainThread
    fun refreshPermissionAndLoad(force: Boolean = false) {
        val current = DevicePhotoPermissions.check(getApplication())
        val changed = current != permissionState
        permissionState = current
        if (current == DevicePhotoPermissionState.DENIED) {
            cancelActiveLoad()
            loadingInitial = false
            refreshing = false
            return
        }
        val stale = (android.os.SystemClock.elapsedRealtime() - lastLoadedElapsedMs) > 2_000L
        if (force || changed || index.photos.isEmpty() || stale) {
            loadCatalog(isColdStart = index.photos.isEmpty())
        }
    }

    @MainThread
    fun selectAlbum(key: String) {
        selectedAlbumKey = key
        albumSheetOpen = false
        rangeAnchorId = null
    }

    @MainThread
    fun setAlbumSheet(open: Boolean) {
        albumSheetOpen = open
        if (!open) albumQuery = ""
    }

    @MainThread
    fun updateAlbumQuery(query: String) {
        albumQuery = query
    }

    @MainThread
    fun selectAlbumFilterTab(tab: DevicePhotoAlbumFilterTab) {
        albumFilterTab = tab
    }

    @MainThread
    fun setFilterSheet(open: Boolean) {
        filterSheetOpen = open
    }

    @MainThread
    fun updateFilter(transform: (DevicePhotoFilterState) -> DevicePhotoFilterState) {
        filterState = transform(filterState)
        rangeAnchorId = null
    }

    @MainThread
    fun toggleExtensionFilter(ext: String) {
        updateFilter { st ->
            val next = if (ext in st.extensions) st.extensions - ext else st.extensions + ext
            st.copy(extensions = next)
        }
    }

    @MainThread
    fun toggleDateFilter(dateKey: String) {
        updateFilter { st ->
            val next = if (dateKey in st.selectedDateKeys) st.selectedDateKeys - dateKey else st.selectedDateKeys + dateKey
            st.copy(selectedDateKeys = next)
        }
    }

    @MainThread
    fun clearFilters() {
        filterState = DevicePhotoFilterState(sortOrder = filterState.sortOrder)
        rangeAnchorId = null
    }

    @MainThread
    fun resetAllFilterAndSort() {
        filterState = DevicePhotoFilterState()
        rangeAnchorId = null
    }

    @MainThread
    fun toggleRangeMode() {
        if (StarPickerSelectionPolicy.isSingleSelect(mode)) return
        rangeModeActive = !rangeModeActive
        if (!rangeModeActive) rangeAnchorId = null
    }

    @MainThread
    fun onPhotoTap(photoId: Long) {
        if (rangeModeActive && !StarPickerSelectionPolicy.isSingleSelect(mode)) {
            val anchor = rangeAnchorId
            if (anchor == null) {
                rangeAnchorId = photoId
                if (photoId !in selectedIds) {
                    selectedIds = selectedIds + photoId
                }
            } else {
                selectedIds = StarPickerSelectionPolicy.selectRange(selectedIds, currentPhotos, anchor, photoId)
                rangeAnchorId = null
                rangeModeActive = false
            }
            return
        }
        selectedIds = StarPickerSelectionPolicy.toggle(selectedIds, photoId, mode)
    }

    @MainThread
    fun selectAllInCurrentAlbum() {
        if (StarPickerSelectionPolicy.isSingleSelect(mode)) return
        val visible = currentPhotos
        if (visible.isEmpty()) return
        val existing = selectedIds.toHashSet()
        val allAlreadySelected = visible.all { it.id in existing }
        if (allAlreadySelected) {
            val visibleIds = visible.map { it.id }.toHashSet()
            selectedIds = selectedIds.filterNot { it in visibleIds }
        } else {
            val merged = ArrayList<Long>(selectedIds.size + visible.size)
            merged.addAll(selectedIds)
            for (row in visible) {
                if (existing.add(row.id)) merged.add(row.id)
            }
            selectedIds = merged
        }
    }

    @MainThread
    fun clearSelection() {
        selectedIds = emptyList()
        rangeAnchorId = null
        rangeModeActive = false
    }

    fun selectedRows(): List<DevicePhotoMediaRow> {
        val map = if (index.photoById.isEmpty() && fastFirstPage.isNotEmpty()) {
            fastFirstPage.associateBy { it.id }
        } else index.photoById
        return selectedIds.mapNotNull { map[it] }
    }

    fun selectedUris(): List<Uri> = selectedIds.map(::devicePhotoContentUri)

    fun selectedCountInAlbum(album: DevicePhotoAlbum): Int {
        if (selectedIds.isEmpty()) return 0
        val set = selectedIds.toHashSet()
        return when (album.kind) {
            DevicePhotoAlbumKind.ALL -> selectedIds.size
            DevicePhotoAlbumKind.FAVORITES -> index.byAlbumKey[DevicePhotoIndex.KEY_FAVORITES]?.count { it.id in set } ?: 0
            else -> index.byAlbumKey[album.key]?.count { it.id in set } ?: 0
        }
    }

    private fun cancelActiveLoad() {
        loadSignal?.cancel()
        loadJob?.cancel()
        loadSignal = null
        loadJob = null
    }

    private fun loadCatalog(isColdStart: Boolean) {
        cancelActiveLoad()
        val signal = CancellationSignal()
        loadSignal = signal
        loadError = null
        loadingInitial = isColdStart && fastFirstPage.isEmpty()
        refreshing = true
        val resolver = getApplication<Application>().contentResolver
        val scanStartMs = SystemClock.elapsedRealtime()

        loadJob = viewModelScope.launch {
            try {
                if (isColdStart && fastFirstPage.isEmpty()) {
                    val quickRows = withContext(Dispatchers.IO) {
                        DevicePhotoMediaRepository.queryRows(resolver, limit = 120, signal = signal)
                            .sortedWith(DEVICE_PHOTO_NEWEST_FIRST_COMPARATOR)
                    }
                    if (quickRows.isNotEmpty()) {
                        fastFirstPage = quickRows
                        loadingInitial = false
                    }
                }
                val (built, rawCount) = withContext(Dispatchers.IO) {
                    val allRows = DevicePhotoMediaRepository.queryRows(resolver, limit = null, signal = signal)
                    val builtIdx = buildDevicePhotoIndex(allRows)
                    val raws = allRows.count { RawImageDecoder.isRawExtension(it.displayName) }
                    builtIdx to raws
                }
                val scanDurationMs = (SystemClock.elapsedRealtime() - scanStartMs).coerceAtLeast(0L)
                OxTelemetry.recordPerf(
                    opName = "gallery_scan",
                    durationMs = scanDurationMs,
                    success = true,
                    props = mapOf(
                        "photo_count" to built.photos.size,
                        "raw_count" to rawCount,
                    )
                )
                index = built
                fastFirstPage = emptyList()
                lastLoadedElapsedMs = SystemClock.elapsedRealtime()
                if (selectedAlbumKey !in built.byAlbumKey) {
                    selectedAlbumKey = DevicePhotoIndex.KEY_ALL
                }
                if (selectedIds.isNotEmpty()) {
                    selectedIds = selectedIds.filter { it in built.photoById }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (sec: SecurityException) {
                val scanDurationMs = (SystemClock.elapsedRealtime() - scanStartMs).coerceAtLeast(0L)
                OxTelemetry.recordPerf(
                    opName = "gallery_scan",
                    durationMs = scanDurationMs,
                    success = false,
                    props = mapOf("error_code" to "ACCESS_DENIED")
                )
                OxTelemetry.recordError("ACCESS_DENIED", sec, stage = "gallery_scan")
                permissionState = DevicePhotoPermissions.check(getApplication())
                loadError = "相册权限未就绪，请授权后重试。"
            } catch (failure: Exception) {
                val scanDurationMs = (SystemClock.elapsedRealtime() - scanStartMs).coerceAtLeast(0L)
                OxTelemetry.recordPerf(
                    opName = "gallery_scan",
                    durationMs = scanDurationMs,
                    success = false,
                    props = mapOf("error_code" to failure.javaClass.simpleName)
                )
                OxTelemetry.recordError("GALLERY_SCAN_FAILED", failure, stage = "gallery_scan")
                loadError = "读取手机相册失败：${failure.message ?: "请重试"}"
            } finally {
                if (loadSignal === signal) {
                    loadSignal = null
                    loadingInitial = false
                    refreshing = false
                }
            }
        }
    }

    override fun onCleared() {
        cancelActiveLoad()
        imageLoader.shutdown()
        super.onCleared()
    }
}
