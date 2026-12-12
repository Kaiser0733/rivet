package com.kaiser.rivet.credential

internal enum class MockGitHubReply { Private, Public, Hidden, Interrupted }

internal enum class MockReceipt { NotSent, Confirmed, PublicOnly, NotConfirmed, Unknown }

// The terminal still shares Rivet's UID. No input, key store or transport belongs here.
internal class MockCredentialCard {
    val repository = "demo-owner/sample-project"
    val recipient = "api.github.com"

    class Review internal constructor(val reply: MockGitHubReply)

    private var pending: Review? = null
    var mockChecks = 0
        private set

    @Synchronized
    fun review(reply: MockGitHubReply): Review = Review(reply).also { pending = it }

    // A late tap must not resolve a newer review or overwrite its receipt.
    @Synchronized
    fun decide(review: Review, useOnce: Boolean): MockReceipt? {
        if (pending !== review) return null
        pending = null
        if (!useOnce) return MockReceipt.NotSent
        mockChecks++
        return when (review.reply) {
            MockGitHubReply.Private -> MockReceipt.Confirmed
            MockGitHubReply.Public -> MockReceipt.PublicOnly
            MockGitHubReply.Hidden -> MockReceipt.NotConfirmed
            MockGitHubReply.Interrupted -> MockReceipt.Unknown
        }
    }
}
