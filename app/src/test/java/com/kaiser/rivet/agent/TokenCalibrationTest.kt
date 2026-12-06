package com.kaiser.rivet.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TokenCalibrationTest {
    @Test fun reportedUsageMovesOnlyItsOwnInputClass() {
        val calibration = TokenCalibration()
            .observe(InputKind.Text, estimated = 100_000, reported = 120_000)
        assertEquals(1.05, calibration.factor(InputKind.Text), 0.0001)
        assertEquals(120_000 * 1.05, calibration.calibrate(120_000, InputKind.Text).toDouble(), 1.0)
        assertEquals(1.0, calibration.factor(InputKind.Image), 0.0)
    }

    @Test fun oneNoisyTurnCannotMoveTheEstimateOutsideTheSafeBand() {
        val high = TokenCalibration().observe(InputKind.Base64, estimated = 1_000, reported = 100_000)
        assertEquals(1.25, high.factor(InputKind.Base64), 0.0001)
        val low = TokenCalibration().observe(InputKind.Image, estimated = 100_000, reported = 1)
        assertEquals(0.875, low.factor(InputKind.Image), 0.0001)
        assertTrue(TokenCalibration().observe(InputKind.Text, 0, 10).factor() == 1.0)
    }
}
