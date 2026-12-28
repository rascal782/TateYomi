package jp.muse.tateyomi

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.view.View
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

/**
 * Overlay that draws a snapshot of the reading box curling like a book
 * page: a diagonal fold line sweeps across, the lifted part shows the
 * paper back (the snapshot mirrored across the fold, faded and shaded),
 * and the destination page underneath — already jumped to in the
 * WebView — is revealed on the free-edge side with a soft shadow along
 * the fold.
 *
 * Japanese right-bound book: a forward turn (next page) grabs the left
 * free edge and sweeps it rightward over the right-hand spine; a
 * backward turn mirrors that. [mirror] selects the backward geometry.
 * The fold tilt follows the finger's Y position ([touchYRatio]): grab
 * near the bottom and the bottom of the fold leads, like the reference
 * photo of a page curl; grab near the top and the top leads.
 *
 * Rendered in a software layer; clip + matrix transforms are unreliable
 * on some hardware canvases. Paths/paints are reused across frames.
 */
class PageFlipView(context: Context) : View(context) {
    private var bitmap: Bitmap? = null
    private var mirror = false // true=前へ（鏡像）, false=次へ

    /** めくり進行度（0→1）。ドラッグ追従と自動アニメーション共通。 */
    var progress: Float = 0f

    /** 指（または仮想ドラッグ点）のY位置。ボックス内の割合（0=上端, 1=下端）。 */
    var touchYRatio: Float = 0.85f

    /** 折り目の傾きの強さ（設定値。1.0=従来通り、0=傾きなし）。 */
    var tiltScale: Float = 1f

    /** 影・陰影の濃さ（設定値。1.0=従来通り、0=影なし）。 */
    var shadowScale: Float = 1f

    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val shadePaint = Paint()
    private val tintPaint = Paint().apply { color = Color.rgb(246, 242, 233) }
    private val foldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val frontPath = Path()
    private val freePath = Path()
    private val reflectedPath = Path()
    private val reflectMatrix = Matrix()
    private val matrixValues = FloatArray(9)

    /** めくる対象のスナップショットと方向を設定し、開始状態にする。 */
    fun setFlip(bmp: Bitmap, mirror: Boolean) {
        bitmap = bmp
        this.mirror = mirror
        progress = 0f
        invalidate()
    }

