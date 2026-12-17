package com.kaiser.rivet.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionRunAlarmRecoveryJiTTest {
    @Test fun alarmRecoverySurvivesBothSessionProjectionsUntilCleared() {
        val run = SessionRun()
        val marker = AlarmRecovery("wake", 42, true)
        run.update { it.copy(errorAction = ChatErrorAction.ResumeAlarm, alarmRecovery = marker) }
        assertEquals(marker, run.value.alarmRecovery)
        assertEquals(marker, run.visibleValue.alarmRecovery)
        run.update { it.copy(notice = "unrelated update") }
        assertEquals(marker, run.visibleValue.alarmRecovery)
        run.update { it.copy(alarmRecovery = null) }
        assertNull(run.visibleValue.alarmRecovery)
    }
}
