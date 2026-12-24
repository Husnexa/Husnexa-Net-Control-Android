package com.husnexa.netcontrol.router

/** A device as the modem reports it. */
data class RouterDevice(
    val index: Int,
    val name: String,
    val mac: String,
    val ip: String,
    val maxDsKbps: Int,
    val maxUsKbps: Int,
    val isBlocked: Boolean,
    val connType: String,
) {
    val hasLimit: Boolean get() = maxDsKbps > 0 || maxUsKbps > 0
}

/** [partial]: some of the steps worked, so it must not be shown as a full success. */
data class ActionResult(val ok: Boolean, val message: String, val partial: Boolean = false)