    /** 終了時にスナップショットへの参照を外す（解放は呼び出し側）。 */
    fun clearFlip() {
        bitmap = null
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = bitmap ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val p = progress.coerceIn(0f, 1f)

        // Fold line position in canonical (forward) coordinates: the fold
        // starts at the left free edge and sweeps past the right spine.
        // The power curve keeps the lifted corner roughly under the
        // finger early in the drag and completes the turn at p=1.
        val fxMid = w * 1.05f * p.toDouble().pow(1.6).toFloat()
        // Diagonal tilt from the grab height; fades out at both ends so
        // the page starts and lands flat.
        val tilt = (touchYRatio.coerceIn(0f, 1f) - 0.5f) * 2f * 0.14f * w *
            sin(Math.PI * p).toFloat() * tiltScale.coerceIn(0f, 2f)
        // 影・陰影の濃さ（設定値で倍率。範囲外でも破綻しないようクランプ）
        fun shadeAlpha(base: Int): Int =
            (base * shadowScale.coerceIn(0f, 2f)).toInt().coerceIn(0, 255)
        val fxTop = fxMid - tilt
        val fxBot = fxMid + tilt

        // Map to actual coordinates (backward turns mirror horizontally).
        fun mx(x: Float) = if (mirror) w - x else x
        val ax = mx(fxTop); val ay = 0f
        val bx = mx(fxBot); val by = h
        val dx = bx - ax; val dy = by - ay
        val len = hypot(dx, dy)
        if (len <= 0f) return
        val ux = dx / len; val uy = dy / len
        // Extend the fold segment beyond the box so the clip polygons
        // cover the corners even when the fold is diagonal.
        val m = w * 0.4f + h * 0.2f
        val ax2 = ax - ux * m; val ay2 = ay - uy * m
        val bx2 = bx + ux * m; val by2 = by + uy * m
        val spineX = if (mirror) -m else w + m
        val freeX = if (mirror) w + m else -m

        frontPath.reset()
        frontPath.moveTo(ax2, ay2)
        frontPath.lineTo(bx2, by2)
        frontPath.lineTo(spineX, h + m)
        frontPath.lineTo(spineX, -m)
        frontPath.close()
        freePath.reset()
        freePath.moveTo(ax2, ay2)
        freePath.lineTo(bx2, by2)
        freePath.lineTo(freeX, h + m)
        freePath.lineTo(freeX, -m)
        freePath.close()

        val midX = (ax + bx) / 2f; val midY = (ay + by) / 2f
        // Unit normal pointing toward the free edge (revealed side) and
        // toward the spine (front / paper-back side).
        var nx = -uy; var ny = ux
        if ((freeX - midX) * nx < 0f) { nx = -nx; ny = -ny }

        // 1) Shadow cast on the revealed page along the fold.
        canvas.save()
        canvas.clipPath(freePath)
        val shadowW = w * 0.14f
        shadePaint.shader = LinearGradient(
            midX, midY, midX + nx * shadowW, midY + ny * shadowW,
            Color.argb(shadeAlpha(80), 0, 0, 0), Color.TRANSPARENT, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, shadePaint)
        canvas.restore()

        // 2) Remaining front of the page (spine side of the fold), with a
        //    slight darkening toward the fold for curvature.
        canvas.save()
        canvas.clipPath(frontPath)
        canvas.drawBitmap(bmp, 0f, 0f, bitmapPaint)
        val frontShadeW = w * 0.07f
        shadePaint.shader = LinearGradient(
            midX, midY, midX - nx * frontShadeW, midY - ny * frontShadeW,
            Color.argb(shadeAlpha(46), 0, 0, 0), Color.TRANSPARENT, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, shadePaint)
        canvas.restore()

        // 3) Paper back: the lifted part reflected across the fold line.
        //    Clip = reflected page rect ∩ spine-side half-plane, so only
        //    the truly lifted portion is drawn, over the front.
        if (p > 0.001f) {
            // Reflection across the fold line (through A, direction u):
            // M = [[2ux²-1, 2uxuy], [2uxuy, 2uy²-1]], t = A - M·A.
            val m00 = 2f * ux * ux - 1f; val m01 = 2f * ux * uy
            val m10 = 2f * ux * uy; val m11 = 2f * uy * uy - 1f
            val tx = ax - (m00 * ax + m01 * ay)
            val ty = ay - (m10 * ax + m11 * ay)
            matrixValues[0] = m00; matrixValues[1] = m01; matrixValues[2] = tx
            matrixValues[3] = m10; matrixValues[4] = m11; matrixValues[5] = ty
            matrixValues[6] = 0f; matrixValues[7] = 0f; matrixValues[8] = 1f
            reflectMatrix.setValues(matrixValues)
            fun rx(x: Float, y: Float) = m00 * x + m01 * y + tx
            fun ry(x: Float, y: Float) = m10 * x + m11 * y + ty
            reflectedPath.reset()
            reflectedPath.moveTo(rx(0f, 0f), ry(0f, 0f))
            reflectedPath.lineTo(rx(w, 0f), ry(w, 0f))
            reflectedPath.lineTo(rx(w, h), ry(w, h))
            reflectedPath.lineTo(rx(0f, h), ry(0f, h))
            reflectedPath.close()

            canvas.save()
            canvas.clipPath(reflectedPath)
            canvas.clipPath(frontPath) // 既存クリップとの交差になる
            canvas.save()
            canvas.concat(reflectMatrix)
            canvas.drawBitmap(bmp, 0f, 0f, bitmapPaint)
            canvas.restore()
            // Paper tint fades the mirrored text, then shading darkens
            // toward the fold.
            tintPaint.alpha = 118
            canvas.drawRect(0f, 0f, w, h, tintPaint)
            val backShadeW = w * 0.28f
            shadePaint.shader = LinearGradient(
                midX, midY, midX - nx * backShadeW, midY - ny * backShadeW,
                Color.argb(shadeAlpha(96), 0, 0, 0), Color.argb(shadeAlpha(14), 0, 0, 0),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, w, h, shadePaint)
            canvas.restore()
        }

        // 4) Fold edge line, strongest mid-turn.
        val foldAlpha = shadeAlpha((90f * sin(Math.PI * p)).toInt())
        if (foldAlpha > 0) {
            foldPaint.alpha = foldAlpha
            canvas.drawLine(ax, ay, bx, by, foldPaint)
        }
        shadePaint.shader = null
    }
}
