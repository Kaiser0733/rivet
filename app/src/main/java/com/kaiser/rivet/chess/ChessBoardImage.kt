package com.kaiser.rivet.chess

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import androidx.core.graphics.PathParser
import java.io.ByteArrayOutputStream

// Draw from the engine's canonical position. No view capture, chat, API name, clock, or account.
internal object ChessBoardImage {
    fun png(position: Position, last: Move? = null): ByteArray {
        val board = Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888)
        return try {
            val canvas = Canvas(board)
            val art = BoardArt()
            for (index in 0 until 64) {
                canvas.save()
                canvas.translate((index % 8) * 80f, (7 - index / 8) * 80f)
                art.square(canvas, 80f, 80f, index, position.squares[index],
                    art.color(index, position, last, null))
                canvas.restore()
            }
            ByteArrayOutputStream().use { out ->
                check(board.compress(Bitmap.CompressFormat.PNG, 100, out))
                out.toByteArray()
            }
        } finally {
            board.recycle()
        }
    }
}

// Both surfaces use the same pieces, orientation, colours and coordinates. Each renderer owns
// its mutable paint, so an off-main board snapshot never races a frame on the phone.
internal class BoardArt {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        typeface = Typeface.DEFAULT_BOLD
        textSize = 7.5f
    }

    fun color(index: Int, position: Position, last: Move?, selected: Int?): Int {
        val dark = (index / 8 + index % 8) % 2 == 0
        return when {
            index == selected -> 0xffffd571.toInt()
            position.check && position.squares[index] == (if (position.white) 'K' else 'k') -> 0xffef9480.toInt()
            index == last?.from || index == last?.to -> if (dark) 0xffb3c46b.toInt() else 0xfff6f3a1.toInt()
            dark -> OCEAN
            else -> LINEN
        }
    }

    fun square(canvas: Canvas, width: Float, height: Float, index: Int, piece: Char, color: Int,
               target: Boolean = false) {
        canvas.save()
        canvas.scale(width / 40f, height / 40f)
        paint.style = Paint.Style.FILL
        paint.color = color
        canvas.drawRect(0f, 0f, 40f, 40f, paint)
        val file = index % 8
        val rank = index / 8
        paint.color = if (color == OCEAN) LINEN else 0xff34536c.toInt()
        if (file == 0) canvas.drawText((rank + 1).toString(), 1.3f, 7.1f, paint)
        if (rank == 0) {
            val label = ('a' + file).toString()
            canvas.drawText(label, 38.8f - paint.measureText(label), 38.1f, paint)
        }
        if (target) {
            paint.color = 0x77203446
            if (piece == '.') canvas.drawCircle(20f, 20f, 5f, paint)
            else {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2.6f
                canvas.drawCircle(20f, 20f, 18f, paint)
            }
        }
        if (piece != '.') this.piece(canvas, piece)
        canvas.restore()
    }

    fun piece(canvas: Canvas, piece: Char) {
        val type = piece.lowercaseChar()
        val outline = silhouettes.getValue(type)
        paint.style = Paint.Style.FILL
        paint.color = if (piece.isUpperCase()) IVORY else 0xff293545.toInt()
        canvas.drawPath(outline, paint)
        paint.style = Paint.Style.STROKE
        paint.color = INK
        paint.strokeWidth = 1.55f
        canvas.drawPath(outline, paint)
        paint.color = if (piece.isUpperCase()) INK else 0xffb9c5cf.toInt()
        paint.strokeWidth = 1.35f
        canvas.drawPath(details.getValue(type), paint)
    }
}

private const val INK = 0xff172231.toInt()
private const val IVORY = 0xfffffcf4.toInt()
private const val OCEAN = 0xff507799.toInt()
private const val LINEN = 0xffe9ead6.toInt()

private fun shape(data: String): Path = checkNotNull(PathParser.createPathFromPathData(data))

private val silhouettes = mapOf(
    'p' to shape("M11 32 L12 28 Q17 26 17 19 C10 14 14 7 20 7 C26 7 30 14 23 19 Q23 26 28 28 L29 32 Z"),
    'r' to shape("M8 32 L8 28 L12 25 L13 16 L9 13 V6 H14 V10 H18 V6 H22 V10 H26 V6 H31 V13 " +
        "L27 16 L28 25 L32 28 V32 Z"),
    'n' to shape("M8 32 L9 28 C10 24 20 23 20 16 L11 21 L6 18 L13 9 L17 8 L17 4 L22 7 " +
        "C32 8 32 24 30 27 L32 32 Z"),
    'b' to shape("M8 32 L10 28 Q17 27 17 22 Q6 17 20 5 Q34 17 23 22 Q23 27 30 28 L32 32 Z"),
    'q' to shape("M8 32 L10 28 L13 26 L6 10 L15 16 L13 6 L20 14 L27 6 L25 16 L34 10 " +
        "L27 26 L30 28 L32 32 Z"),
    'k' to shape("M8 32 L10 27 L13 24 C6 16 7 9 18 14 L18 10 L15 10 V7 H18 V4 H22 V7 H25 " +
        "V10 H22 V14 C33 9 34 16 27 24 L30 27 L32 32 Z"),
)

private val details = mapOf(
    'p' to shape("M13 28 H27"),
    'r' to shape("M13 16 H27 M12 25 H28"),
    'n' to shape("M14 12 H17 M12 27 H29"),
    'b' to shape("M24 10 L19 16 M16 22 H24 M12 28 H28"),
    'q' to shape("M12 23 H28 M13 26 H27"),
    'k' to shape("M13 24 Q20 20 27 24 M11 27 H29 M20 14 V19"),
)
