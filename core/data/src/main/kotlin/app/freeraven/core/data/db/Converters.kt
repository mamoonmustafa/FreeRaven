package app.freeraven.core.data.db

import androidx.room.TypeConverter
import org.json.JSONArray

/** Room converters. Enums are stored by name (Room's default); lists as JSON arrays. */
class Converters {
    @TypeConverter
    fun fromStringList(value: List<String>): String = JSONArray(value).toString()

    @TypeConverter
    fun toStringList(value: String): List<String> {
        val arr = JSONArray(value)
        return List(arr.length()) { arr.getString(it) }
    }
}
