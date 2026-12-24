package com.husnexa.netcontrol.router

/** Which other MACs may belong to a device: a phone has one private MAC per Wi-Fi name. Pure logic, so it can be tested. */
object DeviceMacs {
    const val KEEP = 4 // a phone needs two (2.4 and 5 GHz); more is history
    private val GENERIC = setOf("", "-", "unknown", "unnamed device", "blocked device (offline)")

    fun key(name: String): String = name.trim().lowercase().let { if (it in GENERIC) "" else it }

    /**
     * Remembered MACs of [dev] besides its own. Names are not unique, so nothing is returned when another device with
     * the same name is on the list now (it could be this phone), and never a MAC that is listed under its own row.
     */
    fun extras(dev: RouterDevice, listed: List<RouterDevice>, known: Map<String, List<String>>, ownIp: String): List<String> {
        val key = key(dev.name)
        if (key.isEmpty() || (ownIp.isNotEmpty() && dev.ip == ownIp)) return emptyList()
        val own = dev.mac.uppercase()
        val others = listed.filter { it.mac.uppercase() != own && it.connType != "Offline" }
        if (others.any { key(it.name) == key }) return emptyList()
        val taken = others.map { it.mac.uppercase() }.toSet()
        return known[key].orEmpty().map { it.uppercase() }.filter { it != own && it !in taken }.distinct()
    }

    /** Adds what is on the list now; a MAC belongs to one name only and each name keeps its newest [KEEP] MACs. True when changed. */
    fun remember(known: MutableMap<String, MutableList<String>>, listed: List<RouterDevice>): Boolean {
        val before = known.mapValues { it.value.toList() }
        val online = listed.filter { it.connType != "Offline" && key(it.name).isNotEmpty() }
        // two of them connected at once are two devices, not one device with two MACs
        val shared = online.groupBy { key(it.name) }.filterValues { it.size > 1 }.keys
        known.keys.removeAll(shared)
        for (dev in online) {
            val key = key(dev.name)
            if (key in shared) continue
            val mac = dev.mac.uppercase()
            known.values.forEach { it.remove(mac) }
            known.getOrPut(key) { mutableListOf() } += mac
        }
        known.values.forEach { while (it.size > KEEP) it.removeAt(0) }
        known.entries.removeAll { it.value.isEmpty() }
        return known != before
    }
}
