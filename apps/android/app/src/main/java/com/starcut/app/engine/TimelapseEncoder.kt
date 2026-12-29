package com.starcut.app.engine

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.view.Surface
import com.oxtelemetry.sdk.OxTelemetry
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Hardware-accelerated H.264 MP4 star-trail growth timelapse encoder using
 * MediaCodec Surface input + MediaMuxer with deterministic constant-FPS presentation timestamps.
 *
 * Key reliability fixes:
 * - Disables B-frames (`KEY_MAX_B_FRAMES = 0`) so decode order == display order, and rewrites
 *   every muxed sample's `presentationTimeUs` to exact constant `emittedFrames * 1_000_000L / fps`
 *   so wall-clock decode stalls never cause erratic framerates or multi-minute MP4 durations.
 * - Finalizes `muxer.stop()` BEFORE verifying `outputFile.length() > 0` so corrupt MP4s are never returned.
 */
internal class TimelapseEncoder private constructor(
    val outputFile: File,
    val videoWidth: Int,
    val videoHeight: Int,
    private val fps: Int,
    private val codec: MediaCodec,
    private val inputSurface: Surface,
    private val muxer: MediaMuxer
) : AutoCloseable {

    private val bufferInfo = MediaCodec.BufferInfo()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dstRect = Rect(0, 0, videoWidth, videoHeight)
    private val frameDurationUs: Long = 1_000_000L / fps.coerceAtLeast(1)
    private var trackIndex = -1
    private var muxerStarted = false
    private var muxerStopped = false
    private var submittedFrames = 0
    private var muxedFrames = 0L
    private var closed = false

    fun appendFrame(bitmap: Bitmap) {
        if (closed) return
        drainEncoder(endOfStream = false)
        val canvas = inputSurface.lockCanvas(null)
        try {
            canvas.drawBitmap(bitmap, null, dstRect, paint)
        } finally {
            inputSurface.unlockCanvasAndPost(canvas)
        }
        submittedFrames++
        drainEncoder(endOfStream = false)
    }

    /** Hold the completed star trail for ~1.2s at the end, finalize muxer atomically, and verify output. */
    fun finishHoldingFinalFrame(finalBitmap: Bitmap): File? {
        if (closed) return null
        return try {
            val holdFrames = (fps * 1.2f).roundToInt().coerceIn(12, 36)
            repeat(holdFrames) {
                appendFrame(finalBitmap)
            }
            codec.signalEndOfInputStream()
            drainEncoder(endOfStream = true)

            if (!muxerStarted || muxedFrames <= 0L) {
                outputFile.delete()
                return null
            }
            // Stop muxer INSIDE try so any moov-atom finalization error invalidates the output cleanly!
            muxer.stop()
            muxerStopped = true

            if (outputFile.exists() && outputFile.length() > 1024L) {
                outputFile
            } else {
                outputFile.delete()
                null
            }
        } catch (t: Throwable) {
            OxTelemetry.recordError(
                errorCode = if (t is OutOfMemoryError) "OUT_OF_MEMORY" else "TIMELAPSE_FINALIZE_ERROR",
                throwable = t,
                stage = "timelapse_export",
                props = mapOf("fps" to fps)
            )
            outputFile.delete()
            null
        } finally {
            close()
        }
    }

    private fun drainEncoder(endOfStream: Boolean) {
        val timeoutUs = if (endOfStream) 10_000L else 2_000L
        var eosAttempts = 0
        while (true) {
            val outputIndex = codec.dequeueOutputBuffer(bufferInfo, timeoutUs)
            when {
                outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream || ++eosAttempts > 300) break
                }
                outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (!muxerStarted) {
                        trackIndex = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                }
                outputIndex >= 0 -> {
                    val encodedData = codec.getOutputBuffer(outputIndex)
                    val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    if (encodedData != null && bufferInfo.size > 0 && !isConfig && muxerStarted) {
                        encodedData.position(bufferInfo.offset)
                        encodedData.limit(bufferInfo.offset + bufferInfo.size)
                        // Enforce deterministic, strictly monotonic constant-FPS PTS regardless of decode wall-clock time
                        val writeInfo = MediaCodec.BufferInfo().apply {
                            set(bufferInfo.offset, bufferInfo.size, muxedFrames * frameDurationUs, bufferInfo.flags)
                        }
                        muxer.writeSampleData(trackIndex, encodedData, writeInfo)
                        muxedFrames++
                    }
                    codec.releaseOutputBuffer(outputIndex, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        break
                    }
                }
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        try { codec.stop() } catch (_: Throwable) {}
        try { codec.release() } catch (_: Throwable) {}
        try { inputSurface.release() } catch (_: Throwable) {}
        try { if (muxerStarted && !muxerStopped) muxer.stop() } catch (_: Throwable) {}
        try { muxer.release() } catch (_: Throwable) {}
    }

    companion object {
        fun tryCreate(
            outputFile: File,
            sourceWidth: Int,
            sourceHeight: Int,
            maxLongEdge: Int = 1920,
            fps: Int = 24
        ): TimelapseEncoder? {
            var codec: MediaCodec? = null
            var surface: Surface? = null
            var muxer: MediaMuxer? = null
            return try {
                val longEdge = max(sourceWidth, sourceHeight).coerceAtLeast(16)
                val scale = min(1f, maxLongEdge.coerceIn(720, 2560).toFloat() / longEdge)
                val vw = ((sourceWidth * scale).roundToInt() and 0xFFFFFFF0.toInt()).coerceAtLeast(160)
                val vh = ((sourceHeight * scale).roundToInt() and 0xFFFFFFF0.toInt()).coerceAtLeast(160)
                val safeFps = fps.coerceIn(12, 30)
                val bitrate = (vw.toLong() * vh.toLong() * safeFps * 0.16).toLong().coerceIn(3_000_000L, 18_000_000L).toInt()

                val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, vw, vh).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                    setInteger(MediaFormat.KEY_FRAME_RATE, safeFps)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                }

                codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                surface = codec.createInputSurface()
                codec.start()

                outputFile.parentFile?.mkdirs()
                if (outputFile.exists()) outputFile.delete()
                muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

                TimelapseEncoder(outputFile, vw, vh, safeFps, codec, surface, muxer)
            } catch (t: Throwable) {
                OxTelemetry.recordError(
                    errorCode = if (t is OutOfMemoryError) "OUT_OF_MEMORY" else "TIMELAPSE_INIT_ERROR",
                    throwable = t,
                    stage = "timelapse_export",
                    props = mapOf("fps" to fps.coerceIn(12, 30))
                )
                try { codec?.release() } catch (_: Throwable) {}
                try { surface?.release() } catch (_: Throwable) {}
                try { muxer?.release() } catch (_: Throwable) {}
                outputFile.delete()
                null
            }
        }
    }
}
