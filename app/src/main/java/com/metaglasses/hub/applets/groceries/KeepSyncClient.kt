package com.metaglasses.hub.applets.groceries

import com.google.gson.Gson
import com.metaglasses.hub.core.data.HubSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

class KeepSyncClient(
    private val settingsProvider: () -> HubSettings
) {
    private val gson = Gson()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build()

    private fun buildUrl(path: String, query: Map<String, String?> = emptyMap()): String {
        val baseUrl = settingsProvider().keepServerUrl
        val base = baseUrl.toHttpUrlOrNull() ?: throw IOException("Invalid Keep sync server URL: $baseUrl")
        val builder = base.newBuilder()
        path.trimStart('/').split('/').forEach { seg -> if (seg.isNotEmpty()) builder.addPathSegment(seg) }
        query.forEach { (k, v) -> if (!v.isNullOrBlank()) builder.addQueryParameter(k, v) }
        return builder.build().toString()
    }

    suspend fun fetchHealth(): HealthPayload = withContext(Dispatchers.IO) {
        executeJson(Request.Builder().url(buildUrl("/api/health")).get().build(), HealthPayload::class.java)
    }

    suspend fun fetchList(forceSync: Boolean = false): GroceryListPayload = withContext(Dispatchers.IO) {
        val url = buildUrl(
            "/api/list",
            mapOf("list_title" to settingsProvider().keepListTitle, "force_sync" to forceSync.toString())
        )
        executeJson(Request.Builder().url(url).get().build(), GroceryListPayload::class.java)
    }

    suspend fun syncNow(): GroceryListPayload = withContext(Dispatchers.IO) {
        val url = buildUrl("/api/sync", mapOf("list_title" to settingsProvider().keepListTitle))
        executeJson(
            Request.Builder().url(url).post("{}".toRequestBody(jsonMediaType)).build(),
            GroceryListPayload::class.java
        )
    }

    suspend fun addItem(text: String): ItemMutationPayload = withContext(Dispatchers.IO) {
        val payload = gson.toJson(mapOf("text" to text, "list_title" to settingsProvider().keepListTitle))
        executeJson(
            Request.Builder().url(buildUrl("/api/items")).post(payload.toRequestBody(jsonMediaType)).build(),
            ItemMutationPayload::class.java
        )
    }

    suspend fun setItemChecked(itemId: String, checked: Boolean?): ItemMutationPayload = withContext(Dispatchers.IO) {
        val map = buildMap<String, Any?> {
            put("list_title", settingsProvider().keepListTitle)
            if (checked != null) put("checked", checked)
        }
        executeJson(
            Request.Builder()
                .url(buildUrl("/api/items/$itemId/toggle"))
                .post(gson.toJson(map).toRequestBody(jsonMediaType))
                .build(),
            ItemMutationPayload::class.java
        )
    }

    suspend fun scanPovPhoto(
        imageBytes: ByteArray,
        mimeType: String,
        hint: String? = null
    ): VisionScanPayload = withContext(Dispatchers.IO) {
        val s = settingsProvider()
        val ext = if (mimeType.contains("heic", ignoreCase = true)) "heic" else "jpg"
        val bodyBuilder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("image", "glasses_pov.$ext", imageBytes.toRequestBody(mimeType.toMediaType()))
            .addFormDataPart("list_title", s.keepListTitle)
            .addFormDataPart("auto_check", s.keepAutoCheckScans.toString())
            .addFormDataPart("min_confidence", s.keepMinConfidence.toString())
        if (!hint.isNullOrBlank()) bodyBuilder.addFormDataPart("hint", hint)

        executeJson(
            Request.Builder().url(buildUrl("/api/vision/scan")).post(bodyBuilder.build()).build(),
            VisionScanPayload::class.java
        )
    }

    private fun <T> executeJson(request: Request, clazz: Class<T>): T {
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("Keep server error (${response.code}): ${raw.take(160)}")
            }
            return gson.fromJson(raw, clazz)
        }
    }
}
