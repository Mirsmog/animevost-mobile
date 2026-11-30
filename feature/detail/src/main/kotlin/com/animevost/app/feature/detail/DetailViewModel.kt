package com.animevost.app.feature.detail

import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.animevost.app.core.domain.model.AnimeDetail
import com.animevost.app.core.domain.model.AnimePreview
import com.animevost.app.core.domain.model.AnimeStatus
import com.animevost.app.core.domain.model.BetaFeature
import com.animevost.app.core.domain.model.Comment
import com.animevost.app.core.domain.model.CommentPage
import com.animevost.app.core.domain.model.CommentScope
import com.animevost.app.core.domain.model.Episode
import com.animevost.app.core.domain.model.VideoSource
import com.animevost.app.core.domain.model.nextWatchAction
import com.animevost.app.core.domain.repository.AnimeNotFoundException
import com.animevost.app.core.domain.repository.AuthRepository
import com.animevost.app.core.domain.repository.EpisodeDownloadManager
import com.animevost.app.core.domain.repository.FavoriteRepository
import com.animevost.app.core.domain.repository.FeatureFlagsRepository
import com.animevost.app.core.domain.repository.NotificationPreferencesRepository
import com.animevost.app.core.domain.repository.UserListRepository
import com.animevost.app.core.domain.repository.UserPreferencesRepository
import com.animevost.app.core.domain.repository.WatchProgressRepository
import com.animevost.app.core.domain.usecase.AddCommentUseCase
import com.animevost.app.core.domain.usecase.DeleteCommentUseCase
import com.animevost.app.core.domain.usecase.GetAnimeDetailUseCase
import com.animevost.app.core.domain.usecase.GetCommentReplyTemplateUseCase
import com.animevost.app.core.domain.usecase.GetCommentsUseCase
import com.animevost.app.core.domain.usecase.GetEpisodeDownloadSourcesUseCase
import com.animevost.app.core.domain.usecase.RateAnimeUseCase
import com.animevost.app.core.domain.usecase.ReportCommentUseCase
import com.animevost.app.core.domain.usecase.ToggleFavoriteUseCase
import com.animevost.app.core.domain.util.AnimeVostUrls.animeResolverPath
import com.animevost.app.core.domain.util.Result
import com.animevost.app.core.domain.util.onError
import com.animevost.app.core.domain.util.onSuccess
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class DetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val getAnimeDetailUseCase: GetAnimeDetailUseCase,
    private val toggleFavoriteUseCase: ToggleFavoriteUseCase,
    private val favoriteRepository: FavoriteRepository,
    private val notificationPreferencesRepository: NotificationPreferencesRepository,
    private val getEpisodeDownloadSourcesUseCase: GetEpisodeDownloadSourcesUseCase,
    private val episodeDownloadManager: EpisodeDownloadManager,
    private val rateAnimeUseCase: RateAnimeUseCase,
    private val getCommentsUseCase: GetCommentsUseCase,
    private val addCommentUseCase: AddCommentUseCase,
    private val getCommentReplyTemplateUseCase: GetCommentReplyTemplateUseCase,
    private val reportCommentUseCase: ReportCommentUseCase,
    private val deleteCommentUseCase: DeleteCommentUseCase,
    private val authRepository: AuthRepository,
    private val watchProgressRepository: WatchProgressRepository,
    private val userListRepository: UserListRepository,
    private val userPreferencesRepository: UserPreferencesRepository,
    private val featureFlagsRepository: FeatureFlagsRepository,
) : ViewModel() {

    private val savedNewsId = savedStateHandle.get<Int>(DETAIL_NEWS_ID)?.takeIf { it > 0 }
    private var loadJob: Job? = null
    private var favoriteNotificationsEnabled = true
    private var mutedFavoriteIds = emptySet<Int>()
    private val commentPageCache = mutableMapOf<Int, CommentPage>()
    private val commentFeeds = mutableMapOf<CommentScope, CommentFeed>()
    private var commentSourceTotalPages = 1
    private var commentLoadJob: Job? = null

    private val _uiState = MutableStateFlow(DetailUiState())
    val uiState: StateFlow<DetailUiState> = _uiState.asStateFlow()

    private val _effect = MutableSharedFlow<DetailEffect>()
    val effect: SharedFlow<DetailEffect> = _effect.asSharedFlow()

    init {
        authRepository.isLoggedInFlow
            .onEach { loggedIn -> _uiState.update { it.copy(isLoggedIn = loggedIn) } }
            .launchIn(viewModelScope)
        featureFlagsRepository.isEnabled(BetaFeature.WATCH_STATUS)
            .onEach { enabled -> _uiState.update { it.copy(watchStatusEnabled = enabled) } }
            .launchIn(viewModelScope)
        combine(
            notificationPreferencesRepository.favoriteNotificationsEnabled,
            notificationPreferencesRepository.mutedFavoriteIds,
        ) { enabled, mutedIds -> enabled to mutedIds }
            .onEach { (enabled, mutedIds) ->
                favoriteNotificationsEnabled = enabled
                mutedFavoriteIds = mutedIds
                _uiState.update { state ->
                    state.copy(
                        areFavoriteNotificationsEnabled = enabled,
                        isFavoriteNotificationMuted = state.anime?.id in mutedIds,
                    )
                }
            }
            .launchIn(viewModelScope)
    }

    private var progressJob: Job? = null
    private var watchStatusJob: Job? = null

    private fun observeWatchStatus(url: String) {
        watchStatusJob?.cancel()
        watchStatusJob = userListRepository.getStatusFlow(url)
            .onEach { status -> _uiState.update { it.copy(watchStatus = status) } }
            .launchIn(viewModelScope)
    }

    fun onEvent(event: DetailEvent) {
        when (event) {
            is DetailEvent.LoadAnime -> loadAnime(event.url)
            is DetailEvent.RateAnime -> rateAnime(event.rating)
            is DetailEvent.ToggleFavorite -> toggleFavorite()
            is DetailEvent.RemoveMissingEntry -> removeMissingEntry(event.entry)
            is DetailEvent.ToggleFavoriteNotification -> toggleFavoriteNotification()
            is DetailEvent.ToggleDescription -> toggleDescription()
            is DetailEvent.LoadMoreComments -> loadMoreComments()
            is DetailEvent.SelectCommentScope -> selectCommentScope(
                scope = event.scope,
            )
            is DetailEvent.UpdateCommentTextValue -> _uiState.update { it.copy(commentTextValue = event.value) }
            is DetailEvent.ReplyToComment -> replyToComment(event.comment)
            DetailEvent.CancelReply -> cancelReply()
            is DetailEvent.SubmitComment -> submitComment()
            is DetailEvent.ReportComment -> openReport(event.comment)
            is DetailEvent.UpdateReportTextValue -> _uiState.update { it.copy(reportTextValue = event.value) }
            DetailEvent.SubmitReport -> submitReport()
            DetailEvent.DismissReport -> dismissReport()
            is DetailEvent.RequestDeleteComment -> _uiState.update { it.copy(deleteTarget = event.comment) }
            DetailEvent.ConfirmDeleteComment -> deleteComment()
            DetailEvent.DismissDeleteComment -> _uiState.update { it.copy(deleteTarget = null) }
            is DetailEvent.ShowDownloadSheet -> showDownloadSheet(event.episode)
            is DetailEvent.HideDownloadSheet -> hideDownloadSheet()
            is DetailEvent.DownloadWithQuality -> downloadWithQuality(event.source)
            is DetailEvent.SetWatchStatus -> setWatchStatus(event.status)
            is DetailEvent.SelectEpisodeRange -> _uiState.update { it.copy(episodeRangeStart = event.start) }
        }
    }

    private fun loadAnime(url: String) {
        val currentState = _uiState.value
        if (currentState.isLoading) return
        if (currentState.animeUrl == url && currentState.anime != null && currentState.error == null) {
            return
        }
        resetCommentCaches()
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    anime = null,
                    error = null,
                    animeUrl = url,
                    userRating = 0,
                    comments = emptyList(),
                    commentScope = CommentScope.Anime,
                    commentsPage = 1,
                    commentsTotalPages = 1,
                    hasMoreComments = false,
                    commentTextValue = TextFieldValue(),
                    replyTarget = null,
                    replyMarkup = "",
                    reportTarget = null,
                    deleteTarget = null,
                )
            }
            val result = getAnimeDetailUseCase(url, savedNewsId)
            result.onSuccess { anime ->
                observeWatchStatus(anime.url)
                val isFav = favoriteRepository.isFavorite(anime.id)
                val preview = anime.toPreview()
                if (isFav) {
                    favoriteRepository.updateMetadata(preview)
                }
                _uiState.update {
                    it.copy(
                        anime = anime,
                        isFavorite = isFav,
                        isLoading = false,
                        areFavoriteNotificationsEnabled = favoriteNotificationsEnabled,
                        isFavoriteNotificationMuted = anime.id in mutedFavoriteIds,
                    )
                }
                loadComments()
                viewModelScope.launch {
                    userListRepository.enrichPreview(anime.url, preview)
                }
            }
            result.onError { cause, _ ->
                detailLoadErrors(cause).collect { error ->
                    _uiState.update { it.copy(isLoading = false, error = error) }
                }
            }
            // Load watch progress after anime is set (suspend call outside inline lambda)
            val anime = _uiState.value.anime ?: return@launch
            val savedRating = userPreferencesRepository.getUserRating(anime.id)
            _uiState.update { it.copy(userRating = savedRating) }
            progressJob?.cancel()
            progressJob = watchProgressRepository.observeForAnime(anime.id)
                .onEach { progress ->
                    _uiState.update {
                        it.copy(
                            watchedEpisodeIds = progress.filter { entry -> entry.isCompleted }
                                .mapTo(mutableSetOf()) { entry -> entry.episodeVideoId },
                            watchAction = nextWatchAction(anime.episodes, progress, anime.upcomingEpisode),
                        )
                    }
                }.launchIn(viewModelScope)
        }
    }

    private fun showDownloadSheet(episode: Episode) {
        _uiState.update { it.copy(isLoadingDownloadSources = true, downloadEpisodePending = episode) }
        viewModelScope.launch {
            getEpisodeDownloadSourcesUseCase(episode.videoId)
                .onSuccess { sources ->
                    _uiState.update { it.copy(downloadSources = sources, isLoadingDownloadSources = false) }
                }
                .onError { _, msg ->
                    _uiState.update { it.copy(isLoadingDownloadSources = false, downloadEpisodePending = null) }
                    _effect.emit(DetailEffect.ShowSnackbar("Ошибка: ${msg ?: "не удалось загрузить источники"}"))
                }
        }
    }

    private fun hideDownloadSheet() {
        _uiState.update {
            it.copy(downloadEpisodePending = null, downloadSources = emptyList(), isLoadingDownloadSources = false)
        }
    }

    private fun downloadWithQuality(source: VideoSource) {
        val episode = _uiState.value.downloadEpisodePending ?: return
        val animeTitle = _uiState.value.anime?.title ?: "Anime"
        val downloadUrl = source.downloadUrl.ifBlank { source.url }
        try {
            episodeDownloadManager.enqueue(
                url = downloadUrl,
                fileName = "$animeTitle - ${episode.name}",
                title = "$animeTitle - ${episode.name}",
            )
            hideDownloadSheet()
            viewModelScope.launch {
                _effect.emit(DetailEffect.ShowSnackbar("Загрузка начата: ${episode.name}"))
            }
        } catch (_: Exception) {
            hideDownloadSheet()
            viewModelScope.launch {
                _effect.emit(DetailEffect.ShowSnackbar("Не удалось начать загрузку"))
            }
        }
    }

    private fun rateAnime(rating: Int) {
        val anime = _uiState.value.anime ?: return
        if (!_uiState.value.isLoggedIn) {
            viewModelScope.launch { _effect.emit(DetailEffect.ShowSnackbar("Войдите в аккаунт чтобы оценить")) }
            return
        }
        if (_uiState.value.isRatingSubmitting) return
        viewModelScope.launch {
            _uiState.update { it.copy(isRatingSubmitting = true) }
            rateAnimeUseCase(anime.id, rating)
                .onSuccess { newRating ->
                    userPreferencesRepository.setUserRating(anime.id, rating)
                    _uiState.update {
                        it.copy(
                            userRating = rating,
                            isRatingSubmitting = false,
                            anime = it.anime?.copy(rating = newRating),
                        )
                    }
                    _effect.emit(DetailEffect.ShowSnackbar("Оценка сохранена"))
                }
                .onError { _, msg ->
                    _uiState.update { it.copy(isRatingSubmitting = false) }
                    _effect.emit(DetailEffect.ShowSnackbar(msg ?: "Не удалось сохранить оценку"))
                }
        }
    }

    private fun toggleFavorite() {
        val anime = _uiState.value.anime ?: return
        val preview = anime.toPreview()
        viewModelScope.launch {
            try {
                val isFav = toggleFavoriteUseCase(anime.id, preview)
                _uiState.update { it.copy(isFavorite = isFav) }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _effect.emit(DetailEffect.ShowSnackbar("Не удалось изменить избранное"))
            }
        }
    }

    private fun detailLoadErrors(cause: Throwable?): Flow<DetailLoadError> {
        if (cause !is AnimeNotFoundException) return flowOf(DetailLoadError.Unavailable)
        val newsId = cause.newsId ?: return flowOf(DetailLoadError.NotFound(emptyList()))
        return combine(
            favoriteRepository.isFavoriteFlow(newsId),
            userListRepository.getStatusFlow(animeResolverPath(newsId)),
        ) { isFavorite, status ->
            DetailLoadError.NotFound(
                buildList {
                    if (isFavorite) add(MissingLibraryEntry.Favorite(newsId))
                    if (status != null) add(MissingLibraryEntry.WatchList(newsId, status))
                },
            )
        }
    }

    private fun removeMissingEntry(entry: MissingLibraryEntry) {
        val state = _uiState.value
        val missing = state.error as? DetailLoadError.NotFound ?: return
        if (entry !in missing.entries || state.entryRemoval != EntryRemoval.Idle) return
        _uiState.update { it.copy(entryRemoval = EntryRemoval.Removing) }
        viewModelScope.launch {
            try {
                when (entry) {
                    is MissingLibraryEntry.Favorite -> favoriteRepository.removeFavorite(entry.newsId)
                    is MissingLibraryEntry.WatchList ->
                        userListRepository.setStatus(animeResolverPath(entry.newsId), status = null, preview = null)
                }
                _uiState.update { it.copy(entryRemoval = EntryRemoval.Removed) }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _uiState.update { it.copy(entryRemoval = EntryRemoval.Idle) }
                _effect.emit(DetailEffect.ShowSnackbar("Не удалось убрать тайтл. Попробуйте ещё раз."))
            }
        }
    }

    private fun toggleFavoriteNotification() {
        val state = _uiState.value
        val anime = state.anime ?: return
        if (!state.isFavorite) return
        if (!anime.releaseStatus.supportsEpisodeNotifications) return
        if (!state.areFavoriteNotificationsEnabled) {
            viewModelScope.launch {
                _effect.emit(
                    DetailEffect.ShowSnackbar("Включите уведомления об избранном в настройках"),
                )
            }
            return
        }
        viewModelScope.launch {
            notificationPreferencesRepository.setFavoriteMuted(
                animeId = anime.id,
                muted = !state.isFavoriteNotificationMuted,
            )
            _effect.emit(
                DetailEffect.ShowSnackbar(
                    if (state.isFavoriteNotificationMuted) {
                        "Уведомления для этого аниме включены"
                    } else {
                        "Уведомления для этого аниме отключены"
                    },
                ),
            )
        }
    }

    private fun AnimeDetail.toPreview(): AnimePreview = AnimePreview(
        id = id,
        title = title,
        titleOriginal = titleOriginal,
        posterUrl = posterUrl,
        episodeInfo = episodeInfo.ifBlank { episodeCount },
        url = url,
        releaseStatus = releaseStatus,
    )

    private fun toggleDescription() {
        _uiState.update { it.copy(isDescriptionExpanded = !it.isDescriptionExpanded) }
    }

    private fun loadComments(reset: Boolean = false) {
        if (reset) resetCommentCaches()
        loadCommentBatch(_uiState.value.commentScope)
    }

    private fun loadMoreComments() {
        val state = _uiState.value
        if (state.isLoadingComments || !state.hasMoreComments) return
        loadCommentBatch(state.commentScope)
    }

    private fun selectCommentScope(scope: CommentScope) {
        if (_uiState.value.commentScope == scope) return
        commentLoadJob?.cancel()
        val cachedFeed = commentFeeds[scope]
        _uiState.update {
            it.copy(
                commentScope = scope,
                comments = cachedFeed?.comments.orEmpty(),
                commentsPage = cachedFeed?.scannedPage?.coerceAtLeast(1) ?: 1,
                commentsTotalPages = commentSourceTotalPages,
                hasMoreComments = cachedFeed?.exhausted == false,
                isLoadingComments = false,
                commentTextValue = TextFieldValue(),
                replyTarget = null,
                replyMarkup = "",
                isPreparingReply = false,
            )
        }
        if (cachedFeed == null) loadCommentBatch(scope)
    }

    private fun loadCommentBatch(scope: CommentScope) {
        val anime = _uiState.value.anime ?: return
        if (_uiState.value.isLoadingComments) return
        commentLoadJob?.cancel()
        commentLoadJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingComments = true) }
            var feed = commentFeeds[scope] ?: CommentFeed()
            val initialSize = feed.comments.size
            var scannedInBatch = 0
            var failed = false

            while (
                !feed.exhausted &&
                scannedInBatch < COMMENT_SCAN_PAGE_LIMIT &&
                feed.comments.size == initialSize
            ) {
                val nextPage = feed.scannedPage + 1
                val page = commentPageCache[nextPage] ?: when (
                    val result = getCommentsUseCase(anime.id, nextPage, anime.url)
                ) {
                    is Result.Success -> result.data.also { loaded ->
                        commentPageCache[nextPage] = loaded
                    }
                    is Result.Error -> {
                        failed = true
                        break
                    }
                }

                if (nextPage == 1) {
                    commentSourceTotalPages = page.totalPages.coerceAtLeast(1)
                }
                val matching = page.comments.filter { it.scope == scope }
                feed = feed.copy(
                    comments = (feed.comments + matching).distinctBy { it.id },
                    scannedPage = nextPage,
                    exhausted = nextPage >= commentSourceTotalPages,
                )
                commentFeeds[scope] = feed
                scannedInBatch++
            }

            commentFeeds[scope] = feed
            if (_uiState.value.commentScope == scope) {
                _uiState.update {
                    it.copy(
                        comments = feed.comments,
                        isLoadingComments = false,
                        commentsPage = feed.scannedPage.coerceAtLeast(1),
                        commentsTotalPages = commentSourceTotalPages,
                        hasMoreComments = !feed.exhausted,
                    )
                }
                if (failed && feed.comments.isEmpty()) {
                    _effect.emit(DetailEffect.ShowSnackbar("Не удалось загрузить комментарии"))
                }
            }
        }
    }

    private fun resetCommentCaches() {
        commentLoadJob?.cancel()
        commentLoadJob = null
        commentPageCache.clear()
        commentFeeds.clear()
        commentSourceTotalPages = 1
        _uiState.update { it.copy(isLoadingComments = false) }
    }

    private fun replyToComment(comment: Comment) {
        if (!_uiState.value.isLoggedIn) {
            viewModelScope.launch { _effect.emit(DetailEffect.ShowSnackbar("Войдите в аккаунт чтобы ответить")) }
            return
        }
        _uiState.update {
            it.copy(
                replyTarget = comment,
                replyMarkup = "",
                isPreparingReply = true,
                commentTextValue = TextFieldValue(),
            )
        }
        viewModelScope.launch {
            getCommentReplyTemplateUseCase(comment.id)
                .onSuccess { markup ->
                    val newText = markup.ensureTrailingLineBreak()
                    _uiState.update {
                        it.copy(
                            replyMarkup = newText,
                            commentTextValue = TextFieldValue(),
                            isPreparingReply = false,
                        )
                    }
                }
                .onError { _, _ ->
                    val fallback = "[quote=${comment.author}]${comment.text.stripHtml().take(200)}[/quote]\n"
                    _uiState.update {
                        it.copy(
                            replyMarkup = fallback,
                            commentTextValue = TextFieldValue(),
                            isPreparingReply = false,
                        )
                    }
                }
        }
    }

    private fun cancelReply() {
        _uiState.update {
            it.copy(
                replyTarget = null,
                replyMarkup = "",
                isPreparingReply = false,
                commentTextValue = TextFieldValue(),
            )
        }
    }

    private fun submitComment() {
        val anime = _uiState.value.anime ?: return
        if (!_uiState.value.isLoggedIn) {
            viewModelScope.launch { _effect.emit(DetailEffect.ShowSnackbar("Войдите в аккаунт чтобы комментировать")) }
            return
        }
        val state = _uiState.value
        val visibleText = state.commentTextValue.text.trim()
        if (visibleText.isBlank()) return
        val text = buildString {
            append(state.replyMarkup)
            if (state.replyMarkup.isNotBlank() && !state.replyMarkup.endsWith('\n')) {
                append('\n')
            }
            append(visibleText)
        }.trim()
        viewModelScope.launch {
            _uiState.update { it.copy(isAddingComment = true) }
            addCommentUseCase(anime.id, text, state.commentScope)
                .onSuccess {
                    _uiState.update {
                        val updatedAnime = it.anime?.let { anime ->
                            anime.copy(commentCount = anime.commentCount + 1)
                        }
                        it.copy(
                            commentTextValue = TextFieldValue(),
                            isAddingComment = false,
                            replyTarget = null,
                            replyMarkup = "",
                            anime = updatedAnime,
                        )
                    }
                    loadComments(reset = true)
                    _effect.emit(DetailEffect.ShowSnackbar("Комментарий добавлен"))
                }
                .onError { _, msg ->
                    _uiState.update { it.copy(isAddingComment = false) }
                    _effect.emit(
                        DetailEffect.ShowSnackbar(
                            "Ошибка: ${msg ?: "не удалось добавить комментарий"}",
                        ),
                    )
                }
        }
    }

    private fun openReport(comment: Comment) {
        if (!_uiState.value.isLoggedIn) {
            viewModelScope.launch { _effect.emit(DetailEffect.ShowSnackbar("Войдите в аккаунт чтобы пожаловаться")) }
            return
        }
        _uiState.update {
            it.copy(
                reportTarget = comment,
                reportTextValue = TextFieldValue(),
            )
        }
    }

    private fun dismissReport() {
        _uiState.update {
            it.copy(
                reportTarget = null,
                reportTextValue = TextFieldValue(),
                isReportingComment = false,
            )
        }
    }

    private fun submitReport() {
        val target = _uiState.value.reportTarget ?: return
        val text = _uiState.value.reportTextValue.text.trim()
        if (text.isBlank() || _uiState.value.isReportingComment) return
        viewModelScope.launch {
            _uiState.update { it.copy(isReportingComment = true) }
            reportCommentUseCase(target.id, text)
                .onSuccess {
                    dismissReport()
                    _effect.emit(DetailEffect.ShowSnackbar("Жалоба отправлена"))
                }
                .onError { _, msg ->
                    _uiState.update { it.copy(isReportingComment = false) }
                    _effect.emit(DetailEffect.ShowSnackbar(msg ?: "Не удалось отправить жалобу"))
                }
        }
    }

    private fun deleteComment() {
        val target = _uiState.value.deleteTarget ?: return
        if (_uiState.value.deletingCommentId != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(deletingCommentId = target.id) }
            deleteCommentUseCase(target.id)
                .onSuccess {
                    commentPageCache.replaceAll { _, page ->
                        page.copy(comments = page.comments.filterNot { it.id == target.id })
                    }
                    commentFeeds.replaceAll { _, feed ->
                        feed.copy(comments = feed.comments.filterNot { it.id == target.id })
                    }
                    _uiState.update {
                        val updatedAnime = it.anime?.let { anime ->
                            anime.copy(commentCount = (anime.commentCount - 1).coerceAtLeast(0))
                        }
                        it.copy(
                            comments = it.comments.filterNot { comment -> comment.id == target.id },
                            deleteTarget = null,
                            deletingCommentId = null,
                            anime = updatedAnime,
                        )
                    }
                    _effect.emit(DetailEffect.ShowSnackbar("Комментарий удален"))
                }
                .onError { _, msg ->
                    _uiState.update { it.copy(deletingCommentId = null, deleteTarget = null) }
                    _effect.emit(DetailEffect.ShowSnackbar(msg ?: "Не удалось удалить комментарий"))
                }
        }
    }

    private fun setWatchStatus(status: AnimeStatus?) {
        val anime = _uiState.value.anime ?: return
        viewModelScope.launch {
            try {
                userListRepository.setStatus(anime.url, status, anime.toPreview())
            } catch (error: CancellationException) {
                throw error
            } catch (e: Exception) {
                _effect.emit(DetailEffect.ShowSnackbar("Ошибка сохранения статуса"))
            }
        }
    }

    private data class CommentFeed(
        val comments: List<Comment> = emptyList(),
        val scannedPage: Int = 0,
        val exhausted: Boolean = false,
    )

    private companion object {
        const val COMMENT_SCAN_PAGE_LIMIT = 4
    }
}

private fun String.ensureTrailingLineBreak(): String =
    if (endsWith('\n')) this else "$this\n"

private fun String.stripHtml(): String =
    replace(Regex("""<[^>]+>"""), " ")
        .replace("&nbsp;", " ")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&amp;", "&")
        .replace(Regex("""\s+"""), " ")
        .trim()
