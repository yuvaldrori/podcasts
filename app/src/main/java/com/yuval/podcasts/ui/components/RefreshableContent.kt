package com.yuval.podcasts.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

/**
 * Shared pull-to-refresh wrapper displaying a pull indicator during the gesture
 * and [RefreshProgressIndicator] above screen content once syncing is active.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RefreshableContent(
    isRefreshing: Boolean,
    refreshProgress: Pair<Int, Int>?,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val pullToRefreshState = rememberPullToRefreshState()
    val showPullSpinner = isRefreshing && refreshProgress == null
    PullToRefreshBox(
        isRefreshing = showPullSpinner,
        onRefresh = { if (!isRefreshing) onRefresh() },
        state = pullToRefreshState,
        modifier = modifier.fillMaxSize(),
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = pullToRefreshState,
                isRefreshing = showPullSpinner,
                modifier = Modifier.align(Alignment.TopCenter)
            )
        }
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            RefreshProgressIndicator(
                isRefreshing = isRefreshing && refreshProgress != null,
                refreshProgress = refreshProgress
            )
            content()
        }
    }
}
