package com.mg4.routeplanner.data.net

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test

class GeocoderTest {

    @Test
    fun `blank query returns empty without any network call`() = runTest {
        // no MockWebServer: any transport attempt would fail the test loudly
        val geocoder = Geocoder(NetClient())
        assertTrue(geocoder.search("").isEmpty())
        assertTrue(geocoder.search("   ").isEmpty())
    }
}
