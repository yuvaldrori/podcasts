package com.yuval.podcasts.ui.navigation

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Subscriptions
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Subscriptions
import androidx.compose.ui.graphics.vector.ImageVector
import com.yuval.podcasts.R
import kotlinx.serialization.Serializable

// Bottom Navigation items with M3 filled (selected) and outlined (unselected) icons
sealed class BottomNavItem(
    val route: Any,
    @get:StringRes val titleRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val tag: String
) {
    object Queue : BottomNavItem(
        route = QueueScreenRoute,
        titleRes = R.string.queue_title,
        selectedIcon = Icons.AutoMirrored.Filled.QueueMusic,
        unselectedIcon = Icons.AutoMirrored.Outlined.QueueMusic,
        tag = "queue"
    )
    object NewEpisodes : BottomNavItem(
        route = NewEpisodesScreenRoute,
        titleRes = R.string.new_episodes_title,
        selectedIcon = Icons.Filled.Notifications,
        unselectedIcon = Icons.Outlined.Notifications,
        tag = "new_episodes"
    )
    object Subscriptions : BottomNavItem(
        route = SubscriptionsScreenRoute,
        titleRes = R.string.episodes_title,
        selectedIcon = Icons.Filled.Subscriptions,
        unselectedIcon = Icons.Outlined.Subscriptions,
        tag = "subscriptions"
    )
    object Settings : BottomNavItem(
        route = SettingsScreenRoute,
        titleRes = R.string.settings_title,
        selectedIcon = Icons.Filled.Settings,
        unselectedIcon = Icons.Outlined.Settings,
        tag = "settings"
    )
}

val bottomNavItems = listOf(
    BottomNavItem.Queue,
    BottomNavItem.NewEpisodes,
    BottomNavItem.Subscriptions,
    BottomNavItem.Settings
)

// Type-Safe Compose Navigation Routes
@Serializable
object QueueScreenRoute

@Serializable
object NewEpisodesScreenRoute

@Serializable
object SubscriptionsScreenRoute

@Serializable
object SettingsScreenRoute

@Serializable
data class PodcastDetailScreenRoute(val feedUrl: String)

@Serializable
data class EpisodeDetailScreenRoute(val episodeId: String)
