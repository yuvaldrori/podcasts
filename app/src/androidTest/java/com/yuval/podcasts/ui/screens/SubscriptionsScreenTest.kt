package com.yuval.podcasts.ui.screens

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.yuval.podcasts.R
import com.yuval.podcasts.data.db.entity.Podcast
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SubscriptionsScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun unsubscribeButton_requiresConfirmationDialogBeforeUnsubscribing() {
        val podcast = Podcast("https://example.com/feed", "Tech Podcast", "Weekly tech news", "", "")
        var unsubscribedFeedUrl: String? = null

        composeTestRule.setContent {
            MaterialTheme {
                SubscriptionsScreen(
                    podcasts = persistentListOf(podcast),
                    onPodcastClick = {},
                    onUnsubscribe = { unsubscribedFeedUrl = it }
                )
            }
        }

        // Open dialog and cancel
        composeTestRule.onNodeWithContentDescription(context.getString(R.string.unsubscribe)).performClick()
        composeTestRule.onNodeWithText(context.getString(R.string.unsubscribe_confirm_title, "Tech Podcast"))
            .assertIsDisplayed()
        composeTestRule.onNodeWithText(context.getString(R.string.cancel_btn)).performClick()
        composeTestRule.waitForIdle()
        assertNull(unsubscribedFeedUrl)

        // Open dialog and confirm
        composeTestRule.onNodeWithContentDescription(context.getString(R.string.unsubscribe)).performClick()
        composeTestRule.onNodeWithText(context.getString(R.string.unsubscribe)).performClick()
        composeTestRule.waitForIdle()
        assertEquals("https://example.com/feed", unsubscribedFeedUrl)
    }
}
