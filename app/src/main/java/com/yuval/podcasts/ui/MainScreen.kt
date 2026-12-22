package com.yuval.podcasts.ui

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffoldDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.yuval.podcasts.R
import com.yuval.podcasts.data.Constants
import com.yuval.podcasts.ui.components.PlayerActions
import com.yuval.podcasts.ui.components.UnifiedPlayer
import com.yuval.podcasts.ui.navigation.BottomNavItem
import com.yuval.podcasts.ui.navigation.EpisodeDetailScreenRoute
import com.yuval.podcasts.ui.navigation.NewEpisodesScreenRoute
import com.yuval.podcasts.ui.navigation.PodcastDetailScreenRoute
import com.yuval.podcasts.ui.navigation.QueueScreenRoute
import com.yuval.podcasts.ui.navigation.SettingsScreenRoute
import com.yuval.podcasts.ui.navigation.SubscriptionsScreenRoute
import com.yuval.podcasts.ui.navigation.bottomNavItems
import com.yuval.podcasts.ui.screens.EpisodeDetailScreen
import com.yuval.podcasts.ui.screens.NewEpisodesScreen
import com.yuval.podcasts.ui.screens.PodcastDetailScreen
import com.yuval.podcasts.ui.screens.QueueScreen
import com.yuval.podcasts.ui.screens.SettingsScreen
import com.yuval.podcasts.ui.screens.SubscriptionsScreen
import com.yuval.podcasts.ui.viewmodel.EpisodeDetailUiState
import com.yuval.podcasts.ui.viewmodel.EpisodeDetailViewModel
import com.yuval.podcasts.ui.viewmodel.FeedsUiState
import com.yuval.podcasts.ui.viewmodel.FeedsViewModel
import com.yuval.podcasts.ui.viewmodel.NavBadgeViewModel
import com.yuval.podcasts.ui.viewmodel.PlayerViewModel
import com.yuval.podcasts.ui.viewmodel.PodcastDetailViewModel
import com.yuval.podcasts.ui.viewmodel.QueueViewModel
import com.yuval.podcasts.ui.viewmodel.SettingsViewModel
import kotlinx.collections.immutable.persistentListOf

private const val BADGE_OVERFLOW_LIMIT = 99
private const val DETAIL_SLIDE_DIVISOR = 6

