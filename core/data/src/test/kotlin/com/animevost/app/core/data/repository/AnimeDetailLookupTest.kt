package com.animevost.app.core.data.repository

import com.animevost.app.core.domain.model.AnimeDetail
import com.animevost.app.core.domain.repository.AnimeNotFoundException
import com.animevost.app.core.domain.util.Result
import com.animevost.sdk.error.AnimeVostHttpException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame

class AnimeDetailLookupTest {

    @Test
    fun `a moved title is recovered once by its saved ID and returns its canonical URL`() = runBlocking {
        val paths = mutableListOf<String>()
        val repo = repository { path ->
            paths += path
            if (path == OLD_PATH) throw notFound()
            detailPage(42)
        }
        val result = assertIs<Result.Success<AnimeDetail>>(repo.getAnimeDetail(OLD_PATH, 42))
        assertEquals(TEST_BASE_URL + "tip/tv/42-new.html", result.data.url)
        assertEquals(listOf(OLD_PATH, RESOLVER), paths)
    }

    @Test
    fun `a redirect to another title never replaces the saved favorite`() = runBlocking {
        val paths = mutableListOf<String>()
        val repo = repository { path ->
            paths += path
            if (path == RESOLVER) throw notFound()
            detailPage(99)
        }
        val error = assertIs<Result.Error>(repo.getAnimeDetail("tip/tv/99-other.html", 42))
        assertEquals(42, assertIs<AnimeNotFoundException>(error.exception).newsId)
        assertEquals(listOf("tip/tv/99-other.html", RESOLVER), paths)
    }

    @Test
    fun `a missing resolver URL is requested only once`() = runBlocking {
        val paths = mutableListOf<String>()
        val repo = repository { path ->
            paths += path
            throw notFound()
        }
        val error = assertIs<Result.Error>(repo.getAnimeDetail(RESOLVER))
        assertEquals(42, assertIs<AnimeNotFoundException>(error.exception).newsId)
        assertEquals(listOf(RESOLVER), paths)
    }

    @Test
    fun `server errors and a failed connection during recovery remain retryable`() = runBlocking {
        val unavailable = AnimeVostHttpException(503, "Unavailable")
        val repo = repository { path ->
            assertEquals(OLD_PATH, path)
            throw unavailable
        }
        assertSame(unavailable, assertIs<Result.Error>(repo.getAnimeDetail(OLD_PATH)).exception)

        val offline = IOException("Offline")
        val recovery = repository { path ->
            if (path == RESOLVER) throw offline
            throw notFound()
        }
        assertSame(offline, assertIs<Result.Error>(recovery.getAnimeDetail(OLD_PATH)).exception)
    }

    @Test
    fun `an unrecognizable page does not offer removal`() = runBlocking {
        val repo = repository { "<html><title>Maintenance</title></html>" }
        val error = assertIs<Result.Error>(repo.getAnimeDetail(OLD_PATH))
        assertFalse(error.exception is AnimeNotFoundException)
    }

    @Test
    fun `cancelling the request propagates to the caller`() {
        val repo = repository { throw CancellationException() }
        assertFailsWith<CancellationException> { runBlocking { repo.getAnimeDetail(OLD_PATH) } }
    }

    private fun repository(response: (String) -> String) =
        AnimeRepositoryImpl(testAnimeVostClient(response = response))

    private fun detailPage(id: Int) = """
        <meta property="og:url" content="${TEST_BASE_URL}tip/tv/$id-new.html">
        <div class="shortstory"><div class="shortstoryHead"><h1>Title $id</h1></div>
        <span id="vote-num-id-$id">1</span></div>
    """.trimIndent()

    private fun notFound() = AnimeVostHttpException(404, "Not Found")

    private companion object {
        const val OLD_PATH = "tip/tv/42-old.html"
        const val RESOLVER = "index.php?newsid=42"
    }
}
