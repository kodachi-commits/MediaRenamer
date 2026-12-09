package com.mediarenamer.app.metadata

import android.content.Context

/** Holds the user-entered TMDB key. Never log the value. */
interface ApiKeyStore {
    fun getTmdbKey(): String?
    fun setTmdbKey(key: String?)
}

/**
 * App-private SharedPreferences (MODE_PRIVATE). The file is excluded from backup and device
 * transfer via res/xml/backup_rules.xml and data_extraction_rules.xml.
 */
class PrivateApiKeyStore(context: Context) : ApiKeyStore {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    override fun getTmdbKey(): String? = prefs.getString(KEY, null)?.ifBlank { null }
    override fun setTmdbKey(key: String?) {
        prefs.edit().apply { if (key.isNullOrBlank()) remove(KEY) else putString(KEY, key.trim()) }.apply()
    }
    override fun toString() = "PrivateApiKeyStore(***)"
    companion object { const val FILE = "credentials"; private const val KEY = "tmdb_api_key" }
}
