package com.jumpai.mocap

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

class OverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val lime = Color.parseColor("#B6FF3B")
    private val cyan = Color.parseColor("#37E6E0")
    private val dim = Color.parseColor("#6E8A9C")
    private val panel = Color.parseColor("#CC0B1018")
    private val amber = Color.parseColor("#FFC94A")

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val ghostPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = cyan
        style = Paint.Style.STROKE
        strokeWidth = 4f
        pathEffect = DashPathEffect(floatArrayOf(10f, 8f), 0f)
        alpha = 210
    }
    private val jointPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var state: RenderState? = null

    data class RenderState(
        val geometry: PoseGeometry?,
        val angles: Angles?,
        val phase: Phase,
        val mode: SportMode,
        val fps: Float,
        val inferenceMs: Long,
        val delegate: String,
        val takeoffWindowMs: Long,
        val flightMs: Long,
        val cadence: Int,
        val showGhost: Boolean,
        val imgW: Int,
        val imgH: Int,
        val mirrorX: Boolean,
        val report: RepReport?
    )

    fun render(s: RenderState) {
        state = s
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = state ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        if (s.imgW <= 0 || s.imgH <= 0) return

        // Same center-crop transform as PreviewView scaleType=FILL_CENTER
        val scale = max(w / s.imgW.toFloat(), h / s.imgH.toFloat())
        val ox = (w - s.imgW * scale) / 2f
        val oy = (h - s.imgH * scale) / 2f

        fun map(p: JointPoint): PointF {
            var x = p.x * s.imgW
            val y = p.y * s.imgH
            if (s.mirrorX) x = s.imgW - x
            return PointF(ox + x * scale, oy + y * scale)
        }

        val g = s.geometry
        if (g != null && s.angles != null) {
            drawGhost(canvas, g, ::map, s.showGhost)

            // Dim secondary side
            linePaint.color = dim
            linePaint.strokeWidth = 4f
            line(canvas, map(g.otherShoulder), map(g.otherHip))
            line(canvas, map(g.otherHip), map(g.otherKnee))
            line(canvas, map(g.otherKnee), map(g.otherAnkle))

            // Measured side skeleton (neon glow)
            linePaint.color = lime
            linePaint.strokeWidth = 11f
            linePaint.alpha = 55
            drawMainSkeleton(canvas, g, ::map)
            linePaint.strokeWidth = 5f
            linePaint.alpha = 255
            drawMainSkeleton(canvas, g, ::map)

            val joints = listOf(g.shoulder, g.hip, g.knee, g.ankle, g.foot, g.elbow)
            for (j in joints) {
                val p = map(j)
                jointPaint.color = Color.WHITE
                canvas.drawCircle(p.x, p.y, 6f, jointPaint)
                jointPaint.color = lime
                canvas.drawCircle(p.x, p.y, 3.5f, jointPaint)
            }

            val a = s.angles
            drawPill(canvas, map(g.hip).x + 14f, map(g.hip).y - 34f, "展髋 %.1f°".format(a.hip), lime)
            drawPill(canvas, map(g.knee).x + 14f, map(g.knee).y - 16f, "膝蹬伸 %.1f°".format(a.knee), amber)
            drawPill(canvas, map(g.ankle).x + 14f, map(g.ankle).y - 16f, "踝蹬伸 %.1f°".format(a.ankle), cyan)
        }

        drawHud(canvas, s, w, h)
    }

    private fun drawMainSkeleton(canvas: Canvas, g: PoseGeometry, map: (JointPoint) -> PointF) {
        line(canvas, map(g.shoulder), map(g.hip))
        line(canvas, map(g.hip), map(g.knee))
        line(canvas, map(g.knee), map(g.ankle))
        line(canvas, map(g.ankle), map(g.foot))
        line(canvas, map(g.shoulder), map(g.elbow))
        line(canvas, map(g.elbow), map(g.wrist))
    }

    private fun line(canvas: Canvas, a: PointF, b: PointF) {
        canvas.drawLine(a.x, a.y, b.x, b.y, linePaint)
    }

    /** Standard takeoff posture ghost, aligned at the measured hip using the athlete's limb lengths. */
    private fun drawGhost(
        canvas: Canvas,
        g: PoseGeometry,
        map: (JointPoint) -> PointF,
        enabled: Boolean
    ) {
        if (!enabled) return
        val aspect = g.aspect
        val ls = segmentLength(g.hip, g.shoulder, aspect)
        val lt = segmentLength(g.hip, g.knee, aspect)
        val lsh = segmentLength(g.knee, g.ankle, aspect)
        val la = segmentLength(g.shoulder, g.elbow, aspect)
        if (ls < 1e-4f || lt < 1e-4f) return

        // Canonical facing-right angles derived from standard teaching values
        val trunk = -90.0 + 18.0            // 18° forward trunk lean
        val thigh = trunk + 170.0           // hip extension 170°
        val shank = thigh - 5.0             // knee extension 175°
        val upperArm = (trunk + 180.0) - 155.0 // arm swing 155°

        fun at(angleDeg: Double, len: Float) =
            JointPoint(cos(Math.toRadians(angleDeg)).toFloat() * len, sin(Math.toRadians(angleDeg)).toFloat() * len, 1f)

        val s0 = at(trunk, ls)
        val k0 = at(thigh, lt)
        val a0 = JointPoint(k0.x + at(shank, lsh).x, k0.y + at(shank, lsh).y, 1f)
        val e0 = JointPoint(s0.x + at(upperArm, la).x, s0.y + at(upperArm, la).y, 1f)
        val w0 = JointPoint(e0.x + at(upperArm, la).x, e0.y + at(upperArm, la).y, 1f)

        val dir = if (g.shoulder.x >= g.hip.x) 1f else -1f
        fun shift(p: JointPoint) = JointPoint(g.hip.x + p.x * dir, g.hip.y + p.y, 1f)

        val pts = listOf(map(shift(s0)), map(g.hip), map(shift(k0)), map(shift(a0)), map(shift(e0)), map(shift(w0)))
        canvas.drawLine(pts[0].x, pts[0].y, pts[1].x, pts[1].y, ghostPaint)
        canvas.drawLine(pts[1].x, pts[1].y, pts[2].x, pts[2].y, ghostPaint)
        canvas.drawLine(pts[2].x, pts[2].y, pts[3].x, pts[3].y, ghostPaint)
        canvas.drawLine(pts[0].x, pts[0].y, pts[4].x, pts[4].y, ghostPaint)
        canvas.drawLine(pts[4].x, pts[4].y, pts[5].x, pts[5].y, ghostPaint)
        for (p in listOf(pts[0], pts[2], pts[3])) {
            jointPaint.color = cyan
            canvas.drawCircle(p.x, p.y, 5f, jointPaint)
        }
    }

    private fun drawPill(canvas: Canvas, x: Float, y: Float, text: String, accent: Int) {
        textPaint.textSize = 28f
        textPaint.color = Color.WHITE
        val tw = textPaint.measureText(text)
        val r = RectF(x, y, x + tw + 26f, y + 48f)
        pillPaint.color = panel
        canvas.drawRoundRect(r, 14f, 14f, pillPaint)
        linePaint.color = accent
        linePaint.strokeWidth = 2.5f
        linePaint.alpha = 230
        canvas.drawRoundRect(r, 14f, 14f, linePaint)
        linePaint.alpha = 255
        canvas.drawText(text, x + 13f, y + 33f, textPaint)
    }

    private fun drawHud(canvas: Canvas, s: RenderState, w: Float, h: Float) {
        // Top status strip
        pillPaint.color = Color.parseColor("#B30B1018")
        canvas.drawRoundRect(RectF(16f, 16f, w - 16f, 92f), 16f, 16f, pillPaint)

        textPaint.textSize = 24f
        textPaint.color = cyan
        canvas.drawText("%s · %.0f FPS · %dms · %s".format(s.mode.label, s.fps, s.inferenceMs, s.delegate), 30f, 46f, textPaint)

        textPaint.color = s.phase.color
        textPaint.textSize = 26f
        canvas.drawText(s.phase.label, 30f, 78f, textPaint)

        textPaint.textAlign = android.graphics.Paint.Align.RIGHT
        textPaint.color = lime
        textPaint.textSize = 22f
        canvas.drawText(if (s.showGhost) "实测 vs 标准叠影 ON" else "标准叠影 OFF", w - 30f, 46f, textPaint)
        textPaint.textAlign = android.graphics.Paint.Align.LEFT

        // Bottom metric chips
        val chips = ArrayList<Pair<String, Int>>()
        if (s.mode == SportMode.LONG_JUMP) {
            chips.add("蹬伸 %dms".format(if (s.takeoffWindowMs > 0) s.takeoffWindowMs else 280L) to lime)
            chips.add("腾空 %dms".format(s.flightMs) to cyan)
            s.report?.let { chips.add("评分 ${it.score} · 参考 +${it.estimatedGainCm}cm" to amber) }
        } else {
            chips.add("次数 ${s.cadence / 6}" to lime)
            chips.add("节奏 ${s.cadence}/min" to cyan)
        }
        var cx = 16f
        val cy = h - 96f
        for ((label, color) in chips) {
            textPaint.textSize = 24f
            val tw = textPaint.measureText(label)
            val r = RectF(cx, cy, cx + tw + 28f, cy + 52f)
            pillPaint.color = panel
            canvas.drawRoundRect(r, 14f, 14f, pillPaint)
            linePaint.color = color
            linePaint.strokeWidth = 2f
            canvas.drawRoundRect(r, 14f, 14f, linePaint)
            textPaint.color = Color.WHITE
            canvas.drawText(label, cx + 14f, cy + 35f, textPaint)
            cx += r.width() + 12f
        }
    }
}
