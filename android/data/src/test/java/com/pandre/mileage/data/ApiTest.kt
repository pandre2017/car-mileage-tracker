package com.pandre.mileage.data

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

class ApiTest {
    @Test
    fun updateUsesPatchAndPreservesOriginalCreator() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setBody(
                        """{"id":"entry","fuelDate":"2026-11-02","odometerKm":1400,"litersHundredths":4000,"totalPriceCents":7000,"createdByUid":"spouse","createdAt":"2026-11-01T12:00:00Z"}"""
                    )
            )
            val api =
                Retrofit.Builder()
                    .baseUrl(server.url("/"))
                    .addConverterFactory(GsonConverterFactory.create())
                    .build()
                    .create(MileageApi::class.java)
            val updated =
                api.update(
                    "Bearer fixture-token",
                    "car",
                    "entry",
                    FuelInput("2026-11-02", 1400, 4000, 7000),
                )
            val request = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            assertEquals("PATCH", request.method)
            assertEquals("/v1/cars/car/fuel-entries/entry", request.path)
            assertEquals("Bearer fixture-token", request.getHeader("Authorization"))
            assertTrue(request.body.readUtf8().contains("\"litersHundredths\":4000"))
            assertEquals("spouse", updated.entity("car").createdByUid)
            assertEquals("UPDATE", updated.entity("car").operation)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun createUsesStableUuidIntegerAmountsAndBearerHeader() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setBody(
                        """{"id":"entry","fuelDate":"2026-11-01","odometerKm":1200,"litersHundredths":4237,"totalPriceCents":7520,"createdByUid":"driver","createdAt":"2026-11-01T12:00:00Z"}"""
                    )
            )
            val api =
                Retrofit.Builder()
                    .baseUrl(server.url("/"))
                    .addConverterFactory(GsonConverterFactory.create())
                    .build()
                    .create(MileageApi::class.java)
            val result =
                api.create(
                    "Bearer fixture-token",
                    "car",
                    "entry",
                    FuelInput("2026-11-01", 1200, 4237, 7520),
                )
            val request = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            assertEquals("PUT", request.method)
            assertEquals("/v1/cars/car/fuel-entries/entry", request.path)
            assertEquals("Bearer fixture-token", request.getHeader("Authorization"))
            assertTrue(request.body.readUtf8().contains("\"litersHundredths\":4237"))
            assertEquals("SYNCED", result.entity("car").state)
        } finally {
            server.shutdown()
        }
    }
}
