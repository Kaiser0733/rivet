from pathlib import Path
import unittest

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

    def test_only_the_preset_picker_can_change_prompts(self):
        self.assertFalse((UI / 'provider/UserPromptSettings.kt').exists())
        for source in (UI / 'provider/SettingsScreen.kt', UI / 'provider/ProviderSetup.kt',
                       UI / 'RivetApp.kt', SRC / 'chat/ChatViewModel.kt', SRC / 'storage/CodingSessions.kt'):
            with self.subTest(source=source.name):
                self.assertNotRegex(source.read_text(), r'UserPromptSettings|SettingsSection\.UserPrompt|'
                                    r'user_prompt_title|onOpenUserPrompt|applyUserPrompt\(|'
                                    r'setUserPrompt\(|UserPromptStore\(')
        self.assertNotIn('name="user_prompt_', (MAIN / 'res/values/strings.xml').read_text())

    def test_production_settings_has_no_mock_credential_surface(self):
        self.assertFalse((SRC / "credential/MockCredentialCard.kt").exists())
        self.assertFalse((UI / "provider/CredentialSettings.kt").exists())
        settings = (UI / "provider/SettingsScreen.kt").read_text()
        self.assertNotRegex(settings, r"(?i)offline demo|demo-owner|review mock check|onSelect\(SettingsSection\.Credentials\)")
        self.assertIn("SettingsSection.Providers -> ProviderDetail(", settings)
        self.assertIn("SettingsSection.GitHub -> GitHubDetail(", settings)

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
