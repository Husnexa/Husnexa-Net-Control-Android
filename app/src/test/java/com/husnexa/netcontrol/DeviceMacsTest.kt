package com.husnexa.netcontrol

import com.husnexa.netcontrol.router.DeviceMacs
import com.husnexa.netcontrol.router.RouterDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceMacsTest {
    private fun dev(name: String, mac: String, ip: String = "192.168.100.5", type: String = "Wi-Fi 5G") =
        RouterDevice(index = 0, name = name, mac = mac, ip = ip, maxDsKbps = 0, maxUsKbps = 0, isBlocked = false, connType = type)

    private val a = dev("iPhone", "AA:00:00:00:00:01", "192.168.100.5")
    private val b = dev("iPhone", "AA:00:00:00:00:02", "192.168.100.6")

    @Test fun otherBandOfTheSamePhoneIsOffered() {
        val known = mapOf("iphone" to listOf(a.mac, b.mac))
        assertEquals(listOf(b.mac), DeviceMacs.extras(a, listOf(a), known, "192.168.100.9"))
    }

    @Test fun twoPhonesWithTheSameNameAreNeverMixed() {
        val known = mutableMapOf("iphone" to mutableListOf(a.mac, b.mac))
        assertTrue(DeviceMacs.extras(a, listOf(a, b), known, "").isEmpty())
        assertTrue(DeviceMacs.remember(known, listOf(a, b)))
        assertTrue(known.isEmpty())
    }

    @Test fun macListedUnderAnotherNameIsLeftOut() {
        val other = dev("Laptop", b.mac, "192.168.100.6")
        assertTrue(DeviceMacs.extras(a, listOf(a, other), mapOf("iphone" to listOf(b.mac)), "").isEmpty())
    }

    @Test fun thisPhoneAndNamelessDevicesHaveNoExtras() {
        val known = mapOf("iphone" to listOf(b.mac), "unknown" to listOf(b.mac))
        assertTrue(DeviceMacs.extras(a, listOf(a), known, a.ip).isEmpty())
        assertTrue(DeviceMacs.extras(dev("unknown", a.mac), listOf(), known, "").isEmpty())
    }

    @Test fun onlyTheNewestMacsAreKept() {
        val known = mutableMapOf<String, MutableList<String>>()
        for (i in 1..9) DeviceMacs.remember(known, listOf(dev("iPhone", "AA:00:00:00:00:0$i")))
        assertEquals(DeviceMacs.KEEP, known.getValue("iphone").size)
        assertEquals("AA:00:00:00:00:09", known.getValue("iphone").last())
        assertFalse(DeviceMacs.remember(known, listOf(dev("iPhone", "AA:00:00:00:00:09"))))
    }
}
