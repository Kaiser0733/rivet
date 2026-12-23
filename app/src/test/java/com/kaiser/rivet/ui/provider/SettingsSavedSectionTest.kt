package com.kaiser.rivet.ui.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SettingsSavedSectionTest {
    @Test fun removedSettingsPagesRestoreToTheRootInsteadOfCrashing() {
        assertNull(settingsSectionForSavedName("Memory"))
        assertNull(settingsSectionForSavedName("Lessons"))
        assertNull(settingsSectionForSavedName("EditMemory"))
        assertNull(settingsSectionForSavedName("ProjectLessons"))
        assertNull(settingsSectionForSavedName("unknown"))
        assertEquals(SettingsSection.Compaction, settingsSectionForSavedName("Compaction"))
        assertEquals(SettingsSection.Providers, settingsSectionForSavedName("Providers"))
    }
}
