package com.husnexa.netcontrol.router

import org.json.JSONArray
import org.json.JSONObject

/**
 * Writes JSON the way the modem's own web page does. Android's JSONObject.toString() writes "/" as "\\/" (the desktop
 * app and a browser do not), and the speed-limit table ("mac/kbps") and encrypted passwords are full of slashes.
 */
internal object ModemJson {
    fun write(value: Any?): String = StringBuilder().also { put(it, value) }.toString()

    private fun put(out: StringBuilder, v: Any?) {
        when (v) {
            null, JSONObject.NULL -> out.append("null")
            is JSONObject -> {
                out.append('{')
                var first = true
                for (k in v.keys()) {
                    if (!first) out.append(',')
                    first = false
                    quote(out, k)
                    out.append(':')
                    put(out, v.opt(k))
                }
                out.append('}')
            }
            is JSONArray -> {
                out.append('[')
                for (i in 0 until v.length()) {
                    if (i > 0) out.append(',')
                    put(out, v.opt(i))
                }
                out.append(']')
            }
            is Boolean -> out.append(v.toString())
            is Number -> out.append(JSONObject.numberToString(v))
            else -> quote(out, v.toString())
        }
    }

    private fun quote(out: StringBuilder, s: String) {
        out.append('"')
        for (c in s) when {
            c == '"' -> out.append("\\\"")
            c == '\\' -> out.append("\\\\")
            c == '\n' -> out.append("\\n")
            c == '\r' -> out.append("\\r")
            c == '\t' -> out.append("\\t")
            c < ' ' -> out.append("\\u%04x".format(c.code))
            else -> out.append(c)
        }
        out.append('"')
    }
}
