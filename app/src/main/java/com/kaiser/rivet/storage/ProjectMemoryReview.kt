package com.kaiser.rivet.storage

import kotlinx.serialization.Serializable

/** Native, local-only intent. Never interpreted as a chat instruction or an approval token. */
@Serializable
internal data class ProjectMemoryReview(
    val id: String,
    val project: String,
    val projectLabel: String,
    val grantTime: Long,
    val binding: String,
    val revision: String?,
    val fact: String,
    val status: MemoryReviewStatus = MemoryReviewStatus.Waiting,
    val reason: String? = null,
) {
    override fun toString() = "ProjectMemoryReview"
}

@Serializable
internal enum class MemoryReviewStatus { Waiting, Attempting, Failed }
