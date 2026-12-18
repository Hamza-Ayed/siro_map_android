/**
 * وظيفة الملف: خدمة العميل لتنفيذ عمليات SiroRoutingService والاتصال بواجهات المنصة عند الحاجة.
 */
package com.siro.maps.service

import com.siro.maps.SiroMaps
import com.siro.maps.model.LatLng
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class RouteStep(
    val instructionAr: String,
    val distanceMeters: Double,
    val durationSeconds: Double,
    val maneuverSign: Int,
    val inclinePercentage: Double = 0.0,
    /** `tunnel` or `bridge` when this maneuver leads into one (server `env_next`). */
    val envNext: String? = null,
    /** `kobri` when the bridge is called "كوبري" in this country (Egypt, Saudi Arabia). */
    val envVariant: String? = null
)

data class SpeedLimitSegment(
    val startIndex: Int,
    val endIndex: Int,
    val kmh: Int
)

data class CommercialRoute(
    val coordinates: List<LatLng>,
    val steps: List<RouteStep>,
    val totalDistanceMeters: Double,
    val totalDurationSeconds: Double,
    val elevationGainMeters: Double = 0.0,
    val elevationLossMeters: Double = 0.0,
    val averageInclinePercentage: Double = 0.0,
    val maxInclinePercentage: Double = 0.0,
    val speedLimits: List<SpeedLimitSegment> = emptyList()
) {
    /** Posted road speed limit (km/h) at polyline point [index], or null when unavailable. */
    fun speedLimitAt(index: Int): Int? {
        for (seg in speedLimits) {
            if (index >= seg.startIndex && index <= seg.endIndex && seg.kmh > 0) {
                return seg.kmh
            }
        }
        return null
    }
}

/**
 * Commercial Routing Service calling Siro SaaS Routing Engine.
 */
class SiroRoutingService {

    suspend fun getRoute(
        origin: LatLng,
        destination: LatLng,
        profile: String = "car",
        locale: String = "ar",
        enableSpeedLimits: Boolean = false
    ): CommercialRoute? = withContext(Dispatchers.IO) {
        try {
            val slParam = if (enableSpeedLimits) "&speedLimits=true" else ""
            val urlString = "${SiroMaps.baseUrl}/api/maps/route?" +
                    "fromLat=${origin.latitude}&fromLng=${origin.longitude}&" +
                    "toLat=${destination.latitude}&toLng=${destination.longitude}&" +
                    "profile=$profile&steps=true&locale=$locale$slParam"

            val url = URL(urlString)
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10000
                readTimeout = 10000
                setRequestProperty("x-api-key", SiroMaps.apiKey)
                if (SiroMaps.deviceId.isNotEmpty()) {
                    setRequestProperty("x-siro-device-id", SiroMaps.deviceId)
                }
                setRequestProperty("x-siro-sdk", "siro_android")
                setRequestProperty("Accept", "application/json")
            }

            if (conn.responseCode == 200) {
                val reader = BufferedReader(InputStreamReader(conn.inputStream))
                val responseText = reader.use { it.readText() }
                return@withContext parseRouteResponse(responseText)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return@withContext null
    }

    /**
     * رد /api/maps/route مسطّح: distance (م)، duration (ث)، points (خط مرمّز بدقة 1e5)، instructions[].
     * الشكل القديم paths[0] (GraphHopper الخام) ما زال مقبولاً للتوافق. قبل 2026-12-04 كان المحلل يقرأ paths فقط
     * فيرمي "No path returned" مع كل رد من الخادم الحالي.
     */
    private fun parseRouteResponse(jsonString: String): CommercialRoute {
        val root = JSONObject(jsonString)
        val legacy = root.optJSONArray("paths")
        val path = if (legacy != null && legacy.length() > 0) legacy.getJSONObject(0) else root
        if (!path.has("points")) throw IllegalStateException("No route returned")

        val distance = path.optDouble("distance", 0.0)
        val durationSeconds = if (path.has("duration")) path.optDouble("duration", 0.0) else path.optDouble("time", 0.0) / 1000.0

        val coords = mutableListOf<LatLng>()
        val encoded = path.optString("points", "")
        val pointsObj = path.optJSONObject("points")
        if (pointsObj != null && pointsObj.has("coordinates")) {
            val arr = pointsObj.getJSONArray("coordinates")
            for (i in 0 until arr.length()) {
                val c = arr.getJSONArray(i)
                coords.add(LatLng(c.getDouble(1), c.getDouble(0)))
            }
        } else if (encoded.isNotEmpty()) {
            coords.addAll(decodePolyline(encoded))
        }

        val steps = mutableListOf<RouteStep>()
        val instrs = path.optJSONArray("instructions")
        if (instrs != null) {
            for (i in 0 until instrs.length()) {
                val inst = instrs.getJSONObject(i)
                steps.add(
                    RouteStep(
                        instructionAr = inst.optString("text", ""),
                        distanceMeters = inst.optDouble("distance", 0.0),
                        durationSeconds = inst.optDouble("time", 0.0) / 1000.0,
                        maneuverSign = inst.optInt("sign", 0),
                        envNext = inst.optString("env_next", "").ifEmpty { null },
                        envVariant = inst.optString("env_variant", "").ifEmpty { null }
                    )
                )
            }
        }

        val speedLimits = mutableListOf<SpeedLimitSegment>()
        val rawLimits = path.optJSONArray("speedLimits")
        if (rawLimits != null) {
            for (i in 0 until rawLimits.length()) {
                val seg = rawLimits.optJSONObject(i) ?: continue
                val kmh = seg.optInt("kmh", 0)
                if (kmh > 0) {
                    speedLimits.add(
                        SpeedLimitSegment(
                            startIndex = seg.optInt("startIndex", 0),
                            endIndex = seg.optInt("endIndex", 0),
                            kmh = kmh
                        )
                    )
                }
            }
        }

        return CommercialRoute(
            coordinates = coords,
            steps = steps,
            totalDistanceMeters = distance,
            totalDurationSeconds = durationSeconds,
            speedLimits = speedLimits
        )
    }

    companion object {
        /** فك خط Google المرمّز (precision 1e5) إلى نقاط. */
        fun decodePolyline(encoded: String): List<LatLng> {
            val out = ArrayList<LatLng>(encoded.length / 4)
            var index = 0
            var lat = 0
            var lng = 0
            while (index < encoded.length) {
                var result = 0
                var shift = 0
                var b: Int
                do { b = encoded[index++].code - 63; result = result or ((b and 0x1f) shl shift); shift += 5 } while (b >= 0x20 && index < encoded.length)
                lat += if (result and 1 != 0) (result shr 1).inv() else result shr 1
                result = 0; shift = 0
                do { b = encoded[index++].code - 63; result = result or ((b and 0x1f) shl shift); shift += 5 } while (b >= 0x20 && index < encoded.length)
                lng += if (result and 1 != 0) (result shr 1).inv() else result shr 1
                out.add(LatLng(lat / 1e5, lng / 1e5))
            }
            return out
        }
    }
}
