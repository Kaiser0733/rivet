package com.kaiser.rivet.ui.chess

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.kaiser.rivet.chess.ChessBoardImage
import com.kaiser.rivet.chess.Move
import com.kaiser.rivet.chess.Position
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ChessBoardPngTest {
    private fun pixels(position: Position): Bitmap {
        val bytes = ChessBoardImage.png(position)
        return checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
    }

    @Test fun imageMovesTheCorrectPawnWithWhiteAtTheBottom() {
        val start = Position()
        val initial = pixels(start)
        val advanced = pixels(start.play(Move(12, 28)))
        try {
            assertEquals(640, initial.width)
            assertEquals(640, advanced.height)
            val e2 = initial.getPixel(360, 520)
            val e4 = initial.getPixel(360, 360)
            assertNotEquals(e2, e4)
            assertEquals(e2, advanced.getPixel(360, 360))
            assertEquals(e4, advanced.getPixel(360, 520))
            assertEquals(initial.getPixel(360, 120), advanced.getPixel(360, 120))
            assertNotEquals(e2, advanced.getPixel(360, 120))
        } finally {
            initial.recycle()
            advanced.recycle()
        }
    }
}