@Composable
fun MainScreen(
    playerViewModel: PlayerViewModel = hiltViewModel()
) {
    val navController = rememberNavController()

    val navBadgeViewModel: NavBadgeViewModel = hiltViewModel()
    val queueCount by navBadgeViewModel.queueCount.collectAsStateWithLifecycle()
    val newEpisodeCount by navBadgeViewModel.newEpisodeCount.collectAsStateWithLifecycle()

    val feedsViewModel: FeedsViewModel = hiltViewModel()
    val refreshState by feedsViewModel.refreshState.collectAsStateWithLifecycle()
    val isRefreshing = refreshState.isRefreshing
    val refreshProgress = refreshState.refreshProgress
    val onRefreshAll = remember(feedsViewModel) { { feedsViewModel.refreshAll() } }

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination
    val isTopLevelDestination = currentDestination == null || bottomNavItems.any { item ->
        currentDestination.hierarchy.any { it.hasRoute(item.route::class) }
    }
    val adaptiveInfo = currentWindowAdaptiveInfoV2()
    val navLayoutType = if (isTopLevelDestination) {
        NavigationSuiteScaffoldDefaults.navigationSuiteType(adaptiveInfo)
    } else {
        NavigationSuiteType.None
    }
    val isDockedBottomNav = navLayoutType == NavigationSuiteType.NavigationBar ||
        navLayoutType == NavigationSuiteType.ShortNavigationBarCompact ||
        navLayoutType == NavigationSuiteType.ShortNavigationBarMedium

    NavigationSuiteScaffold(
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        layoutType = navLayoutType,
        navigationSuiteItems = {
            bottomNavItems.forEach { screen ->
                val selected = currentDestination?.hierarchy?.any {
                    it.hasRoute(screen.route::class)
                } == true
                val badgeCount = when (screen) {
                    BottomNavItem.Queue -> queueCount
                    BottomNavItem.NewEpisodes -> newEpisodeCount
                    else -> 0
                }
                item(
                    selected = selected,
                    modifier = Modifier.testTag("tab_${screen.tag}"),
                    onClick = {
                        if (selected) {
                            navController.popBackStack(screen.route, inclusive = false, saveState = true)
                        } else {
                            navController.navigate(screen.route) {
                                popUpTo(navController.graph.findStartDestination().id) {
                                    saveState = true
                                }
                                launchSingleTop = true
                                restoreState = true
                            }
                        }
                    },
                    icon = {
                        BadgedBox(
                            badge = {
                                if (badgeCount > 0) {
                                    Badge {
                                        Text(
                                            if (badgeCount > BADGE_OVERFLOW_LIMIT) {
                                                "$BADGE_OVERFLOW_LIMIT+"
                                            } else {
                                                badgeCount.toString()
                                            }
                                        )
                                    }
                                }
                            }
                        ) {
                            Icon(
                                imageVector = if (selected) screen.selectedIcon else screen.unselectedIcon,
                                contentDescription = null
                            )
                        }
                    },
                    label = { Text(stringResource(screen.titleRes)) }
                )
            }
        }
    ) {
        Scaffold(
            bottomBar = {
                // Collect 1Hz playback position updates inside bottomBar so MainScreen and
                // NavHost do not recompose every second during playback.
                val playerUiState by playerViewModel.uiState.collectAsStateWithLifecycle()
                val actions = remember(playerViewModel, navController) {
                    PlayerActions(
                        onToggleSpeed = { playerViewModel.toggleSpeed() },
                        onSeekBackward = { playerViewModel.seekBackward() },
                        onPlayPause = { playerViewModel.playPause() },
                        onSeekForward = { playerViewModel.seekForward() },
                        onSeekTo = { playerViewModel.seekTo(it) },
                        onEpisodeClick = { episodeId ->
                            navController.navigate(EpisodeDetailScreenRoute(episodeId)) {
                                launchSingleTop = true
                            }
                        }
                    )
                }
                UnifiedPlayer(
                    uiState = playerUiState,
                    actions = actions,
                    applyNavigationBarsPadding = !isDockedBottomNav
                )
            }
        ) { innerPadding ->
            val animMs = Constants.NAVIGATION_ANIMATION_MS
            NavHost(
                navController = navController,
                startDestination = QueueScreenRoute,
                modifier = Modifier.fillMaxSize(),
                enterTransition = { fadeIn(animationSpec = tween(animMs)) },
                exitTransition = { fadeOut(animationSpec = tween(animMs)) },
                popEnterTransition = { fadeIn(animationSpec = tween(animMs)) },
                popExitTransition = { fadeOut(animationSpec = tween(animMs)) }
            ) {
                composable<QueueScreenRoute> {
                    val queueViewModel: QueueViewModel = hiltViewModel()
                    val queueUiState by queueViewModel.uiState.collectAsStateWithLifecycle()
                    val queueTimeRemaining by queueViewModel.queueTimeRemaining.collectAsStateWithLifecycle()
                    val queueDownloadProgressMap by queueViewModel.downloadProgressMap.collectAsStateWithLifecycle()
                    val isPlaying by playerViewModel.isPlaying.collectAsStateWithLifecycle()
                    val currentMediaId by playerViewModel.currentMediaId.collectAsStateWithLifecycle()

                    QueueScreen(
                        uiState = queueUiState,
                        queueTimeRemaining = queueTimeRemaining,
                        isPlaying = isPlaying,
                        currentMediaId = currentMediaId,
                        downloadProgressMap = queueDownloadProgressMap,
                        isRefreshing = isRefreshing,
                        refreshProgress = refreshProgress,
                        onRefreshAll = onRefreshAll,
                        onEpisodeClick = { episodeId ->
                            navController.navigate(EpisodeDetailScreenRoute(episodeId))
                        },
                        onRemoveFromQueue = { episodeId -> queueViewModel.removeFromQueue(episodeId) },
                        onMoveToTop = { episodeId -> queueViewModel.moveToTop(episodeId) },
                        onMoveItem = { from, to -> queueViewModel.moveItem(from, to) },
                        onCommitReorder = { queueViewModel.commitReorder() },
                        onPlayQueue = { episodes, startIndex, position ->
                            playerViewModel.playQueue(episodes, startIndex, position)
                        },
                        onPause = { playerViewModel.playPause() },
                        contentPadding = innerPadding
                    )
                }
                composable<NewEpisodesScreenRoute> {
                    val feedsUiState by feedsViewModel.uiState.collectAsStateWithLifecycle()
                    val feedsDownloadProgressMap by feedsViewModel.downloadProgressMap.collectAsStateWithLifecycle()
                    NewEpisodesScreen(
                        uiState = feedsUiState,
                        downloadProgressMap = feedsDownloadProgressMap,
                        onEpisodeClick = { episodeId ->
                            navController.navigate(EpisodeDetailScreenRoute(episodeId))
                        },
                        onRefreshAll = onRefreshAll,
                        onDismissAll = { feedsViewModel.dismissAll() },
                        onDismissEpisode = { episode -> feedsViewModel.dismissEpisode(episode) },
                        onAddToQueue = { episode -> feedsViewModel.addToQueue(episode) },
                        onClearError = { feedsViewModel.clearError() },
                        contentPadding = innerPadding
                    )
                }
                composable<SubscriptionsScreenRoute> {
                    val feedsUiState by feedsViewModel.uiState.collectAsStateWithLifecycle()
                    SubscriptionsScreen(
                        podcasts = (feedsUiState as? FeedsUiState.Success)?.podcasts ?: persistentListOf(),
                        onPodcastClick = { feedUrl ->
                            navController.navigate(PodcastDetailScreenRoute(feedUrl))
                        },
                        onUnsubscribe = { feedUrl -> feedsViewModel.unsubscribePodcast(feedUrl) },
                        isRefreshing = isRefreshing,
                        refreshProgress = refreshProgress,
                        onRefreshAll = onRefreshAll,
                        contentPadding = innerPadding
                    )
                }
                composable<SettingsScreenRoute> {
                    val settingsViewModel: SettingsViewModel = hiltViewModel()
                    val settingsUiState by settingsViewModel.uiState.collectAsStateWithLifecycle()

                    SettingsScreen(
                        uiState = settingsUiState,
                        onAddPodcast = { url -> settingsViewModel.addPodcast(url) },
                        onImportOpml = { uri -> settingsViewModel.importOpml(uri) },
                        onExportOpml = { uri -> settingsViewModel.exportOpml(uri) },
                        onImportLocalAudio = { uri -> settingsViewModel.importLocalAudio(uri) },
                        onLogNoteChanged = { note -> settingsViewModel.onLogNoteChanged(note) },
                        onSaveLogNote = { settingsViewModel.saveLogNote() },
                        onDownloadLogs = { uri -> settingsViewModel.exportLogs(uri) },
                        onClearError = { settingsViewModel.clearMessages() },
                        onCheckForUpdates = { settingsViewModel.checkForUpdates() },
                        onDownloadUpdate = { settingsViewModel.downloadUpdate() },
                        onCancelUpdateDownload = { settingsViewModel.cancelUpdateDownload() },
                        onInstallUpdate = { settingsViewModel.triggerInstall() },
                        onInstallLaunched = { settingsViewModel.onInstallLaunched() },
                        onInstallError = { message -> settingsViewModel.onInstallError(message) },
                        isRefreshing = isRefreshing,
                        refreshProgress = refreshProgress,
                        onRefreshAll = onRefreshAll,
                        contentPadding = innerPadding
                    )
                }
                composable<PodcastDetailScreenRoute>(
                    enterTransition = {
                        slideIntoContainer(
                            towards = AnimatedContentTransitionScope.SlideDirection.Start,
                            animationSpec = tween(animMs),
                            initialOffset = { it / DETAIL_SLIDE_DIVISOR }
                        ) + fadeIn(animationSpec = tween(animMs))
                    },
                    exitTransition = { fadeOut(animationSpec = tween(animMs)) },
                    popEnterTransition = { fadeIn(animationSpec = tween(animMs)) },
                    popExitTransition = {
                        slideOutOfContainer(
                            towards = AnimatedContentTransitionScope.SlideDirection.End,
                            animationSpec = tween(animMs),
                            targetOffset = { it / DETAIL_SLIDE_DIVISOR }
                        ) + fadeOut(animationSpec = tween(animMs))
                    }
                ) {
                    val podcastDetailViewModel: PodcastDetailViewModel = hiltViewModel()
                    val episodes by podcastDetailViewModel.episodes.collectAsStateWithLifecycle()
                    val podcast by podcastDetailViewModel.podcast.collectAsStateWithLifecycle()
                    val downloadProgressMap by podcastDetailViewModel.downloadProgressMap.collectAsStateWithLifecycle()

                    PodcastDetailScreen(
                        episodes = episodes,
                        podcast = podcast,
                        downloadProgressMap = downloadProgressMap,
                        onBack = { navController.popBackStack() },
                        onEpisodeClick = { episodeId ->
                            navController.navigate(EpisodeDetailScreenRoute(episodeId))
                        },
                        onAddToQueue = { episode -> podcastDetailViewModel.addToQueue(episode) },
                        contentPadding = innerPadding
                    )
                }
                composable<EpisodeDetailScreenRoute>(
                    enterTransition = {
                        slideIntoContainer(
                            towards = AnimatedContentTransitionScope.SlideDirection.Start,
                            animationSpec = tween(animMs),
                            initialOffset = { it / DETAIL_SLIDE_DIVISOR }
                        ) + fadeIn(animationSpec = tween(animMs))
                    },
                    exitTransition = { fadeOut(animationSpec = tween(animMs)) },
                    popEnterTransition = { fadeIn(animationSpec = tween(animMs)) },
                    popExitTransition = {
                        slideOutOfContainer(
                            towards = AnimatedContentTransitionScope.SlideDirection.End,
                            animationSpec = tween(animMs),
                            targetOffset = { it / DETAIL_SLIDE_DIVISOR }
                        ) + fadeOut(animationSpec = tween(animMs))
                    }
                ) {
                    val episodeViewModel: EpisodeDetailViewModel = hiltViewModel()
                    val episodeUiState by episodeViewModel.uiState.collectAsStateWithLifecycle()
                    val isPlaying by playerViewModel.isPlaying.collectAsStateWithLifecycle()
                    val currentMediaId by playerViewModel.currentMediaId.collectAsStateWithLifecycle()
                    val currentEpisodeId = (episodeUiState as? EpisodeDetailUiState.Success)
                        ?.episodeWithPodcast?.episode?.id

                    EpisodeDetailScreen(
                        uiState = episodeUiState,
                        isCurrentlyPlaying = isPlaying && currentEpisodeId != null && currentMediaId == currentEpisodeId,
                        onBack = { navController.popBackStack() },
                        onAddToQueue = { episode ->
                            episodeViewModel.addToQueue(episode)
                        },
                        onPlay = { episode ->
                            playerViewModel.playOrToggleEpisode(episode)
                        },
                        onChapterClick = { chapter ->
                            (episodeUiState as? EpisodeDetailUiState.Success)?.let { state ->
                                playerViewModel.seekToChapter(state.episodeWithPodcast.episode, chapter)
                            }
                        },
                        contentPadding = innerPadding
                    )
                }
            }
        }
    }
}
