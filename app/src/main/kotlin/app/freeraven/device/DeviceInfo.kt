package app.freeraven.device

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.StatFs

/** Hardware facts used to pick suggested models. */
data class DeviceInfo(
    val manufacturer: String,
    val model: String,
    val androidVersion: String,
    val socModel: String,
    val socName: String,
    val totalRamBytes: Long,
    val ramTierGb: Int,
    val freeStorageBytes: Long,
    val isOnePlus12: Boolean,
) {
    companion object {
        fun read(context: Context): DeviceInfo {
            val am = context.getSystemService(ActivityManager::class.java)
            val mem = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            val soc = Build.SOC_MODEL // API 31+, e.g. "SM8650"
            return DeviceInfo(
                manufacturer = Build.MANUFACTURER,
                model = Build.MODEL,
                androidVersion = Build.VERSION.RELEASE,
                socModel = soc,
                socName = socName(Build.SOC_MANUFACTURER, soc),
                totalRamBytes = mem.totalMem,
                ramTierGb = ramTierGb(mem.totalMem),
                freeStorageBytes = StatFs(context.filesDir.absolutePath).availableBytes,
                // OnePlus 12 model numbers: CPH2573 / CPH2581 (global/EU/IN), PJD110 (CN).
                isOnePlus12 = Build.MANUFACTURER.equals("OnePlus", ignoreCase = true) &&
                    (Build.MODEL in ONEPLUS_12_MODELS || soc.equals("SM8650", ignoreCase = true)),
            )
        }

        private val ONEPLUS_12_MODELS = setOf("CPH2573", "CPH2581", "CPH2583", "PJD110")

        /** RAM tiers the model catalog is sized for. */
        val TIERS = listOf(4, 6, 8, 12, 16, 24)

        /**
         * Android reports less than the marketed RAM (kernel and carve-outs take
         * some), so a 16 GB phone shows roughly 14.5–15.5 GB. Round up to the
         * nearest marketed size instead of comparing with >= 16.
         */
        fun ramTierGb(totalBytes: Long): Int {
            val gb = totalBytes / (1024.0 * 1024.0 * 1024.0)
            return TIERS.firstOrNull { gb <= it * 1.02 } ?: TIERS.last()
        }

        fun socName(manufacturer: String, model: String): String = when (model.uppercase()) {
            "SM8650" -> "Snapdragon 8 Gen 3"
            "SM8750" -> "Snapdragon 8 Elite"
            "SM8550" -> "Snapdragon 8 Gen 2"
            "SM8475" -> "Snapdragon 8+ Gen 1"
            "SM8450" -> "Snapdragon 8 Gen 1"
            "SM7675" -> "Snapdragon 7+ Gen 3"
            else -> listOf(manufacturer, model).filter { it.isNotBlank() && it != Build.UNKNOWN }.joinToString(" ").ifBlank { "Unknown chip" }
        }
    }
}

/** Suggested download pack per RAM tier. */
object SuggestedPack {
    /** [packBytes] is the suggested pack's total, computed from the model catalog. */
    fun describe(tierGb: Int, packBytes: Long): String {
        val pack = "Suggested download pack: %.1f GB (chat, vision, speech and memory).".format(packBytes / 1e9)
        return "${tierLine(tierGb)} $pack"
    }

    private fun tierLine(tierGb: Int): String = when {
        // FreeRaven's on-device models are 4B or smaller (larger ones do not run well on a phone).
        tierGb >= 16 -> "Every on-device model runs well, up to 4B, with room for speech and photo search."
        tierGb >= 12 -> "Models up to 4B run well. One model in memory at a time."
        else -> "Small models only (up to about 2B). Cloud models are recommended for harder tasks."
    }
}
