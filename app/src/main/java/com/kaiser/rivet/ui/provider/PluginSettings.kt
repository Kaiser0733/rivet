package com.kaiser.rivet.ui.provider

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.kaiser.rivet.R
import com.kaiser.rivet.plugin.PackChoice
import com.kaiser.rivet.plugin.PackDetails
import com.kaiser.rivet.plugin.PackRef
import com.kaiser.rivet.plugin.PackIndex
import com.kaiser.rivet.plugin.PackProblem
import com.kaiser.rivet.plugin.PackRead
import com.kaiser.rivet.plugin.PackReview
import com.kaiser.rivet.plugin.PackSource
import com.kaiser.rivet.plugin.PluginPackStore
import com.kaiser.rivet.plugin.PluginProject
import com.kaiser.rivet.plugin.PluginRegistry
import com.kaiser.rivet.plugin.checkPack
import com.kaiser.rivet.plugin.ProjectOverview
import com.kaiser.rivet.plugin.Projection
import com.kaiser.rivet.ui.RivetOutlinedButton
import com.kaiser.rivet.ui.UtilityLead
import com.kaiser.rivet.ui.UtilityRow
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private object LocalPackDocument : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

private val localSources = setOf(
    "com.android.externalstorage.documents",
    "com.android.providers.downloads.documents",
    "com.android.providers.media.documents",
)

private fun PluginPackStore.reviewDocument(context: Context, uri: Uri, checkCancelled: () -> Unit): PackReview {
    if (uri.scheme != "content" || uri.authority !in localSources) {
        throw PackProblem("Choose a file from device storage or Downloads.")
    }
    val resolver = context.contentResolver
    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }
    if (name == null || !name.endsWith(".rivetpack.json")) throw PackProblem("Choose a .rivetpack.json file.")
    checkCancelled()
    return resolver.openInputStream(uri)?.use { reviewLocal(it, checkCancelled) }
        ?: throw PackProblem("Couldn't open that file.")
}

private sealed interface PackPage {
    class Listing(val entries: List<PackIndex>, val enabled: Set<PackIndex>) : PackPage
    class Review(val review: PackReview) : PackPage
    class Preview(val details: PackDetails, val project: PluginProject?, val activation: PackRef?,
                  val result: String? = null) : PackPage {
        val enabled get() = activation != null
    }
    class Remove(val details: PackDetails) : PackPage
}

