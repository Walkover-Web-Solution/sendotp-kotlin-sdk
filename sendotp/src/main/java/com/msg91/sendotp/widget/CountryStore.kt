package com.msg91.sendotp.widget

import android.content.Context
import com.msg91.sendotp.Country
import org.json.JSONArray

internal object CountryStore {
    @Volatile
    private var cached: List<Country>? = null

    fun all(context: Context): List<Country> {
        cached?.let { return it }
        synchronized(this) {
            cached?.let { return it }
            val loaded = load(context)
            cached = loaded
            return loaded
        }
    }

    fun findByCode(context: Context, code: String?): Country? {
        if (code.isNullOrBlank()) return null
        return all(context).firstOrNull { it.code.equals(code, ignoreCase = true) }
    }

    private fun load(context: Context): List<Country> {
        return try {
            val json = context.assets.open("countries.json").bufferedReader().use { it.readText() }
            val array = JSONArray(json)
            val list = ArrayList<Country>(array.length())
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                list.add(
                    Country(
                        name = item.optString("name"),
                        code = item.optString("code"),
                        dialCode = item.optString("dial_code"),
                        flag = item.optString("flag")
                    )
                )
            }
            list
        } catch (_: Exception) {
            listOf(Country.INDIA)
        }
    }
}
