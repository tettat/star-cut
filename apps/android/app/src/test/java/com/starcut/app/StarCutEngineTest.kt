package com.starcut.app

import com.starcut.app.diagnostics.StarCutDiagnostics
import com.starcut.app.engine.FrameLumaMetrics
import com.starcut.app.engine.PreprocessColorEngine
import com.starcut.app.engine.RawImageDecoder
import com.starcut.app.engine.StarAnomalyDetector
import com.starcut.app.engine.StarTrailStacker
import com.starcut.app.engine.TempFrameCache
import com.starcut.app.model.PreprocessAdjustments
import com.starcut.app.model.ScalePreset
import com.starcut.app.model.StackMode
import com.starcut.app.model.StarFrame
import com.starcut.app.model.formatBadgeForName
import com.starcut.app.model.resolveTargetDimensions
import com.starcut.app.picker.DevicePhotoFilterState
import com.starcut.app.picker.DevicePhotoMediaRow
import com.starcut.app.picker.PickerHourPreset
import com.starcut.app.picker.PickerRecencyPreset
import com.starcut.app.picker.PickerSizePreset
import com.starcut.app.picker.PickerSortOrder
import com.starcut.app.picker.StarPickerMode
import com.starcut.app.picker.StarPickerSelectionPolicy
import com.starcut.app.picker.applyDevicePhotoFilter
import com.starcut.app.picker.canonicalExtension
import com.starcut.app.picker.extractDateBuckets
import com.starcut.app.picker.extractExtensionBuckets
import com.starcut.app.picker.hourMatchesWindow
import com.starcut.app.poster.StarCutPosterData
import com.starcut.app.poster.StarCutQrEncoder
import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class StarCutEngineTest {

    private fun argb(r: Int, g: Int, b: Int): Int =
        0xFF000000.toInt() or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    private fun red(p: Int) = (p ushr 16) and 0xFF
    private fun green(p: Int) = (p ushr 8) and 0xFF
    private fun blue(p: Int) = p and 0xFF

    @Test
    fun targetDimensionsScaleAndAlignEvenly() {
        val half = resolveTargetDimensions(6000, 4000, ScalePreset.HALF, 3000)
        assertEquals(3000, half.width)
        assertEquals(2000, half.height)

        val uhd = resolveTargetDimensions(7952, 5304, ScalePreset.UHD_4K, 3000)
        assertEquals(3840, uhd.width)
        assertTrue(uhd.height % 2 == 0)

        val qhd = resolveTargetDimensions(6000, 4000, ScalePreset.QHD_2K, 3000)
        assertEquals(2048, qhd.width)
        assertTrue(qhd.height % 2 == 0)

        val custom = resolveTargetDimensions(6000, 4000, ScalePreset.CUSTOM, 1500)
        assertEquals(1500, custom.width)
        assertEquals(1000, custom.height)
    }

    @Test
    fun formatBadgesFlagNonJpgOnly() {
        assertNull(formatBadgeForName("DSC00123.JPG"))
        assertNull(formatBadgeForName("img.jpeg"))
        assertEquals("ARW", formatBadgeForName("DSC00123.ARW"))
        assertEquals("DNG", formatBadgeForName("astro.dng"))
        assertEquals("HEIF", formatBadgeForName("IMG_001.HEIC"))
        assertEquals("TIFF", formatBadgeForName("stack.tif"))
        assertEquals("PNG", formatBadgeForName("frame.png"))
    }

    @Test
    fun rangeSelectionSelectsContiguousPhotos() {
        val rows = (1L..10L).map { id ->
            DevicePhotoMediaRow(id, 1L, "Camera", "DCIM/Camera", 1000L + id)
        }
        val selected = StarPickerSelectionPolicy.selectRange(emptyList(), rows, 3L, 7L)
        assertEquals(listOf(3L, 4L, 5L, 6L, 7L), selected)

        val fg1 = StarPickerSelectionPolicy.toggle(emptyList(), 5L, StarPickerMode.FOREGROUND_FRAME)
        val fg2 = StarPickerSelectionPolicy.toggle(fg1, 8L, StarPickerMode.FOREGROUND_FRAME)
        assertEquals(listOf(8L), fg2)
    }

    @Test
    fun lightenStackWithDarkMasterRemovesHotPixelsAndPreservesTrails() {
        val w = 8
        val h = 8
        val darkBuilder = StarTrailStacker.Companion.DarkMasterBuilder(w, h)
        val dark1 = IntArray(w * h) { argb(2, 2, 2) }
        dark1[0] = argb(180, 0, 0) // red hot pixel at (0,0)
        val dark2 = IntArray(w * h) { argb(2, 2, 2) }
        dark2[0] = argb(200, 0, 0)
        darkBuilder.addDarkFrame(dark1)
        darkBuilder.addDarkFrame(dark2)
        val darkMaster = darkBuilder.build()
        assertEquals(190, red(darkMaster[0]))

        val stacker = StarTrailStacker(w, h, StackMode.LIGHTEN, totalFrames = 3)
        val f1 = IntArray(w * h) { argb(10, 12, 18) }.also {
            it[0] = argb(190, 2, 2) // hot pixel matches dark
            it[10] = argb(220, 230, 250) // star at pos 10
        }
        val f2 = IntArray(w * h) { argb(10, 12, 18) }.also {
            it[0] = argb(188, 2, 2)
            it[11] = argb(210, 225, 245) // star moved to pos 11
        }
        stacker.addFrame(f1, darkMaster)
        stacker.addFrame(f2, darkMaster)

        val out = stacker.snapshotTo()
        assertEquals(0, red(out[0])) // hot pixel cleanly cancelled
        assertEquals(218, red(out[10])) // 220 - 2
        assertEquals(208, red(out[11])) // 210 - 2
    }

    @Test
    fun cometModeProducesSmoothMonotonicTrailDecay() {
        val w = 16
        val h = 4
        val frames = 10
        val stacker = StarTrailStacker(w, h, StackMode.COMET, totalFrames = frames, cometLength = 0.65f)
        for (t in 0 until frames) {
            val buf = IntArray(w * h) { argb(5, 6, 10) }
            buf[w + t] = argb(240, 240, 255) // star moves right 1px per frame
            stacker.addFrame(buf)
        }
        val out = stacker.snapshotTo()
        // Newest head (t=9) must be full bright, older positions decay monotonically
        assertTrue(red(out[w + 9]) >= 238)
        for (t in 1 until frames) {
            assertTrue(
                "Expected monotonic decay at t=$t: ${red(out[w + t])} > ${red(out[w + t - 1])}",
                red(out[w + t]) > red(out[w + t - 1])
            )
        }
        assertTrue(red(out[w + 0]) < 150)
    }

    @Test
    fun averageModeComputesExactMean() {
        val w = 4
        val h = 4
        val stacker = StarTrailStacker(w, h, StackMode.AVERAGE, totalFrames = 4)
        stacker.addFrame(IntArray(w * h) { argb(20, 40, 60) })
        stacker.addFrame(IntArray(w * h) { argb(40, 60, 80) })
        stacker.addFrame(IntArray(w * h) { argb(60, 80, 100) })
        stacker.addFrame(IntArray(w * h) { argb(80, 100, 120) })
        val out = stacker.snapshotTo()
        assertEquals(50, red(out[0]))
        assertEquals(70, green(out[0]))
        assertEquals(90, blue(out[0]))
    }

    @Test
    fun gapFillingBridgesStarArcBreaksWithoutCorruptingSky() {
        val w = 16
        val h = 16
        val pixels = IntArray(w * h) { argb(10, 12, 16) }
        // Horizontal star arc along y=8 with a 1px gap at x=6 and a 2px gap at x=10..11
        for (x in 3..13) {
            if (x != 6 && x != 10 && x != 11) {
                pixels[8 * w + x] = argb(220, 230, 245)
            }
        }
        // Isolated single star at (4, 3) should NOT spread
        pixels[3 * w + 4] = argb(240, 240, 240)

        StarTrailStacker.applyGapFilling(pixels, w, h, thresholdNorm = 0.10f, passes = 2)

        assertTrue("1px gap should be healed", red(pixels[8 * w + 6]) > 200)
        assertTrue("2px gap col 10 should be healed", red(pixels[8 * w + 10]) > 180)
        assertTrue("2px gap col 11 should be healed", red(pixels[8 * w + 11]) > 180)
        // Sky away from arc remains dark
        assertEquals(10, red(pixels[12 * w + 12]))
        // Neighbor of isolated star remains dark
        assertEquals(10, red(pixels[3 * w + 5]))
    }

    @Test
    fun foregroundBandBlendProtectsSkyAndDenoisesGround() {
        val w = 10
        val h = 20
        val sky = IntArray(w * h) { argb(200, 210, 230) }
        val band = StarTrailStacker.Companion.ForegroundMeanBand(w, h, startRow = 10)
        band.addFrame(IntArray(w * h) { argb(20, 30, 40) })
        band.addFrame(IntArray(w * h) { argb(40, 50, 60) })
        val fgPixels = band.buildBandPixels()

        StarTrailStacker.blendForegroundInPlace(
            skyPixels = sky,
            fgPixels = fgPixels,
            width = w,
            height = h,
            fgStartRow = 10,
            horizonPosition = 0.70f, // y=14
            horizonFeather = 0.20f   // y=12..16
        )

        // Pure sky row (y=2) untouched
        assertEquals(200, red(sky[2 * w + 5]))
        // Pure ground row (y=18) equals mean foreground (30, 40, 50)
        assertEquals(30, red(sky[18 * w + 5]))
        assertEquals(40, green(sky[18 * w + 5]))
        // Mid-transition row (y=14) smoothly between sky and ground
        val midR = red(sky[14 * w + 5])
        assertTrue("Mid horizon should blend smoothly, got $midR", midR in 80..150)
    }

    @Test
    fun preprocessColorEngineIdentityAndAdjustments() {
        val original = IntArray(64) { argb(80, 100, 120) }
        val copy = original.copyOf()
        PreprocessColorEngine.applyInPlace(copy, 8, 8, PreprocessAdjustments.IDENTITY)
        assertTrue(original.contentEquals(copy))

        val brightened = original.copyOf()
        PreprocessColorEngine.applyInPlace(brightened, 8, 8, PreprocessAdjustments(exposure = 1.0f))
        assertTrue(red(brightened[0]) > red(original[0]) + 25)

        val warmed = original.copyOf()
        PreprocessColorEngine.applyInPlace(warmed, 8, 8, PreprocessAdjustments(temperature = 60f))
        assertTrue(red(warmed[0]) > blue(warmed[0]) || (red(warmed[0]) - red(original[0])) > (blue(warmed[0]) - blue(original[0])))

        // Regression test: lifting blacks on near-black night sky (0,0,1) must NOT explode blue chromatic noise
        val darkSky = IntArray(16) { argb(0, 0, 1) }
        PreprocessColorEngine.applyInPlace(darkSky, 4, 4, PreprocessAdjustments(blacks = 50f))
        val dr = red(darkSky[0])
        val db = blue(darkSky[0])
        assertTrue("Expected neutral black lift without neon blue spike: r=$dr b=$db", kotlin.math.abs(db - dr) <= 3)
    }

    @Test
    fun anomalyDetectorFlagsCarHeadlightSpike() {
        val frames = (1L..10L).map { id ->
            StarFrame(id = id, uriString = "content://test/$id", displayName = "DSC_$id.JPG")
        }
        val metrics = frames.associate { f ->
            if (f.id == 6L) {
                f.id to FrameLumaMetrics(meanLuma = 0.24f, highlightRatio = 0.08f, p95Luma = 0.65f)
            } else {
                f.id to FrameLumaMetrics(meanLuma = 0.055f + (f.id % 3) * 0.002f, highlightRatio = 0.002f, p95Luma = 0.14f)
            }
        }
        val result = StarAnomalyDetector.classifySequence(frames, metrics)
        assertTrue("Frame 6 headlight spike should be flagged", result.first { it.id == 6L }.anomalyFlag)
        assertFalse("Normal frame 2 should not be flagged", result.first { it.id == 2L }.anomalyFlag)
    }

    @Test
    fun tempCacheCleanupDeletesDirectoryAndCountsBytes() {
        val tmpDir = File(System.getProperty("java.io.tmpdir"), "starcut_test_cleanup_${System.nanoTime()}")
        tmpDir.mkdirs()
        val f1 = File(tmpDir, "a.jpg").apply { writeBytes(ByteArray(1024)) }
        val f2 = File(tmpDir, "b.jpg").apply { writeBytes(ByteArray(2048)) }
        assertTrue(f1.exists() && f2.exists())

        val freed = TempFrameCache.deleteRecursivelyCountingBytes(tmpDir)
        assertEquals(3072L, freed)
        assertFalse(tmpDir.exists())
    }

    @Test
    fun pickerFiltersByExtensionSizeTimeDateHourKeywordAndSort() {
        val zone = ZoneOffset.UTC
        fun ts(day: Int, hour: Int): Long =
            ZonedDateTime.of(2026, 12, day, hour, 30, 0, 0, zone).toInstant().toEpochMilli()

        val nowMs = ts(18, 10)
        val rows = listOf(
            DevicePhotoMediaRow(1, 10, "Camera", "DCIM/Camera", ts(17, 23) / 1000, ts(17, 23), 6000, 4000, 8L * 1024 * 1024, false, "DSC01001.JPG"),
            DevicePhotoMediaRow(2, 10, "Camera", "DCIM/Camera", ts(17, 23) / 1000, ts(17, 23), 6000, 4000, 42L * 1024 * 1024, false, "DSC01001.ARW"),
            DevicePhotoMediaRow(3, 10, "Camera", "DCIM/Camera", ts(18, 1) / 1000, ts(18, 1), 6000, 4000, 7L * 1024 * 1024, false, "DSC01002.jpeg"),
            DevicePhotoMediaRow(4, 10, "Camera", "DCIM/Camera", ts(17, 14) / 1000, ts(17, 14), 4000, 3000, 3L * 1024 * 1024, false, "IMG_DAY.JPG"),
            DevicePhotoMediaRow(5, 10, "Camera", "DCIM/Camera", ts(10, 22) / 1000, ts(10, 22), 2000, 1500, 400L * 1024, false, "OLD_THUMB.png")
        )

        // Canonical extension buckets
        assertEquals("JPG", canonicalExtension("DSC01002.jpeg"))
        val exts = extractExtensionBuckets(rows)
        assertEquals("JPG", exts.first().extension)
        assertEquals(3, exts.first().count)

        // Extension filter: JPG only (excludes ARW + PNG)
        val jpgOnly = applyDevicePhotoFilter(rows, DevicePhotoFilterState(extensions = setOf("JPG")), nowMs, zone)
        assertEquals(listOf(1L, 3L, 4L), jpgOnly.map { it.id })

        // Size filter: >= 5 MB
        val over5 = applyDevicePhotoFilter(rows, DevicePhotoFilterState(sizePreset = PickerSizePreset.OVER_5MB), nowMs, zone)
        assertEquals(listOf(1L, 2L, 3L), over5.map { it.id })

        // Custom size range: 5..15 MB (keeps camera JPGs, hides 42MB ARW and 3MB/400KB small files)
        val midRange = applyDevicePhotoFilter(
            rows,
            DevicePhotoFilterState(sizePreset = PickerSizePreset.CUSTOM, customMinMb = 5f, customMaxMb = 15f),
            nowMs, zone
        )
        assertEquals(listOf(1L, 3L), midRange.map { it.id })

        // Overnight hour window: 21:00 -> 03:59 wraps cleanly across midnight
        assertTrue(hourMatchesWindow(23, 21, 3))
        assertTrue(hourMatchesWindow(1, 21, 3))
        assertFalse(hourMatchesWindow(14, 21, 3))

        // Combined: JPG + Night (18..05) + Last 3 days -> grabs exactly the 2 star-trail JPGs!
        val astroJpgs = applyDevicePhotoFilter(
            rows,
            DevicePhotoFilterState(
                extensions = setOf("JPG"),
                recencyPreset = PickerRecencyPreset.LAST_3D,
                hourPreset = PickerHourPreset.NIGHT_ONLY,
                sortOrder = PickerSortOrder.OLDEST_FIRST
            ),
            nowMs, zone
        )
        assertEquals(listOf(1L, 3L), astroJpgs.map { it.id })

        // Date buckets + filename keyword + size sort
        val dates = extractDateBuckets(rows, zone)
        assertEquals("2026-12-18", dates.first().dateKey)
        val dscBySize = applyDevicePhotoFilter(
            rows,
            DevicePhotoFilterState(nameQuery = "dsc", sortOrder = PickerSortOrder.SIZE_DESC),
            nowMs, zone
        )
        assertEquals(listOf(2L, 1L, 3L), dscBySize.map { it.id })
    }

    @Test
    fun diagnosticsEventSanitizesStackAndBreadcrumbs() {
        val event = StarCutDiagnostics.buildSanitizedEventForTest(
            stage = "STARCUT_STACK",
            errorCode = "SOURCE_READ",
            stackFrames = listOf(
                "com.starcut.app.engine.TempFrameCache.readOrientedDimensions:87",
                "android.graphics.BitmapFactory.decodeStream:500",
                "content://media/external/images/media/42"
            ),
            breadcrumbsList = listOf("stack:start", "bad breadcrumb with spaces", "mode:LIGHTEN"),
            exceptionType = "java.lang.IllegalStateException"
        )
        assertEquals(listOf("com.starcut.app.engine.TempFrameCache.readOrientedDimensions:87"), event.stack)
        assertEquals(listOf("app:starcut", "stack:start", "mode:LIGHTEN"), event.breadcrumbs)
        assertEquals("java.lang.IllegalStateException", event.exceptionType)
    }

    @Test
    fun rawImageDecoderIdentifiesCameraRawExtensionsAndMimes() {
        assertTrue(RawImageDecoder.isRawExtension("DSC01234.ARW"))
        assertTrue(RawImageDecoder.isRawExtension("astro_night.arw"))
        assertTrue(RawImageDecoder.isRawExtension("IMG_0001.DNG"))
        assertTrue(RawImageDecoder.isRawExtension("EOS_R5.CR3"))
        assertTrue(RawImageDecoder.isRawExtension("Z8_001.NEF"))
        assertTrue(RawImageDecoder.isRawExtension("X_T5.RAF"))
        assertTrue(RawImageDecoder.isRawExtension("OM1.ORF"))
        assertTrue(RawImageDecoder.isRawExtension("S5II.RW2"))

        assertFalse(RawImageDecoder.isRawExtension("DSC01234.JPG"))
        assertFalse(RawImageDecoder.isRawExtension("photo.jpeg"))
        assertFalse(RawImageDecoder.isRawExtension("frame.png"))
        assertFalse(RawImageDecoder.isRawExtension("shot.heic"))
        assertFalse(RawImageDecoder.isRawExtension("no_extension"))
        assertFalse(RawImageDecoder.isRawExtension(null))

        assertTrue(RawImageDecoder.isRawMimeType("image/x-sony-arw"))
        assertTrue(RawImageDecoder.isRawMimeType("image/x-adobe-dng"))
        assertTrue(RawImageDecoder.isRawMimeType("image/x-canon-cr3"))
        assertTrue(RawImageDecoder.isRawMimeType("image/x-nikon-nef"))
        assertTrue(RawImageDecoder.isRawMimeType("image/x-fuji-raf"))
        assertTrue(RawImageDecoder.isRawMimeType("image/x-dcraw"))
        assertFalse(RawImageDecoder.isRawMimeType("image/jpeg"))
        assertFalse(RawImageDecoder.isRawMimeType("image/png"))
        assertFalse(RawImageDecoder.isRawMimeType("image/heic"))
        assertFalse(RawImageDecoder.isRawMimeType(null))
    }

    @Test
    fun qrEncoderProducesValidIsoMatrixForStarCutDownloadUrl() {
        val m1 = StarCutQrEncoder.encode(StarCutPosterData.DOWNLOAD_URL)
        val m2 = StarCutQrEncoder.encode(StarCutPosterData.DOWNLOAD_URL)
        assertEquals(m1, m2)
        assertTrue(m1.version in 1..6)
        assertEquals(m1.version * 4 + 17, m1.size)

        // Verify all 3 7x7 finder corners (outer ring dark, center 3x3 dark, white separator ring)
        val corners = listOf(0 to 0, 0 to (m1.size - 7), (m1.size - 7) to 0)
        for ((top, left) in corners) {
            assertTrue(m1.get(top, left))
            assertTrue(m1.get(top + 3, left + 3))
            assertFalse(m1.get(top + 1, left + 1))
            assertTrue(m1.get(top + 6, left + 6))
        }

        // Verify timing patterns & balanced dark/light ratio
        assertTrue(m1.get(6, 8))
        assertFalse(m1.get(6, 9))
        val darkRatio = m1.modules.count { it }.toFloat() / m1.modules.size
        assertTrue("Expected balanced QR dark ratio, got $darkRatio", darkRatio in 0.30f..0.70f)
    }

    @Test
    fun posterDataFormatsExifAndHeadlinesCleanly() {
        val exif = StarCutPosterData.formatExifSummary(
            make = "SONY",
            model = "ILCE-7M4",
            focalLength35mm = "14",
            focalLengthRaw = "14/1",
            fNumberRaw = "18/10",
            exposureRaw = "15/1",
            isoRaw = "1600"
        )
        assertEquals("SONY ILCE-7M4", exif.cameraModel)
        assertEquals("SONY ILCE-7M4 · 14mm · f/1.8 · 15s · ISO 1600", exif.shootingParamsLine)

        val dedupMake = StarCutPosterData.formatExifSummary(
            make = "Xiaomi",
            model = "Xiaomi 15 Ultra",
            focalLength35mm = null,
            focalLengthRaw = "23/1",
            fNumberRaw = "163/100",
            exposureRaw = "1/4",
            isoRaw = "800"
        )
        assertEquals("Xiaomi 15 Ultra", dedupMake.cameraModel)
        assertEquals("Xiaomi 15 Ultra · 23mm · f/1.6 · 1/4s · ISO 800", dedupMake.shootingParamsLine)

        val headlines = StarCutPosterData.buildHeadlines(180, StackMode.COMET)
        assertEquals(4, headlines.size)
        assertTrue(headlines.any { it.contains("180") })
        assertTrue(headlines.any { it.contains("彗星拖尾") })
        assertEquals("8.4s", StarCutPosterData.formatElapsedLabel(8400L))
        assertEquals("2m5s", StarCutPosterData.formatElapsedLabel(125_000L))
    }
}