@Composable
internal fun PluginSettings(projectForChat: suspend () -> PluginProject? = { null }) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var page by remember { mutableStateOf<PackPage?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun load(action: suspend PluginPackStore.(() -> Unit) -> PackPage) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                page = withContext(Dispatchers.IO) {
                    val store = PluginPackStore(File(context.noBackupFilesDir, "plugin-packs-v1"))
                    store.action(currentCoroutineContext()::ensureActive)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (problem: PackProblem) {
                error = problem.message
            } catch (_: Exception) {
                error = "Couldn't open or save this pack."
            } finally {
                busy = false
            }
        }
    }

    suspend fun PluginPackStore.listing(): PackPage.Listing {
        val project = projectForChat()
        val entries = installed()
        val enabled = entries.filter { project != null && activation(it, project.stamp) != null }
        return PackPage.Listing(entries, enabled.toSet())
    }

    suspend fun PluginPackStore.details(entry: PackIndex): PackPage.Preview {
        val project = projectForChat()
        val ref = project?.let { selection ->
            activation(entry, selection.stamp)?.let { generation ->
                PackRef(entry.packId, entry.version, entry.digest, selection.stamp, generation)
            }
        }
        return PackPage.Preview(preview(entry), project, ref)
    }

    fun list() = load { listing() }

    LaunchedEffect(Unit) { list() }
    val picker = rememberLauncherForActivityResult(LocalPackDocument) { uri ->
        if (uri != null) load { check -> PackPage.Review(reviewDocument(context, uri, check)) }
    }

    key(page) {
        DetailScroll {
            val current = page
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            when {
                busy -> Text("Checking local packs…")
                current == null -> RivetOutlinedButton(onClick = ::list) { Text("Retry") }
                current is PackPage.Listing -> {
                    UtilityLead(R.drawable.ic_tools, "Local packs",
                        "Install local files, then allow reads for one project at a time.") {
                        RivetOutlinedButton(onClick = {
                            try {
                                picker.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                            } catch (_: ActivityNotFoundException) {
                                error = "No document picker available."
                            } catch (_: SecurityException) {
                                error = "Android blocked the document picker."
                            }
                        }) { Text("Import local file") }
                        RivetOutlinedButton(onClick = { load { PackPage.Review(reviewSample()) } }) {
                            Text("Review sample")
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    if (current.entries.isEmpty()) Text("No packs installed")
                    current.entries.forEach { entry ->
                        val status = if (entry in current.enabled) "Enabled here" else "Disabled"
                        UtilityRow(R.drawable.ic_tools, entry.label, "${entry.packId} · ${entry.version} · $status") {
                            load { details(entry) }
                        }
                    }
                }
                current is PackPage.Review -> {
                    val review = current.review
                    val old = review.previous
                    Text(if (old == null) "Review pack" else "Review replacement",
                        style = MaterialTheme.typography.titleLarge)
                    if (old != null) {
                        if (old.index.source != review.candidate.index.source ||
                            old.manifest.publisher != review.candidate.manifest.publisher) {
                            Text("Source or publisher changed. Treat this as a new pack.",
                                color = MaterialTheme.colorScheme.error)
                        }
                        SectionHeading("Installed")
                        PackInfo(old)
                        SectionHeading("Proposed")
                    }
                    PackInfo(review.candidate)
                    RivetOutlinedButton(onClick = {
                        load { check ->
                            install(review, check)
                            listing()
                        }
                    }) { Text(if (old == null) "Install disabled" else "Replace disabled") }
                    RivetOutlinedButton(onClick = ::list) { Text("Cancel") }
                }
                current is PackPage.Preview -> {
                    val project = current.project
                    val index = current.details.index
                    PackInfo(current.details, current.enabled)
                    if (project == null) {
                        Text("Open a project chat to enable this pack.")
                    } else {
                        Text("Project: ${project.name}")
                        if (current.enabled) {
                            Text("Type / in this chat to choose a plugin for one task.")
                            current.result?.let { result ->
                                Text("Project read complete · No model call")
                                SelectionContainer { Text(result) }
                            }
                            for (tool in current.details.manifest.tools) {
                                RivetOutlinedButton(onClick = {
                                    load {
                                        val pick = PackChoice(requireNotNull(current.activation), tool.id, tool = true)
                                        val result = PluginRegistry(this, project).read(pick)
                                        PackPage.Preview(current.details, project, current.activation, result)
                                    }
                                }) {
                                    Text(if (current.details.manifest.tools.size == 1) "Try on this project" else "Try ${tool.id}")
                                }
                            }
                        }
                        RivetOutlinedButton(onClick = {
                            load {
                                checkPack(project.current(), "Project changed. Open the pack again.")
                                checkPack(current.activation?.generation == activation(index, project.stamp),
                                    "Plugin changed. Open the pack again.")
                                if (current.enabled) disable(index, project.stamp) else enable(index, project.stamp)
                                details(index)
                            }
                        }) { Text(if (current.enabled) "Disable for this project" else "Enable for this project") }
                    }
                    RivetOutlinedButton(onClick = ::list) { Text("Done") }
                    RivetOutlinedButton(onClick = { page = PackPage.Remove(current.details) }) { Text("Remove") }
                }
                current is PackPage.Remove -> {
                    Text("Remove ${current.details.index.packId} from this device?")
                    RivetOutlinedButton(onClick = {
                        load { check ->
                            check()
                            remove(current.details.index)
                            listing()
                        }
                    }) { Text("Remove pack") }
                    RivetOutlinedButton(onClick = { load { details(current.details.index) } }) { Text("Cancel") }
                }
            }
        }
    }
}

@Composable
private fun PackInfo(details: PackDetails, enabled: Boolean = false) {
    val pack = details.manifest
    UtilityLead(R.drawable.ic_tools, pack.label, "${pack.packId} · ${pack.version}") {
        Text(if (details.index.source == PackSource.Local) "Local file" else "Bundled with Rivet")
        Text("Claimed publisher: ${pack.publisher} (not verified)")
        Text("SHA-256: ${details.index.digest}", style = MaterialTheme.typography.bodySmall)
        pack.description?.let { Text("Description: $it") }
        Text(if (enabled) "Enabled · Project reads only" else "Disabled · No project access", style = MaterialTheme.typography.titleSmall)
        if (pack.tools.isNotEmpty()) Text("Requested project reads")
        for (tool in pack.tools) {
            Text("${pack.packId} / ${tool.id}: ${tool.description}")
            for (step in tool.steps) {
                Text(when (step) {
                    is PackRead.TopLevel -> "Up to ${step.limit} top-level names"
                    is PackRead.Summary -> "Manifest summary: ${step.projection.id}"
                })
            }
        }
        if (pack.skills.isNotEmpty()) Text("Skills: " + pack.skills.joinToString { it.id })
        if (pack.resources.isNotEmpty()) Text("References: " + pack.resources.joinToString())
        if (!enabled && details.index.source == PackSource.Sample) {
            val example = ProjectOverview.preview(pack.tools.single(),
                listOf("app", "README.md", "build.gradle.kts"), setOf(Projection.Android))
            Text("Example only · Fictional project", style = MaterialTheme.typography.titleSmall)
            Text(example.names.joinToString() + "\nBuild: " + example.manifests.joinToString { it.id })
        }
    }
    Spacer(Modifier.height(12.dp))
}
