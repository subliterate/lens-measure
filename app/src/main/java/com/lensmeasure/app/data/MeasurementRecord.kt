package com.lensmeasure.app.data

import org.json.JSONObject

data class MeasurementRecord(
    val id: Long,
    val timestampMs: Long,
    val mode: String,         // "AR 3D", "PHOTO RULER", "TILT HEIGHT"
    val subMode: String,      // "LINE", "HEIGHT", "AREA", "RECT", etc.
    val primaryLabel: String, // e.g., "42.5 cm"
    val details: String,      // e.g., "3 segments · Perimeter: 1.24 m"
    val snapshotUri: String? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("timestampMs", timestampMs)
        put("mode", mode)
        put("subMode", subMode)
        put("primaryLabel", primaryLabel)
        put("details", details)
        if (snapshotUri != null) put("snapshotUri", snapshotUri)
    }

    companion object {
        fun fromJson(obj: JSONObject): MeasurementRecord = MeasurementRecord(
            id = obj.optLong("id", System.currentTimeMillis()),
            timestampMs = obj.optLong("timestampMs", System.currentTimeMillis()),
            mode = obj.optString("mode", "MEASURE"),
            subMode = obj.optString("subMode", "LINE"),
            primaryLabel = obj.optString("primaryLabel", ""),
            details = obj.optString("details", ""),
            snapshotUri = if (obj.has("snapshotUri") && !obj.isNull("snapshotUri")) obj.getString("snapshotUri") else null
        )
    }
}
