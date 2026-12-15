from pathlib import Path
import unittest
from xml.etree import ElementTree

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "app/src/main"
SRC = MAIN / "java/com/kaiser/rivet"
UI = SRC / "ui"


class MainUiJiTTest(unittest.TestCase):
    def test_clear_working_folder_uses_new_unbound_chat_not_rebinding(self):
        projects = (UI / "workspace/ProjectsScreen.kt").read_text()
        self.assertIn('Text("Clear working folder")', projects)
        self.assertIn('viewModel.clearWorkingFolder(', projects)
        model = (SRC / 'chat/ChatViewModel.kt').read_text()
        clear = model.split('fun clearWorkingFolder(', 1)[1].split('\n    }', 1)[0]
        self.assertIn('changeSession(', clear)
        self.assertIn('store.create(workspaceId = null)', clear)
        self.assertNotIn('setWorkspace', clear)
        self.assertNotIn('release', clear)

    def test_staged_label_in_settings_not_updater(self):
        screen = (UI / "provider/SettingsScreen.kt").read_text()
        self.assertIn('R.string.test_build_id', screen)
        self.assertIn('UpdatesSection(versionName)', screen)
        label = ElementTree.parse(MAIN / 'res/values/build_id.xml').getroot().find("string")
        self.assertEqual(label.attrib, {'name': 'test_build_id', 'translatable': 'false'})
        self.assertIsNone(label.text)

    def test_system_prompt_save_and_apply_are_separate_and_in_order(self):
        prompt = (UI / 'provider/UserPromptSettings.kt').read_text()
        self.assertIn('val dirty =', prompt)
        self.assertIn('!dirty && canApply', prompt)
        self.assertLess(prompt.index('store.save(next)'), prompt.index('applyToChat(sessionId, confirmed)'))
        self.assertIn('R.string.user_prompt_custom', prompt)
        self.assertIn('R.string.user_prompt_current', prompt)

    def test_credentials_help_discloses_offline_limits(self):
        screen = (UI / 'provider/CredentialSettings.kt').read_text()
        self.assertIn('UtilityFold(R.drawable.ic_info, "How to use"', screen)
        self.assertIn('MockCredentialCard()', screen)
        self.assertIn('onPauseOrDispose { pending?.let { finish(it, false) }', screen)
        self.assertNotIn('TextField(', screen)

    def test_account_groups_start_folded(self):
        screen = (UI / "provider/SettingsScreen.kt").read_text()
        section = screen.split('fun ProviderDetail(', 1)[1].split('fun AppearanceDetail(', 1)[0]
        self.assertGreaterEqual(section.count('UtilityFold('), 3)
        self.assertIn('onOpenGitHub', section)
        self.assertIn('ProviderType.Local', section)

    def test_editor_groups_and_model_checkboxes(self):
        editor = (UI / 'provider/ProviderEditor.kt').read_text()
        self.assertIn('ChatModelChoices(', editor)
        self.assertIn('"Connection"', editor)
        self.assertIn('"Limits & inputs"', editor)
        self.assertIn('R.string.provider_reasoning_label', editor)
        self.assertIn('R.string.provider_save', editor)
        self.assertIn('R.string.provider_cancel', editor)

    def test_chat_selector_has_no_catalog_fetch_or_listing(self):
        picker = (UI / 'chat/ModelSheet.kt').read_text()
        self.assertNotIn('fetchModels', picker)
        self.assertNotIn('editorState.models', picker)
        self.assertIn('chatChoices(', picker)
        self.assertIn('SessionModelSelection(', picker)
        self.assertIn('onManageProviders()', picker)
