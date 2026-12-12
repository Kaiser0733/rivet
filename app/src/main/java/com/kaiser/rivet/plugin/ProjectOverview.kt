package com.kaiser.rivet.plugin

// The preview and live registry share a fixed vocabulary. Neither receives arbitrary file contents.
internal class ProjectOverview private constructor(
    val names: List<String>,
    val manifests: List<Projection>,
) {
    companion object {
        private val known = setOf(
            "app", "src", "lib", "README.md", "build.gradle.kts", "settings.gradle.kts", "package.json",
        )

        fun preview(tool: PackTool, names: List<String>, available: Set<Projection>): ProjectOverview {
            val limit = tool.steps.filterIsInstance<PackRead.TopLevel>().maxOfOrNull { it.limit } ?: 0
            val selected = names.take(32).filter { it in known }.distinct().take(limit.coerceIn(0, 32))
            val manifests = tool.steps.filterIsInstance<PackRead.Summary>()
                .map { it.projection }.distinct().filter { it in available }
            return ProjectOverview(selected, manifests)
        }
    }
}
