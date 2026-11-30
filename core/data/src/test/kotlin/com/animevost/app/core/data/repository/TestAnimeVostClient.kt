package com.animevost.app.core.data.repository

import com.animevost.sdk.AnimeVostClient
import com.animevost.sdk.config.AnimeVostConfig
import com.animevost.sdk.http.AnimeVostHttpClient

internal const val TEST_BASE_URL = "https://anime.test/"

internal fun testAnimeVostClient(userId: Int? = null, response: (String) -> String): AnimeVostClient {
    val http = object : AnimeVostHttpClient {
        override suspend fun get(url: String, headers: Map<String, String>) = response(url.removePrefix(TEST_BASE_URL))

        override suspend fun post(url: String, form: Map<String, String>, headers: Map<String, String>): String =
            error("Unexpected POST")

        override suspend fun postMultipart(url: String, form: Map<String, String>, headers: Map<String, String>): String =
            error("Unexpected multipart POST")

        override fun getCookie(name: String): String? = userId?.takeIf { name == "dle_user_id" }?.toString()
        override fun clearCookies() = Unit
    }
    return AnimeVostClient(AnimeVostConfig(baseUrl = TEST_BASE_URL), http)
}
