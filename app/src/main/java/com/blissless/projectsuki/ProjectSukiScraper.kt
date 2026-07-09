package com.blissless.projectsuki

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * projectsuki.com scraper for the MangaClient manga client.
 *
 * One chapter at a time — the caller MUST specify which chapter to fetch.
 *
 * Pipeline:
 *   1. GET /search?q=<title>  -> HTML, parse /book/<id> links + titles
 *   2. GET /book/<id>          -> HTML, parse chapter table:
 *      <a href="/read/<bookId>/<chapterId>/1">Chapter N</a>
 *      Each row has: chapter_id, title, language, group, views, date
 *   3. Find the requested chapter by number (pass 1: exact, pass 2: numeric)
 *   4. GET /read/<bookId>/<chapterId>/1  -> HTML, extract page 1 URL +
 *      chapter_hash (32-char hex)
 *   5. POST /callpage with JSON {bookid, chapterid, first:true}
 *      -> JSON {src: "<img src='.../002?'...><img src='.../003?'...>...",
 *                chapter_id, super: false}
 *      Parse all <img> URLs from the `src` HTML field.
 *   6. Combine page 1 (from reader HTML) + pages 2..N (from /callpage)
 *
 * Image URL pattern:
 *   https://projectsuki.com/images/gallery/<bookId>/<chapterHash>/00<pageNum>?
 *
 *   Page 1  = 001
 *   Page 9  = 009
 *   Page 10 = 0010   (NOT zero-padded to fixed width — it's "00" + number)
 *   Page 100 = 00100
 *
 *   The trailing "?" on the URL is required.
 *
 * Response shape:
 *   { "totalChapters": 37,
 *     "chapter": {
 *       "number": "36",
 *       "title": "Chapter 36",
 *       "group": "Setsu Scans",
 *       "images": ["https://projectsuki.com/images/gallery/.../001?", ...]
 *     } }
 *
 *   Error: { "error": "..." } or { "totalChapters": N, "error": "..." }
 */
object ProjectSukiScraper {

    private const val BASE = "https://projectsuki.com"
    private const val TAG = "ProjectSuki"

    private const val UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    fun scrape(
        @Suppress("UNUSED_PARAMETER") context: Context,
        mangaName: String?,
        anilistId: String?,
        chapter: String?
    ): Any {
        if (mangaName.isNullOrBlank()) {
            return mapOf("error" to "No manga name provided.")
        }
        if (chapter.isNullOrBlank()) {
            return mapOf(
                "error" to "No chapter provided. This extension requires a " +
                "chapter number (e.g. '1', '1.5')."
            )
        }

        // 1. Search
        val bookId = try {
            searchManga(mangaName)
        } catch (e: Exception) {
            return mapOf("error" to "Search failed: ${e.message}")
        } ?: return mapOf("error" to "No manga found for '$mangaName'.")

        // 2. Fetch chapter list from book page
        val chapters = try {
            listChapters(bookId)
        } catch (e: Exception) {
            return mapOf("error" to "Failed to list chapters: ${e.message}")
        }
        val totalChapters = chapters.size

        // 3. Find the requested chapter
        val match = findChapter(chapters, chapter.trim())
        if (match == null) {
            return mapOf(
                "totalChapters" to totalChapters,
                "error" to "Chapter '$chapter' not found. " +
                           "Available range: 1–$totalChapters."
            )
        }

        // 4. Fetch reader page 1 to get chapter_hash + page 1 URL
        val readerData = try {
            fetchReaderPage(bookId, match.chapterId)
        } catch (e: Exception) {
            return mapOf(
                "totalChapters" to totalChapters,
                "error" to "Failed to fetch chapter $chapter: ${e.message}"
            )
        }

        // 5. POST /callpage to get remaining pages (2..N)
        val remainingPages = try {
            fetchRemainingPages(bookId, match.chapterId)
        } catch (e: Exception) {
            // Non-fatal — page 1 is enough to return something
            Log.w(TAG, "callpage failed (non-fatal): ${e.message}")
            emptyList()
        }

        // 6. Combine all images
        val images = mutableListOf(readerData.page1Url)
        images.addAll(remainingPages)

        if (images.isEmpty()) {
            return mapOf(
                "totalChapters" to totalChapters,
                "error" to "Chapter $chapter returned no pages."
            )
        }

        val chapterObj = JSONObject()
        chapterObj.put("number", chapter.trim())
        chapterObj.put("title", match.title)
        chapterObj.put("group", match.group)
        chapterObj.put("images", JSONArray(images))

        return mapOf(
            "totalChapters" to totalChapters,
            "chapter" to chapterObj
        )
    }

    // ---------- Data classes ----------

    data class Chapter(
        val chapterId: String,
        val number: String,
        val title: String,
        val group: String,
    )

    data class ReaderData(
        val page1Url: String,
        val chapterHash: String,
    )

    // ---------- Search ----------

    /** Search projectsuki.com and return the top hit's book ID. */
    private fun searchManga(query: String): String? {
        val html = httpGet("$BASE/search?q=${URLEncoder.encode(query, "UTF-8")}")
        // Pattern: <a class="inherit-color" href="/book/123456">Title</a>
        val pattern = Regex(
            """<a class="inherit-color" href="/book/(\d+)">([^<]+)</a>"""
        )
        val match = pattern.find(html) ?: return null
        val bookId = match.groupValues[1]
        val title = match.groupValues[2].trim()
        Log.d(TAG, "search: '$query' -> bookId=$bookId title='$title'")
        return bookId
    }

    // ---------- Chapter list ----------

    /** Parse the chapter table from /book/<id>. */
    private fun listChapters(bookId: String): List<Chapter> {
        val html = httpGet("$BASE/book/$bookId")
        val chapters = mutableListOf<Chapter>()

        // Each row: <a href="/read/<bookId>/<chapterId>/1" ...>Chapter N</a>
        // Plus group: <a href="/group/<groupId>" ...>Group Name</a>
        val rowPattern = Regex(
            """<a href="/read/\d+/(\d+)/1"[^>]*>\s*(Chapter [^<]+)""",
            RegexOption.DOT_MATCHES_ALL
        )
        val groupPattern = Regex(
            """<a href="/group/\d+"[^>]*>([^<]+)</a>"""
        )

        // Split into rows to associate each chapter with its group
        val rows = Regex("""<tr class="row mx-0">(.*?)</tr>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(html)
            .map { it.groupValues[1] }
            .toList()

        for (row in rows) {
            val chMatch = rowPattern.find(row) ?: continue
            val chapterId = chMatch.groupValues[1]
            val title = chMatch.groupValues[2].trim()
            val groupMatch = groupPattern.find(row)
            val group = groupMatch?.groupValues?.get(1)?.trim() ?: ""

            // Extract chapter number from title (e.g. "Chapter 36" -> "36")
            val number = title.replace(Regex("^Chapter\\s+"), "").trim()

            chapters.add(Chapter(chapterId, number, title, group))
        }

        Log.d(TAG, "listChapters: found ${chapters.size} chapters for book $bookId")
        return chapters
    }

    // ---------- Chapter matching ----------

    private fun findChapter(chapters: List<Chapter>, requested: String): Chapter? {
        val requestedNorm = requested.trim()

        // Pass 1: exact match on chapter number
        for (ch in chapters) {
            if (ch.number == requestedNorm) return ch
        }

        // Pass 2: numeric equality — "1" matches 1.0, "1.5" matches 1.5
        val requestedNum = requestedNorm.toDoubleOrNull()
        if (requestedNum != null) {
            for (ch in chapters) {
                val chNum = ch.number.toDoubleOrNull()
                if (chNum != null && chNum == requestedNum) return ch
            }
        }

        return null
    }

    // ---------- Reader page ----------

    /** Fetch /read/<bookId>/<chapterId>/1 and extract page 1 URL + chapter hash. */
    private fun fetchReaderPage(bookId: String, chapterId: String): ReaderData {
        val html = httpGet("$BASE/read/$bookId/$chapterId/1")
        // Pattern: src="https://projectsuki.com/images/gallery/<bookId>/<hash>/001?"
        val pattern = Regex(
            """src="(https://projectsuki\.com/images/gallery/\d+/([a-f0-9]+)/00\d+\??)""""
        )
        val match = pattern.find(html)
            ?: throw IOException("Could not find page 1 image in reader HTML")

        val page1Url = match.groupValues[1]
        val chapterHash = match.groupValues[2]
        Log.d(TAG, "reader page: hash=$chapterHash, page1=$page1Url")
        return ReaderData(page1Url, chapterHash)
    }

    // ---------- /callpage (remaining pages) ----------

    /**
     * POST /callpage with {bookid, chapterid, first:true} to get pages 2..N.
     *
     * Returns a list of image URLs (excluding page 1, which comes from the
     * reader HTML).
     */
    private fun fetchRemainingPages(bookId: String, chapterId: String): List<String> {
        val payload = JSONObject().apply {
            put("bookid", bookId)
            put("chapterid", chapterId)
            put("first", true)
        }.toString()

        val responseBody = httpPostJson("$BASE/callpage", payload)
        val data = JSONObject(responseBody)
        val src = data.optString("src", "")
        if (src.isBlank()) return emptyList()

        // Parse all <img> URLs from the src HTML
        val pattern = Regex(
            """src='(https://projectsuki\.com/images/gallery/[^'\s]+)"""
        )
        val urls = pattern.findAll(src).map { it.groupValues[1] }.toList()
        Log.d(TAG, "callpage: ${urls.size} remaining pages")
        return urls
    }

    // ---------- HTTP ----------

    private fun httpGet(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
            setRequestProperty("Referer", "$BASE/")
        }
        try {
            val code = conn.responseCode
            if (code in 200..299) {
                return conn.inputStream.bufferedReader().use { it.readText() }
            }
            val err = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
            throw IOException("HTTP $code for $urlStr${if (err.isNotBlank()) ": ${err.take(200)}" else ""}")
        } finally {
            conn.disconnect()
        }
    }

    private fun httpPostJson(urlStr: String, jsonBody: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept", "application/json, */*;q=0.8")
            setRequestProperty("Content-Type", "application/json;charset=UTF-8")
            setRequestProperty("Referer", "$BASE/")
            doOutput = true
        }
        try {
            conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code in 200..299) {
                return conn.inputStream.bufferedReader().use { it.readText() }
            }
            val err = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
            throw IOException("HTTP $code for $urlStr${if (err.isNotBlank()) ": ${err.take(200)}" else ""}")
        } finally {
            conn.disconnect()
        }
    }
}
