package com.animevost.app.core.domain.util

object AnimeVostUrls {
    const val BASE_URL = "https://v14.vost.pw/"
    const val RSS_URL = "${BASE_URL}rss.xml"
    const val EMOTICONS_URL = "${BASE_URL}engine/data/emoticons/"

    fun animeResolverPath(newsId: Int): String {
        require(newsId > 0) { "newsId must be positive" }
        return "index.php?newsid=$newsId"
    }
}
