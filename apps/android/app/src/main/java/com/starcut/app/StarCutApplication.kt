package com.starcut.app

import android.app.Application
import com.oxtelemetry.sdk.OxTelemetry
import com.oxtelemetry.sdk.OxTelemetryConfig
import com.starcut.app.diagnostics.StarCutDiagnostics
import com.starcut.app.engine.TempFrameCache

class StarCutApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        StarCutDiagnostics.install(this)
        val telemetryEndpoint = BuildConfig.STARCUT_TELEMETRY_ENDPOINT.trim()
        OxTelemetry.init(
            this,
            OxTelemetryConfig(
                appId = "starcut",
                appVersion = BuildConfig.VERSION_NAME,
                versionCode = BuildConfig.VERSION_CODE,
                channel = BuildConfig.STARCUT_CHANNEL,
                endpoint = telemetryEndpoint,
                enabledByDefault = telemetryEndpoint.startsWith("https://", ignoreCase = true),
                appPackagePrefixes = setOf("com.starcut."),
                debugLog = BuildConfig.DEBUG,
            )
        )
        // Sweep any orphan temporary scaled frames left by an abrupt kill
        TempFrameCache.sweepStaleWorkDirs(this)
    }
}
