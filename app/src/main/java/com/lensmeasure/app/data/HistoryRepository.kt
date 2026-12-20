package com.lensmeasure.app.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.lensmeasure.app.math.UnitSystem
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream

class HistoryRepository(private val context: Context) {

    private val prefs = context.getSharedPreferences("lens_measure_prefs", Context.MODE_PRIVATE)
    private val historyFile = File(context.filesDir, "measurements_history.json")

    fun getUnitSystem(): UnitSystem {
        val name = prefs.getString("unit_system", UnitSystem.METRIC.name)
        return runCatching { UnitSystem.valueOf(name ?: UnitSystem.METRIC.name) }
            .getOrDefault(UnitSystem.METRIC)
    }

    fun setUnitSystem(system: UnitSystem) {
        prefs.edit().putString("unit_system", system.name).apply()
    }

    fun getCameraHeightCm(): Int = prefs.getInt("camera_height_cm", 150)

    fun setCameraHeightCm(cm: Int) {
        prefs.edit().putInt("camera_height_cm", cm.coerceIn(30, 250)).apply()
    }

    fun loadAll(): MutableList<MeasurementRecord> {
        if (!historyFile.exists()) return mutableListOf()
        return try {
            val arr = JSONArray(historyFile.readText())
            val list = mutableListOf<MeasurementRecord>()
            for (i in 0 until arr.length()) {
                list.add(MeasurementRecord.fromJson(arr.getJSONObject(i)))
            }
            list
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    fun addRecord(record: MeasurementRecord) {
        val current = loadAll()
        current.add(0, record)
        saveAll(current.take(200))
    }

    fun deleteRecord(id: Long) {
        val current = loadAll().filterNot { it.id == id }
        saveAll(current)
    }

    fun clearAll() {
        saveAll(emptyList())
    }

    private fun saveAll(records: List<MeasurementRecord>) {
        val arr = JSONArray()
        records.forEach { arr.put(it.toJson()) }
        historyFile.writeText(arr.toString())
    }

    /**
     * Saves an annotated measurement PNG into the device's Pictures/LensMeasure gallery folder.
     */
    fun saveSnapshotToGallery(bitmap: Bitmap, filePrefix: String = "LensMeasure"): Uri? {
        val fileName = "${filePrefix}_${System.currentTimeMillis()}.png"
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/LensMeasure")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
                resolver.openOutputStream(uri)?.use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                uri
            } else {
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                    "LensMeasure"
                )
                if (!dir.exists()) dir.mkdirs()
                val file = File(dir, fileName)
                FileOutputStream(file).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                Uri.fromFile(file)
            }
        } catch (_: Exception) {
            null
        }
    }
}
