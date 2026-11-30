package com.animevost.app.core.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.animevost.app.core.data.db.FavoriteDao
import com.animevost.app.core.data.db.FavoriteEntity
import com.animevost.app.core.domain.util.Result
import com.animevost.sdk.error.AnimeVostHttpException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class FavoriteRemovalTest {

    private val dao = MemoryFavoriteDao()
    private val survivor = favorite(99)

    @Test
    fun `signed in removal uses the saved ID and is safe to repeat`() = runBlocking {
        val requests = mutableListOf<String>()
        val repo = repository { path ->
            requests += path
            when (path) {
                REMOVE -> "OK"
                "favorites/" -> listing(survivor)
                else -> error(path)
            }
        }
        dao.insertAll(listOf(favorite(42).copy(url = survivor.url), survivor))

        repo.removeFavorite(42)
        repo.removeFavorite(42)

        assertEquals(listOf(REMOVE, "favorites/"), requests)
        assertEquals(listOf(survivor), dao.getAllList())
    }

    @Test
    fun `a remote entry on another page keeps the local favorite until deletion succeeds`() = runBlocking {
        dao.insertAll(listOf(favorite(42), survivor))
        var stillPresent = true
        val repo = repository { path ->
            when (path) {
                REMOVE -> throw AnimeVostHttpException(404, "Missing")
                "favorites/" -> if (stillPresent) {
                    listing(survivor) + """<div class="pnext"><a>2</a></div>"""
                } else {
                    listing(survivor)
                }
                "favorites/page/2/" -> listing(favorite(42))
                else -> error(path)
            }
        }
        assertFailsWith<IllegalStateException> { repo.removeFavorite(42) }
        assertEquals(setOf(42, 99), dao.getAllIds().toSet())

        stillPresent = false
        repo.removeFavorite(42)
        assertEquals(listOf(survivor), dao.getAllList())
    }

    @Test
    fun `a failed verification leaves the local entry available for retry`() = runBlocking {
        dao.insert(favorite(42))
        val repo = repository { path ->
            when (path) {
                REMOVE -> "OK"
                "favorites/" -> throw AnimeVostHttpException(503, "Unavailable")
                else -> error(path)
            }
        }
        assertFailsWith<AnimeVostHttpException> { repo.removeFavorite(42) }
        assertEquals(listOf(42), dao.getAllIds())
    }

    @Test
    fun `a sync with an incomplete server listing keeps the recovered URL and card`() = runBlocking {
        val recovered = favorite(42)
        dao.insert(recovered)
        val repo = repository { path ->
            assertEquals("favorites/", path)
            listing(recovered.copy(url = survivor.url, title = "", posterUrl = ""))
        }
        assertIs<Result.Success<Unit>>(repo.loadRemoteFavorites())
        assertEquals(recovered, dao.getByNewsId(42))
    }

    private fun repository(response: (String) -> String): FavoriteRepositoryImpl {
        val preferences = object : DataStore<Preferences> {
            override val data = MutableStateFlow(emptyPreferences())
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
                transform(data.value).also { data.value = it }
        }
        return FavoriteRepositoryImpl(dao, testAnimeVostClient(userId = 1, response = response), preferences)
    }

    private fun favorite(id: Int) = FavoriteEntity(
        newsId = id,
        title = "Title $id",
        titleOriginal = "",
        posterUrl = TEST_BASE_URL + "$id.jpg",
        episodeInfo = "",
        url = TEST_BASE_URL + "tip/tv/$id-title.html",
        addedAt = id.toLong(),
    )

    private fun listing(entry: FavoriteEntity) = """
        <div class="shortstory">
            <div class="shortstoryHead"><h2><a href="${entry.url}">${entry.title}</a></h2></div>
            <a class="shortstoryShare" id="fav-id-${entry.newsId}"></a>
        </div>
    """.trimIndent()

    private companion object {
        const val REMOVE = "index.php?do=favorites&doaction=del&id=42"
    }
}

private class MemoryFavoriteDao : FavoriteDao {
    private val rows = MutableStateFlow<Map<Int, FavoriteEntity>>(emptyMap())

    override fun getAll() = rows.map { it.values.sortedByDescending(FavoriteEntity::addedAt) }
    override suspend fun getAllList() = rows.value.values.sortedByDescending(FavoriteEntity::addedAt)
    override suspend fun getPage(limit: Int, offset: Int) = getAllList().drop(offset).take(limit)
    override suspend fun isFavorite(newsId: Int) = newsId in rows.value
    override fun isFavoriteFlow(newsId: Int) = rows.map { newsId in it }
    override suspend fun getByNewsId(newsId: Int) = rows.value[newsId]
    override fun countFlow() = rows.map { it.size }
    override suspend fun getAllIds() = rows.value.keys.toList()

    override suspend fun insert(entity: FavoriteEntity) {
        rows.value += entity.newsId to entity
    }

    override suspend fun insertAll(entities: List<FavoriteEntity>) {
        rows.value += entities.associateBy(FavoriteEntity::newsId)
    }

    override suspend fun deleteByNewsId(newsId: Int) {
        rows.value -= newsId
    }

    override suspend fun updateReleaseStatus(newsId: Int, releaseStatus: String) {
        getByNewsId(newsId)?.let { insert(it.copy(releaseStatus = releaseStatus)) }
    }

    override suspend fun deleteAll() {
        rows.value = emptyMap()
    }
}
