package com.blissless.projectsuki

import android.content.ContentProvider
import android.content.ContentValues
import android.content.UriMatcher
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * ContentProvider queried by the MangaClient app.
 *
 * Query URI (chapter is REQUIRED):
 *   content://com.blissless.projectsuki.provider/scrape
 *     ?manga=<title>&anilistId=<id>&chapter=<number>
 *
 * Returns:
 *   { "totalChapters": 37,
 *     "chapter": {"number":"36","title":"Chapter 36","group":"Setsu Scans","images":[...]}}
 */
class ScraperProvider : ContentProvider() {

    companion object {
        const val AUTHORITY = "com.blissless.projectsuki.provider"
        const val PATH_SCRAPE = "scrape"
        val CONTENT_URI: Uri = Uri.parse("content://$AUTHORITY/$PATH_SCRAPE")
        private const val CODE_SCRAPES = 1
        private const val TAG = "ProjectSuki"
    }

    private val uriMatcher = UriMatcher(UriMatcher.NO_MATCH).apply {
        addURI(AUTHORITY, PATH_SCRAPE, CODE_SCRAPES)
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri, projection: Array<String>?, selection: String?,
        selectionArgs: Array<String>?, sortOrder: String?
    ): Cursor? {
        if (uriMatcher.match(uri) != CODE_SCRAPES) return null

        val mangaName = uri.getQueryParameter("manga")
        val anilistId = uri.getQueryParameter("anilistId")
        val chapter = uri.getQueryParameter("chapter")
        val cursor = MatrixCursor(arrayOf("data"))

        Log.d(TAG, "scrape: manga='$mangaName' anilistId=$anilistId chapter='$chapter'")

        try {
            val result = ProjectSukiScraper.scrape(context!!, mangaName, anilistId, chapter)
            val json = serializeResult(result)
            Log.d(TAG, "result (${json.length} chars): ${json.take(300)}")
            cursor.addRow(arrayOf(json))
        } catch (e: Exception) {
            Log.e(TAG, "scrape threw", e)
            cursor.addRow(arrayOf(
                "{\"error\":\"Scraping failed: ${e.message?.replace("\"", "\\\"")}\"}"
            ))
        }
        return cursor
    }

    @Suppress("UNCHECKED_CAST")
    private fun serializeResult(result: Any): String {
        return when (result) {
            is Map<*, *> -> {
                val obj = JSONObject()
                for ((key, value) in result) {
                    when (value) {
                        is Map<*, *> -> obj.put(key.toString(), JSONObject(value as Map<*, *>))
                        is List<*> -> {
                            val arr = JSONArray()
                            for (item in value) arr.put(item)
                            obj.put(key.toString(), arr)
                        }
                        is JSONArray -> obj.put(key.toString(), value)
                        is JSONObject -> obj.put(key.toString(), value)
                        null -> obj.put(key.toString(), JSONObject.NULL)
                        else -> obj.put(key.toString(), value)
                    }
                }
                obj.toString()
            }
            is List<*> -> {
                val arr = JSONArray()
                for (item in result) arr.put(item)
                arr.toString()
            }
            else -> result.toString()
        }
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int = 0
}
