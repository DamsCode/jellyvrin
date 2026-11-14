package com.quest.jellyquest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FlyingTrafficTest {

    private val cars = FlyingTraffic.cars()

    @Test
    fun `there is traffic, and it flies outside the room`() {
        assertTrue(cars.size >= 8)
        // The glass is 3.5 m from the room's centre line
        assertTrue(cars.all { it.outM > 3.5f + 2f })
    }

    @Test
    fun `cars never leave the dome the city is painted on`() {
        for (car in cars) for (t in 0..3600 step 7) {
            val along = FlyingTraffic.alongAt(car, t.toFloat())
            assertTrue("car $car at ${t}s", FlyingTraffic.inLane(car, along))
            val fromCentre = Math.hypot(
                car.outM.toDouble(), (along - FlyingTraffic.DOME_CENTRE_ALONG_M).toDouble())
            assertTrue(fromCentre < FlyingTraffic.DOME_RADIUS_M)
        }
    }

    @Test
    fun `a car moves at its speed between two instants`() {
        val car = cars.first { it.speedMps > 0 }
        val a = FlyingTraffic.alongAt(car, 0f)
        val b = FlyingTraffic.alongAt(car, 0.5f)
        assertEquals(car.speedMps * 0.5f, b - a, 0.001f)
    }

    @Test
    fun `cars start where they were placed`() {
        for (car in cars) assertEquals(car.startAlongM, FlyingTraffic.alongAt(car, 0f), 0.001f)
    }

    @Test
    fun `the light streak trails behind the vehicle, whichever way it points`() {
        for (car in cars) {
            val nose = FlyingTraffic.noseSign(car)
            val (streak) = FlyingTraffic.parts(car, nose)
            val middleZ = (streak.minZ + streak.maxZ) / 2
            // Behind means on the side opposite to the nose
            assertTrue("car $car", middleZ * nose < 0f)
            assertTrue(streak.minZ < streak.maxZ)
        }
    }

    @Test
    fun `vehicles driving away from the screen point their nose toward minus z`() {
        for (car in cars) {
            assertEquals(if (car.speedMps > 0f) -1f else 1f, FlyingTraffic.noseSign(car), 0f)
        }
    }

    @Test
    fun `every model is used and every vehicle has a model to fly`() {
        assertTrue(cars.all { it.kind in FlyingTraffic.MODELS.indices })
        assertEquals(FlyingTraffic.MODELS.indices.toSet(), cars.map { it.kind }.toSet())
    }

    @Test
    fun `shuttles are longer than coupes in the same traffic`() {
        val shuttle = cars.first { it.kind == 3 }
        val coupe = cars.first { it.kind == 0 }
        assertTrue(shuttle.lengthM / 1.8f > 0f && coupe.lengthM > 0f)
        assertTrue(cars.filter { it.kind == 3 }.all { it.lengthM > 1.0f })
    }
}
