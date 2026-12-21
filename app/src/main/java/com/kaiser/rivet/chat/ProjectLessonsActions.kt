package com.kaiser.rivet.chat

import com.kaiser.rivet.agent.AgentMessage
import com.kaiser.rivet.agent.DurableLessonEvent
import com.kaiser.rivet.agent.LessonProposal
import com.kaiser.rivet.agent.LessonStore
import com.kaiser.rivet.agent.ProjectLessons
import com.kaiser.rivet.agent.ProjectLessonsValidator
import com.kaiser.rivet.agent.LessonValidationResult
import com.kaiser.rivet.provider.AgentRequest
import com.kaiser.rivet.provider.AgentResponse
import com.kaiser.rivet.provider.ProviderClient
import com.kaiser.rivet.provider.ProviderConfig
import com.kaiser.rivet.provider.RequestPurpose
import kotlinx.coroutines.withTimeout

internal data class LessonsUiState(
    val workspaceId: String? = null,
    val enabled: Boolean = false,
    val store: LessonStore? = null,
    val loading: Boolean = true,
    val corrupt: Boolean = false,
    val busy: Boolean = false,
    val proposal: LessonProposal? = null,
    val message: String? = null,
    val error: String? = null,
)

internal object ProjectLessonsConsolidation {
    const val TIMEOUT_MS = 60_000L

    suspend fun run(
        config: ProviderConfig,
        client: ProviderClient,
        store: LessonStore,
        events: List<DurableLessonEvent>,
        now: Long,
        newId: () -> String,
        recordUsage: suspend (AgentRequest, AgentResponse) -> Unit,
    ): LessonValidationResult {
        val pack = ProjectLessons.buildEvidencePack(events)
        val request = AgentRequest(
            model = config.model,
            messages = listOf(AgentMessage.user(ProjectLessons.consolidationInput(pack, store))),
            system = ProjectLessons.CONSOLIDATION_SYSTEM_PROMPT,
            reasoning = config.reasoning,
            tools = emptyList(),
            purpose = RequestPurpose.Lessons,
        )
        val response = withTimeout(TIMEOUT_MS) { client.streamAgent(request) {} }
        recordUsage(request, response)
        return ProjectLessonsValidator.validate(response.text, pack, store, now, newId)
    }
}
