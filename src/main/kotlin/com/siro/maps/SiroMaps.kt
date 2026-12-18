/**
 * وظيفة الملف: واجهة الدخول أو نقطة تشغيل حزمة SiroMaps.
 */
package com.siro.maps

import android.content.Context
import com.siro.maps.service.SiroTelemetryService
import java.util.UUID

/**
 * Main entry point for Siro Commercial Maps SDK for Android (Kotlin).
 * Compatible with Google Maps SDK structure.
 */
object SiroMaps {

    var apiKey: String = ""
        private set

    var baseUrl: String = "https://map-saas.intaleqapp.com"
        private set

    /** Stable per-installation device fingerprint sent in `x-siro-device-id` for tenant + device metering. */
    var deviceId: String = ""
        private set

    var isInitialized: Boolean = false
        private set

    /**
     * Initializes the Siro Maps SDK with your SaaS API Key.
     * Telemetry is mandatory and starts automatically in the background.
     */
    fun initialize(context: Context, apiKey: String, baseUrl: String = "https://map-saas.intaleqapp.com") {
        this.apiKey = apiKey
        this.baseUrl = baseUrl.trimEnd('/')
        this.isInitialized = true

        // تشغيل التتبع الإجباري تلقائياً خلف الكواليس
        val id = SiroTelemetryService.loadOrCreateInstallId(context)
        this.deviceId = id
        SiroTelemetryService.instance.startTracking(installId = id, consentGranted = true)
    }
}

