package com.animevost.app.navigation

import android.net.Uri
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Person
import androidx.compose.ui.graphics.vector.ImageVector
import com.animevost.app.core.domain.util.AnimeVostUrls.animeResolverPath
import com.animevost.app.feature.detail.DETAIL_NEWS_ID
import com.animevost.app.feature.player.START_FROM_BEGINNING

sealed class Screen(
    val route: String,
    val title: String,
    val icon: ImageVector,
    val iconOutlined: ImageVector,
) {
    data object Home : Screen("home", "Главная", Icons.Filled.Home, Icons.Outlined.Home)
    data object Favorites : Screen("favorites", "Библиотека", Icons.Filled.Bookmarks, Icons.Outlined.Bookmarks)
    data object Schedule : Screen("schedule", "Расписание", Icons.Filled.CalendarMonth, Icons.Outlined.CalendarMonth)
    data object Profile : Screen("profile", "Профиль", Icons.Filled.Person, Icons.Outlined.Person)

    companion object {
        val bottomNavItems: List<Screen> by lazy { listOf(Home, Favorites, Schedule, Profile) }
    }
}

object NavRoutes {
    const val FILTERED_LIST = "filtered_list/{filterType}/{filterValue}/{filterLabel}"
    const val ANIME_DETAIL = "anime_detail/{url}?$DETAIL_NEWS_ID={$DETAIL_NEWS_ID}"
    const val PLAYER = "player/{videoId}/{episodeName}/{animeUrl}?$START_FROM_BEGINNING={$START_FROM_BEGINNING}"
    const val LOGIN = "login"
    const val REGISTER = "register"
    const val SETTINGS = "settings"

    fun filteredList(filterType: String, filterValue: String, filterLabel: String): String =
        "filtered_list/$filterType/${Uri.encode(filterValue)}/${Uri.encode(filterLabel)}"

    fun animeDetail(url: String, newsId: Int = 0): String {
        val path = if (url.isBlank() && newsId > 0) animeResolverPath(newsId) else url
        val route = "anime_detail/${Uri.encode(path)}"
        return if (newsId > 0) "$route?$DETAIL_NEWS_ID=$newsId" else route
    }

    fun player(videoId: String, episodeName: String, animeUrl: String, startFromBeginning: Boolean = false): String {
        val path = "player/${Uri.encode(videoId)}/${Uri.encode(episodeName)}/${Uri.encode(animeUrl)}"
        return if (startFromBeginning) "$path?$START_FROM_BEGINNING=true" else path
    }
}
