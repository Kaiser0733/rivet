package com.kaiser.rivet.credential

import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MockCredentialCardTest {
    private val card = MockCredentialCard()

    @Test fun previewAndDenialNeverRunTheFixture() {
        assertEquals("demo-owner/sample-project", card.repository)
        assertEquals("api.github.com", card.recipient)
        val review = card.review(MockGitHubReply.Private)
        assertEquals(0, card.mockChecks)
        assertEquals(MockReceipt.NotSent, card.decide(review, false))
        assertNull(card.decide(review, true))
        assertEquals(0, card.mockChecks)
    }

    @Test fun anOldOrForeignReviewCannotFinishThisCheck() {
        val stale = card.review(MockGitHubReply.Private)
        val otherCard = MockCredentialCard().review(MockGitHubReply.Private)
        val current = card.review(MockGitHubReply.Private)
        assertNull(card.decide(stale, true))
        assertNull(card.decide(otherCard, true))
        assertNull(card.decide(stale, false))
        assertEquals(0, card.mockChecks)
        assertEquals(MockReceipt.Confirmed, card.decide(current, true))
        assertEquals(1, card.mockChecks)
    }

    @Test fun twoTapsCannotRunOneReviewTwice() {
        val review = card.review(MockGitHubReply.Private)
        val start = CountDownLatch(1)
        val taps = List(2) {
            val task = FutureTask<MockReceipt?> {
                start.await()
                card.decide(review, true)
            }
            thread { task.run() }
            task
        }
        start.countDown()
        assertEquals(listOf(MockReceipt.Confirmed), taps.mapNotNull { it.get() })
        assertEquals(1, card.mockChecks)
    }

    @Test fun losingTheReplyDoesNotRetryOrGrantTheNextCheck() {
        val review = card.review(MockGitHubReply.Interrupted)
        assertEquals(MockReceipt.Unknown, card.decide(review, true))
        assertNull(card.decide(review, true))
        assertNull(card.decide(review, false))
        assertEquals(1, card.mockChecks)
        val next = card.review(MockGitHubReply.Private)
        assertEquals(1, card.mockChecks)
        assertEquals(MockReceipt.Confirmed, card.decide(next, true))
        assertEquals(2, card.mockChecks)
    }

    @Test fun aPublicOrHiddenRepoDoesNotConfirmAccess() {
        val publicReview = card.review(MockGitHubReply.Public)
        assertEquals(MockReceipt.PublicOnly, card.decide(publicReview, true))
        val hidden = card.review(MockGitHubReply.Hidden)
        assertEquals(MockReceipt.NotConfirmed, card.decide(hidden, true))
        assertEquals(2, card.mockChecks)
    }
}
