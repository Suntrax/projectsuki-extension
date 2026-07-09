# ProjectSuki Extension

A scraper extension for the [MangaClient](https://github.com/Suntrax/manga-client)
app that resolves manga chapter page image URLs via **projectsuki.com**.

## How it works

When MangaClient queries this extension with a manga name and chapter number,
the extension:

1. **Search** — `GET /search?q=<title>` → parse server-rendered HTML for
   `/book/<id>` links + titles.
2. **Chapter list** — `GET /book/<book_id>` → parse the chapter table HTML.
   Each row has: `chapter_id`, title, language, scanlation group, views, date.
3. **Find chapter** — two-pass matcher (exact number → numeric equality).
4. **Reader page** — `GET /read/<book_id>/<chapter_id>/1` → extract page 1
   URL + `chapter_hash` (32-char hex) from the server-rendered HTML.
5. **Remaining pages** — `POST /callpage` with JSON
   `{bookid, chapterid, first: true}` → JSON response with an `src` field
   containing HTML with `<img>` tags for all remaining pages (2..N).
6. **Combine** — page 1 (from reader HTML) + pages 2..N (from `/callpage`).

## Data contract

Query URI (chapter is REQUIRED):
```
content://com.blissless.projectsuki.provider/scrape?manga=<title>&anilistId=<id>&chapter=<number>
```

### Success response

```json
{
  "totalChapters": 37,
  "chapter": {
    "number": "36",
    "title": "Chapter 36",
    "group": "Setsu Scans",
    "images": [
      "https://projectsuki.com/images/gallery/200170/4963b766146748bfa930e81ab5234a74/001?",
      "https://projectsuki.com/images/gallery/200170/4963b766146748bfa930e81ab5234a74/002?",
      "..."
    ]
  }
}
```

### Error responses

```json
{"error": "No manga name provided."}
{"error": "No chapter provided. This extension requires a chapter number ..."}
{"totalChapters": 37, "error": "Chapter '999' not found. Available range: 1–37."}
```

## Image URL pattern

```
https://projectsuki.com/images/gallery/<bookId>/<chapterHash>/00<pageNum>?
```

- `bookId` — numeric book ID (e.g. `200170`)
- `chapterHash` — 32-char hex hash, unique per chapter translation
- `pageNum` — page number (1-based)
- The filename uses `00` + page number (NOT fixed-width zero-padding):
  - Page 1 → `001`
  - Page 9 → `009`
  - Page 10 → `0010`
  - Page 100 → `00100`
- The trailing `?` is required.

The CDN requires no authentication but works best with a `Referer: https://projectsuki.com/` header.

## The `/callpage` endpoint

The reader page (`/read/<book>/<chapter>/1`) only renders page 1 in HTML. All
remaining pages are loaded via a JSON POST endpoint:

```
POST /callpage
Content-Type: application/json

{"bookid": "<book_id>", "chapterid": "<chapter_id>", "first": true}
```

Response:
```json
{
  "src": "<img src='.../002?' ...><img src='.../003?' ...>...",
  "chapter_id": "<chapter_id>",
  "super": false
}
```

- `src` — HTML string containing `<img>` tags for pages 2 through N (all of them in one call)
- `super` — `true` if more pages exist (call again with `first: false`); `false`/missing when done

In practice, the first `/callpage` call returns all remaining pages — no pagination loop needed.

## Package info

| Field                     | Value                                              |
| ------------------------- | -------------------------------------------------- |
| Package                   | `com.blissless.projectsuki`                        |
| Display name              | `Oni: ProjectSuki`                                |
| ContentProvider authority | `com.blissless.projectsuki.provider`               |
| Beacon action             | `com.blissless.mangaclient.EXTENSION_BEACON`       |

## Dependencies

None. Uses only Android built-in APIs (`HttpURLConnection`, `org.json`).

## Files

```
app/src/main/
├── AndroidManifest.xml
├── java/com/blissless/projectsuki/
│   ├── ExtensionBeaconReceiver.kt
│   ├── ScraperProvider.kt
│   └── ProjectSukiScraper.kt
└── keepRules/rules.keep
```
