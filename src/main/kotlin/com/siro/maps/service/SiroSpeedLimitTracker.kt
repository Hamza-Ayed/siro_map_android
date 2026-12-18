package com.siro.maps.service

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/** Snapshot of calibrated vehicle speed, posted road speed limit, and alert status. */
data class SpeedLimitStatus(
    val currentSpeedKmh: Double,
    val speedLimitKmh: Int?,
    val isOverspeeding: Boolean,
    val shouldAlert: Boolean
)

/**
 * Tracks posted road speed limits along a [CommercialRoute], applies +2 km/h GPS
 * calibration when moving to match dashboard speedometers, and emits subtle
 * overspeed chime + double haptic feedback with hysteresis and cooldown.
 */
class SiroSpeedLimitTracker(
    private val speedCalibrationOffsetKmh: Double = 2.0,
    private val overspeedToleranceKmh: Double = 5.0,
    private val hysteresisKmh: Double = 2.0,
    private val alertCooldownMs: Long = 35_000L
) {
    private var lastLimitKmh: Int? = null
    private var isOverspeeding = false
    private var lastAlertAtMs = 0L

    fun reset() {
        lastLimitKmh = null
        isOverspeeding = false
        lastAlertAtMs = 0L
    }

    fun evaluate(
        route: CommercialRoute?,
        segmentIndex: Int,
        rawSpeedKmh: Double,
        nowMs: Long = System.currentTimeMillis()
    ): SpeedLimitStatus {
        val calibrated = calibrateSpeedKmh(rawSpeedKmh, speedCalibrationOffsetKmh)
        val limit = route?.speedLimitAt(segmentIndex)

        if (limit == null || limit <= 0) {
            lastLimitKmh = null
            isOverspeeding = false
            return SpeedLimitStatus(
                currentSpeedKmh = calibrated,
                speedLimitKmh = null,
                isOverspeeding = false,
                shouldAlert = false
            )
        }

        if (lastLimitKmh != null && limit < lastLimitKmh!!) {
            isOverspeeding = false
            lastAlertAtMs = 0L
        }
        lastLimitKmh = limit

        val triggerSpeed = limit + overspeedToleranceKmh
        val clearSpeed = limit + (overspeedToleranceKmh - hysteresisKmh).coerceAtLeast(0.0)
        var shouldAlert = false

        if (calibrated > triggerSpeed) {
            val cooldownElapsed = lastAlertAtMs == 0L || (nowMs - lastAlertAtMs) >= alertCooldownMs
            if (!isOverspeeding || cooldownElapsed) {
                shouldAlert = true
                lastAlertAtMs = nowMs
            }
            isOverspeeding = true
        } else if (calibrated <= clearSpeed) {
            isOverspeeding = false
        }

        return SpeedLimitStatus(
            currentSpeedKmh = calibrated,
            speedLimitKmh = limit,
            isOverspeeding = isOverspeeding,
            shouldAlert = shouldAlert
        )
    }

    companion object {
        /** Adds +2 km/h when moving (>= 2 km/h) so GPS matches the car speedometer; keeps 0 when stopped. */
        fun calibrateSpeedKmh(rawSpeedKmh: Double, offsetKmh: Double = 2.0): Double {
            if (!rawSpeedKmh.isFinite() || rawSpeedKmh < 2.0) return 0.0
            return (rawSpeedKmh + offsetKmh).coerceIn(0.0, 320.0)
        }

        /** Plays the bundled subtle two-tone speed chime and triggers a short double haptic pulse. */
        fun triggerOverspeedFeedback(context: Context, muted: Boolean = false) {
            if (!muted) {
                try {
                    val afd = context.assets.openFd("siro_nav/audio/speed_chime.mp3")
                    val player = MediaPlayer()
                    player.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    player.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                    afd.close()
                    player.setVolume(0.75f, 0.75f)
                    player.setOnCompletionListener { p -> runCatching { p.release() } }
                    player.setOnErrorListener { p, _, _ -> runCatching { p.release() }; true }
                    player.prepare()
                    player.start()
                } catch (_: Exception) {
                }
            }
            try {
                val pattern = longArrayOf(0, 75, 65, 75)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                    vm?.defaultVibrator?.vibrate(VibrationEffect.createWaveform(pattern, -1))
                } else {
                    @Suppress("DEPRECATION")
                    val vib = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        vib?.vibrate(VibrationEffect.createWaveform(pattern, -1))
                    } else {
                        @Suppress("DEPRECATION")
                        vib?.vibrate(pattern, -1)
                    }
                }
            } catch (_: Exception) {
            }
        }
    }
}
