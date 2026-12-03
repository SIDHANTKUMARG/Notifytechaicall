package com.notifytechai.callsync

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class ApiError(val code: Int, message: String) : IOException(message)
object Api {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build()
    fun post(base: String, path: String, body: JSONObject, token: String = ""): JSONObject {
        val request = Request.Builder().url(base.trimEnd('/') + path)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .apply { if (token.isNotEmpty()) header("Authorization", "Bearer $token") }.build()
        return execute(request)
    }
    fun get(base: String, path: String, token: String): JSONObject {
        return execute(Request.Builder().url(base.trimEnd('/') + path).header("Authorization", "Bearer $token").build())
    }
    private fun execute(request: Request): JSONObject {
        client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detail = runCatching { JSONObject(text).optString("detail") }.getOrDefault("")
                throw ApiError(response.code, detail.ifBlank { "Server response ${response.code}" })
            }
            return JSONObject(text)
        }
    }
}
