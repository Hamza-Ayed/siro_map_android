/**
 * وظيفة الملف: يتحقق من فك الخط المرمّز الذي يعيده /api/maps/route (مثال Google المرجعي).
 */
package com.siro.maps.service

import org.junit.Assert.assertEquals
import org.junit.Test

class SiroRoutingParseTest {
    @Test
    fun decodesGoogleReferencePolyline() {
        val pts = SiroRoutingService.decodePolyline("_p~iF~ps|U_ulLnnqC_mqNvxq`@")
        assertEquals(3, pts.size)
        assertEquals(38.5, pts[0].latitude, 1e-6)
        assertEquals(-120.2, pts[0].longitude, 1e-6)
        assertEquals(43.252, pts[2].latitude, 1e-6)
        assertEquals(-126.453, pts[2].longitude, 1e-6)
    }
}
