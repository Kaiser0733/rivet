from pathlib import Path
import unittest


UI = Path(__file__).resolve().parents[1] / "app/src/main/java/com/kaiser/rivet/ui"


class RedesignNavigationTest(unittest.TestCase):
    def test_home_header_and_composer_are_the_only_main_entry_points(self):
        chat = (UI / "chat/ChatScreen.kt").read_text()
        header = chat.split("private fun ChatHeader(", 1)[1].split("\n@Composable", 1)[0]
        self.assertEqual(header.count("IconButton("), 2)
        for action in ("onOpenSidebar", "onNewChat"):
            self.assertEqual(header.count("onClick = " + action), 1)
        self.assertNotIn("onOpenTools", chat)
        self.assertNotIn("AlarmControl", chat)
        self.assertNotIn("alarm", header)
        app = (UI / "RivetApp.kt").read_text()
        self.assertIn("onOpenTools = { closeSidebarThen(openTools) }", app)
        self.assertNotIn("clickable", header)
        self.assertIn("WorkingFolder(folderName, folderPath, onOpenProjects, compact = compactControls)", chat)
        self.assertIn("selector?.invoke()", chat)
        self.assertNotIn("StatusFooter(", chat)
        self.assertNotIn("HistoryPane(", chat)

    def test_sidebar_hosts_project_tools_browser_models_chats_and_settings(self):
        app = (UI / "RivetApp.kt").read_text()
        sidebar = (UI / "history/HistoryScreen.kt").read_text()
        for action in ("onOpenProjects", "onOpenTools", "onOpenBrowser", "onOpenModels", "onOpenSettings"):
            self.assertIn(action + " =", app.split("RivetSidebar(", 1)[1])
            self.assertIn(action, sidebar.split("fun RivetSidebar(", 1)[1])
        self.assertIn('Triple("Chess", R.drawable.ic_chess, onOpenChess)', sidebar)
        self.assertLess(sidebar.index('Triple("Browser"'), sidebar.index('Triple("Chess"'))
        self.assertIn('onOpenChess = { closeSidebarThen(openChess) }', app)
        self.assertIn("session.title.contains(search.trim(), ignoreCase = true)", sidebar)
        self.assertIn("relativeRecency(session.updatedAt)", sidebar)
        self.assertIn('Text("New chat")', sidebar)

    def test_settings_is_a_full_screen_with_grouped_rows(self):
        app = (UI / "RivetApp.kt").read_text()
        settings = (UI / "provider/SettingsScreen.kt").read_text()
        self.assertNotIn("settingsSheetState", app)
        self.assertIn("RivetDestination.Settings ->", app)
        for name in ("Account & providers", "Phone access", "Skills", "Memory & compaction",
                     "Subagents", "Appearance", "Send feedback", "About"):
            self.assertIn(f'"{name}"', settings)
        self.assertIn("SettingsGroup {", settings)
        self.assertNotIn("ModalBottomSheet(", settings)

    def test_composer_slash_panel_lists_commands_and_uses_existing_actions(self):
        chat = (UI / "chat/ChatScreen.kt").read_text()
        app = (UI / "RivetApp.kt").read_text()
        panel = (UI / "chat/SlashMenu.kt").read_text()
        self.assertIn('SlashAction.Goal -> "/goal "', chat)
        self.assertIn('onSend("/${it.token}")', chat)
        model = (UI.parent / "chat/ChatViewModel.kt").read_text()
        self.assertIn("BuiltInSlash.Feedback -> onFeedback()", model)
        self.assertEqual(panel.count("SlashAction.Chess"), 1)
        slash = (UI / "chat/SkillCommandSheet.kt").read_text()
        self.assertIn("SlashAction.Chess -> R.drawable.ic_chess", slash)
        self.assertIn("BuiltInSlash.Chess -> onOpenChess()", model)
        self.assertEqual(app.count("onOpenChess = openChess"), 1)
        self.assertIn("BuiltInSlash.Yolo -> toggleAutonomy(AutonomyMode.Yolo, onAutonomyChange)", model)
        self.assertIn("BuiltInSlash.BasicYolo -> toggleAutonomy(AutonomyMode.BasicYolo, onAutonomyChange)", model)
        self.assertIn("onAutonomyChange = requestAutonomy", app)
        self.assertIn('group = "Skills"', panel)
        self.assertIn("skill.description", panel)

    def test_folder_controls_open_projects_and_starters_sit_above_home_composer(self):
        app = (UI / "RivetApp.kt").read_text()
        self.assertIn("RivetDestination.Projects ->", app)
        self.assertGreaterEqual(app.count("onOpenProjects ="), 2)
        projects = (UI / "workspace/ProjectsScreen.kt").read_text()
        for phrase in ("Open another folder", "Recent folders"):
            self.assertIn(f'"{phrase}"', projects)
        self.assertIn("Intent.ACTION_OPEN_DOCUMENT_TREE", projects)
        self.assertIn("onOpenProjects = openChatProjects", app)
        self.assertIn("projectPickerChat = chatViewModel.uiState.value.currentSessionId", app)
        self.assertIn("draftSessionId = projectPickerChat", app)
        self.assertIn("viewModel.selectProject(uri, flags, draftSessionId)", projects)
        self.assertNotIn("installStarter(", projects)
        chat = (UI / "chat/ChatScreen.kt").read_text()
        self.assertIn("if (emptyConversation) HomeStarters", chat)
        self.assertLess(chat.index("if (emptyConversation) HomeStarters"), chat.index("InputBar(streaming"))
        starters = (UI / "starter/StarterGallery.kt").read_text()
        self.assertIn("picker.launch(projectFolderPickerIntent())", starters)
        self.assertIn("viewModel.installStarter(uri, result.data?.flags ?: 0, starter)", starters)
        for starter_id in ("voxel-world", "open-city", "my-ai", "idea-lab"):
            self.assertIn(f'"{starter_id}" to R.drawable.ic_starter_', starters)

    def test_tools_is_a_running_first_full_screen_and_terminal_returns_to_chat(self):
        app = (UI / "RivetApp.kt").read_text()
        self.assertNotIn("RightSlidePanel(", app)
        self.assertIn("RivetDestination.Tools ->", app)
        self.assertIn("RivetDestination.Terminal ->", app)
        self.assertIn("onClose = { destination = RivetDestination.Chat }", app)
        self.assertIn("destination == RivetDestination.Terminal -> destination = RivetDestination.Chat", app)
        tools = (UI / "processes/ProcessesScreen.kt").read_text()
        pinned = tools.split("val actions: LazyListScope", 1)[0]
        self.assertNotIn("onOpenChess", tools)
        self.assertIn('RivetPageHeader("Tools", onBack)', pinned)
        self.assertIn("val (running, finished) = processItems.partition", tools)
        self.assertIn('UtilityFold(R.drawable.ic_history, "Finished processes")', tools)
        self.assertIn("mutableStateOf(false)", tools.split("private fun ProcessRow(", 1)[1])
        header = tools.split("commandFirstLine(command)", 1)[1].split("DisclosureBody(expanded)", 1)[0]
        self.assertIn("maxLines = 1", header)
        self.assertIn("TextOverflow.Ellipsis", header)

    def test_browser_keeps_tab_actions_and_shows_the_toolbar_for_loaded_pages(self):
        browser = (UI / "browser/BrowserScreen.kt").read_text()
        self.assertIn("onNewTab = session::newWindow", browser)
        self.assertIn("onClose(window.id)", browser)
        self.assertIn("window.favicon", browser)
        self.assertIn("if (!newTab) BrowserToolbar(", browser)
        toolbar = browser.split("private fun BrowserToolbar(", 1)[1].split("\n}\n", 1)[0]
        for control in ('onClick = onBack', 'onClick = onForward', 'onClick = onReload',
                        '"Page back"', '"Page forward"', '"Reload page"', '"Browser menu"',
                        '"Share link"', '"Close tab"', '"Page options"'):
            self.assertIn(control, toolbar)
        start = browser.split("private fun BrowserStartPage(", 1)[1].split("\n}\n", 1)[0]
        self.assertIn("addressField(Modifier.fillMaxWidth())", start)
        self.assertNotIn("BrowserWindowCard(", browser)
        self.assertNotIn("AlertDialog(", browser)

    def test_models_opens_as_a_page_and_model_links_use_an_in_page_form(self):
        app = (UI / "RivetApp.kt").read_text()
        self.assertNotIn("modelsSheetState", app)
        self.assertIn("RivetDestination.Models ->", app)
        models = (UI / "local/ModelsScreen.kt").read_text()
        self.assertIn('RivetPageHeader("Add a GGUF"', models)
        self.assertIn("viewModel.addByo(byoUrl)", models)

    def test_skill_install_uses_the_same_full_page_for_settings_and_shared_zips(self):
        app = (UI / "RivetApp.kt").read_text()
        self.assertIn("RivetDestination.SkillInstall ->", app)
        self.assertIn("initialZip = installZip", app)
        self.assertGreaterEqual(app.count("destination = RivetDestination.SkillInstall"), 2)
        install = (UI / "provider/SkillInstallDialog.kt").read_text()
        self.assertNotIn("Dialog(onDismissRequest", install)
        self.assertIn("RivetPageHeader(titleFor(step), onDismiss)", install)

    def test_deliverables_and_changed_files_open_the_workspace_preview(self):
        chat = (UI / "chat/ChatScreen.kt").read_text()
        preview = (UI / "chat/FilePreview.kt").read_text()
        model = (UI.parent / "chat/ChatViewModel.kt").read_text()
        self.assertIn("previewProjectFile", model)
        self.assertIn("WorkspaceFilePreview.read", model)
        self.assertIn("onOpenPreview = preview::open", chat)
        self.assertIn("presentedFilesForTurns", chat)
        self.assertIn("detectHorizontalDragGestures", preview)
        self.assertIn("Moved or deleted", preview)

    def test_turns_no_longer_offer_media_export_and_inbox_sharing_stays_available(self):
        chat = (UI / "chat/ChatScreen.kt").read_text()
        settings = (UI / "provider/SettingsScreen.kt").read_text()
        self.assertNotIn("Export ", chat)
        self.assertNotIn("watermark", settings.lower())
        paths = (UI.parents[4] / "res/xml/shared_file_paths.xml").read_text()
        import xml.etree.ElementTree as ET
        self.assertEqual([path.attrib["name"] for path in ET.fromstring(paths)], ["inbox"])

    def test_effort_animation_lives_in_the_reasoning_pane_and_uses_its_existing_apply(self):
        model = (UI / "chat/ModelSheet.kt").read_text()
        pane = model.split("PickerPane.Effort ->", 1)[1].split("private fun PaneHeader", 1)[0]
        self.assertIn("providersViewModel.setChatReasoning(current, level)", pane)
        vm = (UI / "provider/ProvidersViewModel.kt").read_text().split("fun setChatReasoning(", 1)[1]
        self.assertIn("it.copy(reasoning = level)", vm.split("fun setActive(", 1)[0])
        self.assertIn("ReasoningSignal(", pane)
        self.assertNotIn("ReasoningSignal(", (UI / "chat/ChatScreen.kt").read_text())
        self.assertIn("motionDisabled()", model)

    def test_secondary_forms_use_pages_and_message_actions_stay_in_the_transcript(self):
        settings = (UI / "provider/SettingsScreen.kt").read_text()
        for page in ("GitHubConnect", "EditMemory"):
            self.assertIn(f"SettingsSection.{page} ->", settings)
        subagents = (UI / "provider/SubagentsSettings.kt").read_text()
        self.assertNotIn("DropdownMenu(", subagents)
        message = (UI / "chat/ChatScreen.kt").read_text().split("internal fun MessageRow(", 1)[1]
        self.assertNotIn("DropdownMenu(", message)
        self.assertNotIn('Text("Copy message")', message)
        self.assertIn("SelectionContainer {", (UI / "chat/ChatScreen.kt").read_text())

    def test_search_focuses_the_field_when_the_drawer_is_open(self):
        sidebar = (UI / "history/HistoryScreen.kt").read_text()
        self.assertIn("LaunchedEffect(searching, drawerOpen)", sidebar)
        self.assertIn("searchFocus.requestFocus()", sidebar)
        self.assertIn(".focusRequester(searchFocus)", sidebar)

    def test_background_browser_renderer_stays_behind_an_opaque_page(self):
        app = (UI / "RivetApp.kt").read_text()
        host = app.split("RivetBackdrop {", 1)[1]
        self.assertLess(host.index("background(MaterialTheme.colorScheme.background)"),
                        host.index("pageEntry(progress, offset)"))
        self.assertIn("browserState.rendererVisible && !browserState.teardownRequested", host)

    def test_project_picker_waits_for_the_view_model_binding_result(self):
        projects = (UI / "workspace/ProjectsScreen.kt").read_text()
        self.assertIn("viewModel.uiState.first { !it.projectLoading }", projects)
        self.assertIn("result.projectError == null && result.starterError == null", projects)
