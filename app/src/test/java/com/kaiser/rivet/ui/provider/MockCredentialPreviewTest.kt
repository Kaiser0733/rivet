package com.kaiser.rivet.ui.provider

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h640dp")
class MockCredentialPreviewTest {
    @get:Rule val compose = createComposeRule()

    @Test fun eachReplyRequiresReviewAndShowsOnlyADemoReceipt() {
        compose.setContent { CredentialSettings() }
        compose.onNodeWithText("GitHub · offline demo").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        for ((choice, receipt) in listOf(
            "Public repository" to "Public metadata is available. This does not prove credential access.",
            "Access denied or hidden" to "Access not confirmed.",
            "Connection lost" to "Check outcome unknown. No retry.",
        )) {
            compose.onNodeWithText(choice).performScrollTo().performClick()
            compose.onNodeWithText("Mock · ", substring = true).assertDoesNotExist()
            compose.onNodeWithText("Review mock check").performScrollTo().performClick()
            compose.onNodeWithText("Mock reply: $choice", substring = true).assertIsDisplayed()
            compose.onNodeWithText("Use once").performClick()
            compose.onNodeWithText("Mock · $receipt").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Use once").assertDoesNotExist()
        }
    }

    @Test fun pauseDismissesTheReviewWithoutApprovingIt() {
        val owner = object : LifecycleOwner { override val lifecycle = LifecycleRegistry(this) }
        compose.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) { CredentialSettings() }
        }
        compose.onNodeWithText("Review mock check").performScrollTo().performClick()
        compose.onNodeWithText("Use once").assertIsDisplayed()
        compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.STARTED }
        compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        compose.onNodeWithText("Use once").assertDoesNotExist()
        compose.onNodeWithText("Mock · Not sent.").performScrollTo().assertIsDisplayed()
    }

    @Test fun aRestoredScreenDoesNotRestoreTheReviewOrAnApproval() {
        val restore = StateRestorationTester(compose)
        restore.setContent { CredentialSettings() }
        compose.onNodeWithText("Review mock check").performScrollTo().performClick()
        compose.onNodeWithText("Use once").assertIsDisplayed()
        restore.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Use once").assertDoesNotExist()
        compose.onNodeWithText("Mock · ", substring = true).assertDoesNotExist()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
    }
}
