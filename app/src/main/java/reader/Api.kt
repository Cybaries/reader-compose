package reader

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

private const val API = "https://api.mangadex.org"

data class Manga(val id: String, val title: String, val cover: String?, val about: String, val info: String)
data class Chapter(val id: String, val name: String, val detail: String)

object Api {
    lateinit var client: OkHttpClient

    fun init(context: Context) {
        if (::client.isInitialized) return
        client = OkHttpClient.Builder()
            .cache(Cache(File(context.cacheDir, "api"), 50L * 1024 * 1024))
            .addInterceptor { chain ->
                val request = chain.request().newBuilder().header("User-Agent", "AnshReader/1.0").build()
                val start = System.currentTimeMillis()
                val response = chain.proceed(request)
                if (!request.url.host.endsWith("mangadex.org") && request.url.host != "api.mangadex.network") report(response, System.currentTimeMillis() - start)
                response
            }
            .addNetworkInterceptor { chain ->
                val response = chain.proceed(chain.request())
                val url = chain.request().url
                if (url.host == "api.mangadex.org" && "at-home" !in url.encodedPath)
                    response.newBuilder().removeHeader("Pragma").header("Cache-Control", "max-age=300").build()
                else response
            }
            .build()
    }

    // MangaDex asks clients to report how its community image servers perform.
    private fun report(response: Response, millis: Long) {
        val body = JSONObject().put("url", response.request.url.toString()).put("success", response.isSuccessful)
            .put("bytes", response.body?.contentLength()?.coerceAtLeast(0) ?: 0).put("duration", millis)
            .put("cached", response.header("X-Cache")?.startsWith("HIT") == true)
        val request = Request.Builder().url("https://api.mangadex.network/report")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = Unit
            override fun onResponse(call: Call, response: Response) = response.close()
        })
    }

    private suspend fun json(url: String): JSONObject = withContext(Dispatchers.IO) {
        fun read(cache: CacheControl?) = Request.Builder().url(url)
            .apply { if (cache != null) cacheControl(cache) }.build()
            .let { client.newCall(it).execute() }
            .use { if (!it.isSuccessful) throw IOException("HTTP ${it.code}"); JSONObject(it.body!!.string()) }
        try {
            read(null)
        } catch (e: IOException) {
            // Offline: fall back to a saved copy, but never for short-lived page addresses.
            if ("at-home" in url) throw e
            try { read(CacheControl.FORCE_CACHE) } catch (ignored: IOException) { throw e }
        }
    }

    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
    private const val RATING = "&contentRating[]=safe&contentRating[]=suggestive"

    suspend fun manga(filter: String): List<Manga> =
        json("$API/manga?$filter&includes[]=cover_art$RATING&availableTranslatedLanguage[]=en")
            .getJSONArray("data").objects().map { item ->
                val id = item.getString("id")
                val a = item.getJSONObject("attributes")
                val names = a.getJSONObject("title")
                val file = item.getJSONArray("relationships").objects()
                    .firstOrNull { it.getString("type") == "cover_art" }
                    ?.optJSONObject("attributes")?.getString("fileName")
                Manga(
                    id,
                    names.optString("en", names.optString(names.keys().next())),
                    file?.let { "https://uploads.mangadex.org/covers/$id/$it.512.jpg" },
                    a.optJSONObject("description")?.optString("en").orEmpty().substringBefore("---").trim(),
                    a.optString("status").replaceFirstChar { it.uppercase() } + " · MangaDex",
                )
            }

    suspend fun chapters(id: String): List<Chapter> =
        json("$API/manga/$id/feed?limit=500&translatedLanguage[]=en&order[chapter]=desc" +
            "&includes[]=scanlation_group&includeExternalUrl=0$RATING")
            .getJSONArray("data").objects().map { item ->
                val a = item.getJSONObject("attributes")
                val group = item.getJSONArray("relationships").objects()
                    .firstOrNull { it.getString("type") == "scanlation_group" }
                    ?.optJSONObject("attributes")?.getString("name") ?: "No group"
                val number = if (a.isNull("chapter")) "Oneshot" else "Chapter " + a.getString("chapter")
                Chapter(item.getString("id"), number, a.optString("publishAt").take(10) + " · " + group)
            }

    suspend fun pages(chapterId: String): List<String> {
        val server = json("$API/at-home/server/$chapterId")
        val chapter = server.getJSONObject("chapter")
        val names = chapter.getJSONArray("dataSaver")
        val base = server.getString("baseUrl") + "/data-saver/" + chapter.getString("hash")
        return (0 until names.length()).map { "$base/${names.getString(it)}" }
    }
}
