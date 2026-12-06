package com.yuval.podcasts.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * A shared refresh progress indicator shown at the top of screens during pull-to-refresh.
 * Displays a determinate wavy bar when [refreshProgress] is available, or an indeterminate bar
 * when [isRefreshing] is true with no progress info.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RefreshProgressIndicator(
    isRefreshing: Boolean,
    refreshProgress: Pair<Int, Int>?
) {
    if (!isRefreshing) return

    val modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp, vertical = 6.dp)

    if (refreshProgress != null) {
        val (current, total) = refreshProgress
        LinearWavyProgressIndicator(
            progress = { if (total > 0) (current.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f },
            modifier = modifier
        )
    } else {
        LinearWavyProgressIndicator(
            modifier = modifier
        )
    }
}
