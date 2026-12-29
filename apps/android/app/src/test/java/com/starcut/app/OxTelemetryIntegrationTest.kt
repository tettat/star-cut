package com.starcut.app

import com.oxtelemetry.sdk.OxTelemetry
import com.oxtelemetry.sdk.OxTelemetrySanitizer
import com.starcut.app.model.ScalePreset
import com.starcut.app.model.StackMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OxTelemetryIntegrationTest {

    @Test
    fun sanitizerScrubsAllPiiPathsUrisCoordsAndTokens() {
        val pathScrubbed = OxTelemetrySanitizer.scrubPii("/storage/emulated/0/DCIM/Camera/DSC01234.ARW")
        assertFalse(pathScrubbed.contains("DSC01234"))
        assertTrue(pathScrubbed.contains("[redacted]"))

        val contentUriScrubbed = OxTelemetrySanitizer.scrubPii("content://media/external/images/media/42")
        assertEquals("[redacted]", contentUriScrubbed)

        val gpsScrubbed = OxTelemetrySanitizer.scrubPii("latlon 31.2304, 121.4737")
        assertFalse(gpsScrubbed.contains("31.2304"))
        assertTrue(gpsScrubbed.contains("[redacted]"))

        val emailScrubbed = OxTelemetrySanitizer.scrubPii("astro@example.com")
        assertEquals("[redacted]", emailScrubbed)

        val tokenScrubbed = OxTelemetrySanitizer.scrubPii("Bearer eyJhbGciOiJIUzI1NiJ9.abcdefghijkl.mnop")
        assertFalse(tokenScrubbed.contains("eyJ"))
    }

    @Test
    fun sanitizerBoundsPropsAndMapsStarCutEnums() {
        val rawProps = LinkedHashMap<String, Any?>()
        rawProps["mode"] = StackMode.COMET
        rawProps["resize_preset"] = ScalePreset.HALF
        rawProps["frame_count"] = 120
        rawProps["gap_fill"] = true
        rawProps["nan_val"] = Double.NaN
        rawProps["inf_val"] = Double.POSITIVE_INFINITY
        rawProps["leaked_path"] = "/storage/emulated/0/Pictures/StarCut/night.jpg"
        for (i in 1..25) {
            rawProps["extra_$i"] = i
        }

        val clean = OxTelemetrySanitizer.sanitizeProps(rawProps)
        assertTrue("Props must be capped at ${OxTelemetrySanitizer.MAX_PROPS_COUNT}", clean.size <= OxTelemetrySanitizer.MAX_PROPS_COUNT)
        assertEquals("comet", clean["mode"])
        assertEquals("half", clean["resize_preset"])
        assertEquals(120, clean["frame_count"])
        assertEquals(true, clean["gap_fill"])
        assertFalse(clean.containsKey("nan_val"))
        assertFalse(clean.containsKey("inf_val"))
        assertFalse(clean["leaked_path"].toString().contains("night.jpg"))
    }

    @Test
    fun sanitizerAnchorsErrorSignatureOnStarCutFrameWithoutExceptionMessage() {
        val err = IllegalStateException("Failed decoding /storage/emulated/0/DCIM/DSC0999.ARW")
        val frames = OxTelemetrySanitizer.sanitizeStackFrames(err)
        assertTrue(frames.isNotEmpty())
        assertTrue(frames.size <= OxTelemetrySanitizer.MAX_STACK_FRAMES)
        assertTrue(frames.none { it.contains("DSC0999") || it.contains("/storage") })

        val sig = OxTelemetrySanitizer.computeErrorSignature(
            eventType = "error",
            eventName = "app_error",
            errorCode = "SOURCE_READ",
            stack = frames,
            screen = "stacking",
            stage = "star_stack",
            appPrefixes = setOf("com.starcut."),
        )
        assertTrue(sig.startsWith("SOURCE_READ@com.starcut."))
        assertFalse(sig.contains("DSC0999"))
    }

    @Test
    fun sanitizerComputesPercentilesAndValidatesEventTokens() {
        assertEquals("star_stack", OxTelemetrySanitizer.sanitizeEventName("star_stack"))
        assertEquals("", OxTelemetrySanitizer.sanitizeEventName("bad event with spaces"))
        assertEquals("workbench_sequence", OxTelemetrySanitizer.sanitizeScreen("workbench_sequence"))

        val samples = floatArrayOf(10f, 20f, 30f, 40f, 100f)
        assertEquals(30.0, OxTelemetrySanitizer.computePercentile(samples, samples.size, 0.50), 0.1)
        assertEquals(88.0, OxTelemetrySanitizer.computePercentile(samples, samples.size, 0.95), 0.1)
    }

    @Test
    fun uninitializedTelemetrySafelyNoOpsOnJvm() {
        // When OxTelemetry is not initialized or opted out, all public APIs must be safe no-ops.
        OxTelemetry.trackScreen("home")
        OxTelemetry.track("import_batch", mapOf("photo_count" to 50, "raw_count" to 10, "filter_active" to true))
        OxTelemetry.recordPerf("star_stack", durationMs = 12_340L, success = true, props = mapOf("mode" to "lighten"))
        OxTelemetry.recordError("OUT_OF_MEMORY", OutOfMemoryError("synthetic"), stage = "star_stack")
    }
}
