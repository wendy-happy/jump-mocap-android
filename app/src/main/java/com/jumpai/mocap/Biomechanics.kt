package com.jumpai.mocap

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class SportMode(val label: String) {
    LONG_JUMP("立定跳远"),
    RUNNING("跑步"),
    ROPE_SKIP("跳绳")
}

enum class Phase(val label: String, val color: Int) {
    READY("待机 · 请站定", 0xFF37E6E0.toInt()),
    CROUCH("下蹲预摆", 0xFFFFC94A.toInt()),
    TAKEOFF("起跳 · 抓 0.28s", 0xFFB6FF3B.toInt()),
    FLIGHT("腾空", 0xFF7CC4FF.toInt()),
    LANDING("落地 · 报告已生成", 0xFFFF7A7A.toInt())
}

data class Angles(
    val hip: Float,        // 展髋角：躯干-大腿，越接近 180° 表示髋部打开越充分
    val knee: Float,       // 膝蹬伸角：大腿-小腿，180° 为完全伸直
    val ankle: Float,      // 踝蹬伸角：小腿-脚掌
    val trunkLean: Float,  // 躯干前倾角（相对竖直线）
    val armSwing: Float,   // 摆臂角：躯干-上臂
    val side: String       // 当前采用身体侧
) {
    companion object {
        // 体育教学参考值（非绝对标准，仅作动作对标）
        val STANDARD = Angles(170f, 175f, 165f, 18f, 155f, "标准")
    }
}

data class JointPoint(val x: Float, val y: Float, val visibility: Float)

data class PoseGeometry(
    val shoulder: JointPoint,
    val hip: JointPoint,
    val knee: JointPoint,
    val ankle: JointPoint,
    val foot: JointPoint,
    val elbow: JointPoint,
    val wrist: JointPoint,
    val otherShoulder: JointPoint,
    val otherHip: JointPoint,
    val otherKnee: JointPoint,
    val otherAnkle: JointPoint,
    val aspect: Float
)

data class RepReport(
    val takeoffAngles: Angles,
    val takeoffWindowMs: Long,
    val flightMs: Long,
    val score: Int,
    val estimatedGainCm: Int,
    val advices: List<String>,
    val createdAtMs: Long
)

object Biomechanics {

    /** landmark indices of MediaPipe Pose (33 points) */
    private const val L_SHOULDER = 11
    private const val R_SHOULDER = 12
    private const val L_ELBOW = 13
    private const val R_ELBOW = 14
    private const val L_WRIST = 15
    private const val R_WRIST = 16
    private const val L_HIP = 23
    private const val R_HIP = 24
    private const val L_KNEE = 25
    private const val R_KNEE = 26
    private const val L_ANKLE = 27
    private const val R_ANKLE = 28
    private const val L_FOOT = 31
    private const val R_FOOT = 32

    fun geometry(landmarks: List<Landmark>, aspect: Float): PoseGeometry? {
        if (landmarks.size < 33) return null
        fun pt(i: Int) = JointPoint(landmarks[i].x, landmarks[i].y, landmarks[i].visibility)
        val leftScore = listOf(L_SHOULDER, L_HIP, L_KNEE, L_ANKLE).sumOf { landmarks[it].visibility.toDouble() }
        val rightScore = listOf(R_SHOULDER, R_HIP, R_KNEE, R_ANKLE).sumOf { landmarks[it].visibility.toDouble() }
        val useLeft = leftScore >= rightScore
        val sIdx = if (useLeft) L_SHOULDER else R_SHOULDER
        val eIdx = if (useLeft) L_ELBOW else R_ELBOW
        val wIdx = if (useLeft) L_WRIST else R_WRIST
        val hIdx = if (useLeft) L_HIP else R_HIP
        val kIdx = if (useLeft) L_KNEE else R_KNEE
        val aIdx = if (useLeft) L_ANKLE else R_ANKLE
        val fIdx = if (useLeft) L_FOOT else R_FOOT
        return PoseGeometry(
            shoulder = pt(sIdx), hip = pt(hIdx), knee = pt(kIdx), ankle = pt(aIdx),
            foot = pt(fIdx), elbow = pt(eIdx), wrist = pt(wIdx),
            otherShoulder = pt(if (useLeft) R_SHOULDER else L_SHOULDER),
            otherHip = pt(if (useLeft) R_HIP else L_HIP),
            otherKnee = pt(if (useLeft) R_KNEE else L_KNEE),
            otherAnkle = pt(if (useLeft) R_ANKLE else L_ANKLE),
            aspect = aspect
        )
    }

    fun angles(g: PoseGeometry): Angles {
        // Scale x by real aspect ratio so geometric angles are not distorted
        fun p(j: JointPoint) = JointPoint(j.x * g.aspect, j.y, j.visibility)
        val s = p(g.shoulder)
        val h = p(g.hip)
        val k = p(g.knee)
        val a = p(g.ankle)
        val f = p(g.foot)
        val e = p(g.elbow)

        val hip = angle(s, h, k)
        val knee = angle(h, k, a)
        val ankle = angle(k, a, f)
        val trunkLean = angle(JointPoint(h.x, h.y - 1f, 1f), h, s)
        val armSwing = angle(h, s, e)
        val side = if (g.hip.x < 0.5f) "左侧" else "右侧"
        return Angles(hip, knee, ankle, trunkLean, armSwing, side)
    }

    private fun angle(a: JointPoint, b: JointPoint, c: JointPoint): Float {
        val v1x = a.x - b.x
        val v1y = a.y - b.y
        val v2x = c.x - b.x
        val v2y = c.y - b.y
        val denom = hypot(v1x, v1y) * hypot(v2x, v2y)
        if (denom < 1e-6f) return 0f
        val cos = ((v1x * v2x + v1y * v2y) / denom).coerceIn(-1f, 1f)
        return Math.toDegrees(acos(cos).toDouble()).toFloat()
    }

    fun evaluate(a: Angles, windowMs: Long, flightMs: Long): RepReport {
        val s = Angles.STANDARD
        val dHip = maxOf(0f, s.hip - a.hip)
        val dKnee = maxOf(0f, s.knee - a.knee)
        val dAnkle = maxOf(0f, s.ankle - a.ankle)
        val dTrunk = abs(a.trunkLean - s.trunkLean)
        val dArm = maxOf(0f, s.armSwing - a.armSwing)
        val penalty = dHip * 0.30f + dKnee * 0.30f + dAnkle * 0.15f + dTrunk * 0.15f + dArm * 0.10f
        val score = (100f - penalty * 1.6f).coerceIn(25f, 100f).roundToInt()
        val gain = (penalty * 0.45f).coerceIn(0f, 28f).roundToInt()

        val advices = ArrayList<String>()
        if (dHip > 8f) advices.add("展髋差 ${dHip.roundToInt()}°：起跳瞬间髋没打开，加强臀肌发力与充分伸髋练习")
        if (dKnee > 8f) advices.add("膝蹬伸差 ${dKnee.roundToInt()}°：膝盖未充分打直，蹬地力量有损失，练快速伸膝")
        if (dAnkle > 12f) advices.add("踝蹬伸差 ${dAnkle.roundToInt()}°：离地前脚踝没绷直，做提踵/蛙跳强化踝力量")
        if (dTrunk > 12f) advices.add("躯干前倾 ${a.trunkLean.roundToInt()}°（参考 ${s.trunkLean.roundToInt()}°）：调整重心与摆臂配合")
        if (dArm > 20f) advices.add("摆臂不足 ${dArm.roundToInt()}°：双臂快速上摆到耳侧可明显带高重心")
        if (windowMs in 1L..999L && windowMs > 380L) advices.add("起跳蹬伸用时 ${windowMs}ms 偏长：加快爆发蹬伸节奏（目标约 280ms）")
        if (flightMs in 1L..999L && flightMs < 220L) advices.add("腾空 ${flightMs}ms 偏短：提高起跳垂直速度，落地前再收腿")
        if (advices.isEmpty()) advices.add("三关节伸展充分、蹬伸节奏紧凑，保持这个动作定型！")

        return RepReport(
            takeoffAngles = a,
            takeoffWindowMs = windowMs,
            flightMs = flightMs,
            score = score,
            estimatedGainCm = gain,
            advices = advices,
            createdAtMs = System.currentTimeMillis()
        )
    }
}

/** Real-time phase detector for the standing long jump, with EMA smoothing. */
class JumpAnalyzer {

    @Volatile var phase: Phase = Phase.READY
        private set
    @Volatile var smoothed: Angles? = null
        private set
    @Volatile var lastReport: RepReport? = null
        private set
    @Volatile var takeoffWindowMs: Long = 0
        private set
    @Volatile var flightMs: Long = 0
        private set

    private var initialized = false
    private var baselineHipY = 0.5f
    private var baselineFootY = 0.9f
    private var prevHipY = 0.5f
    private var crouchStartMs = 0L
    private var crouchMinKnee = 180f
    private var takeoffStartMs = 0L
    private var takeoffPeakKnee = 0f
    private var takeoffPeakAngles: Angles? = null
    private var takeoffPeakHipY = 1f
    private var takeoffPeakTs = 0L
    private var flightStartMs = 0L
    private var flightApexHipY = 1f

    @Synchronized fun reset() {
        phase = Phase.READY
        smoothed = null
        takeoffWindowMs = 0
        flightMs = 0
        initialized = false
        crouchMinKnee = 180f
        takeoffPeakKnee = 0f
        takeoffPeakAngles = null
    }

    /** Manual freeze of the current instant as the takeoff key frame. */
    @Synchronized fun freezeCurrentAsTakeoff(): RepReport? {
        val a = smoothed ?: return null
        takeoffWindowMs = 280
        flightMs = 0
        phase = Phase.LANDING
        val report = Biomechanics.evaluate(a, takeoffWindowMs, 0)
        lastReport = report
        return report
    }

    @Synchronized fun update(angles: Angles, hipY: Float, footY: Float, nowMs: Long): Angles {
        if (!initialized) {
            smoothed = angles
            baselineHipY = hipY
            baselineFootY = footY
            prevHipY = hipY
            initialized = true
            return angles
        }
        val prev = smoothed!!
        val alpha = 0.4f
        val a = Angles(
            hip = prev.hip + (angles.hip - prev.hip) * alpha,
            knee = prev.knee + (angles.knee - prev.knee) * alpha,
            ankle = prev.ankle + (angles.ankle - prev.ankle) * alpha,
            trunkLean = prev.trunkLean + (angles.trunkLean - prev.trunkLean) * alpha,
            armSwing = prev.armSwing + (angles.armSwing - prev.armSwing) * alpha,
            side = angles.side
        )
        smoothed = a

        // Slowly adapt standing baseline while upright and idle
        if (phase == Phase.READY && a.knee > 155f) {
            baselineHipY = baselineHipY * 0.96f + hipY * 0.04f
            baselineFootY = baselineFootY * 0.96f + footY * 0.04f
        }

        when (phase) {
            Phase.READY -> {
                if (a.knee < 148f && hipY > baselineHipY + 0.012f) {
                    phase = Phase.CROUCH
                    crouchStartMs = nowMs
                    crouchMinKnee = a.knee
                }
            }
            Phase.CROUCH -> {
                crouchMinKnee = minOf(crouchMinKnee, a.knee)
                val extending = a.knee > crouchMinKnee + 16f && a.knee >= 148f
                val rising = hipY < prevHipY + 0.004f
                if (extending && rising) {
                    phase = Phase.TAKEOFF
                    takeoffStartMs = nowMs
                    takeoffPeakKnee = a.knee
                    takeoffPeakAngles = a
                    takeoffPeakHipY = hipY
                    takeoffPeakTs = nowMs
                } else if (nowMs - crouchStartMs > 5000L) {
                    phase = Phase.READY
                }
            }
            Phase.TAKEOFF -> {
                if (a.knee >= takeoffPeakKnee - 1.5f && a.knee >= 148f) {
                    takeoffPeakKnee = a.knee
                    takeoffPeakAngles = a
                    takeoffPeakHipY = hipY
                    takeoffPeakTs = nowMs
                }
                val risingFast = hipY < takeoffPeakHipY - 0.022f && a.knee < takeoffPeakKnee - 10f
                if (risingFast || nowMs - takeoffStartMs > 900L) {
                    takeoffWindowMs = (takeoffPeakTs - takeoffStartMs).coerceIn(80L, 900L)
                    phase = Phase.FLIGHT
                    flightStartMs = takeoffPeakTs
                    flightApexHipY = hipY
                }
            }
            Phase.FLIGHT -> {
                flightApexHipY = minOf(flightApexHipY, hipY)
                val landed = hipY > flightApexHipY + 0.04f &&
                    footY > baselineFootY - 0.04f && a.knee < 155f
                if (landed || nowMs - flightStartMs > 1600L) {
                    phase = Phase.LANDING
                    flightMs = (nowMs - flightStartMs).coerceIn(0L, 2000L)
                    val peak = takeoffPeakAngles ?: a
                    lastReport = Biomechanics.evaluate(peak, takeoffWindowMs, flightMs)
                }
            }
            Phase.LANDING -> {
                if (nowMs - flightStartMs > 2600L || (a.knee > 160f && nowMs - flightStartMs > 1200L)) {
                    phase = Phase.READY
                }
            }
        }
        prevHipY = hipY
        return a
    }
}

/** Simple cadence counter for running / rope skipping modes. */
class CadenceTracker {
    private val events = ArrayDeque<Long>()
    var cadence = 0
        private set
    var count = 0
        private set

    fun update(kneeAngle: Float, nowMs: Long) {
        if (kneeAngle < 118f) {
            if (events.isEmpty() || nowMs - events.last() > 180L) {
                events.addLast(nowMs)
                count++
            }
        }
        while (events.isNotEmpty() && nowMs - events.first() > 10_000L) events.removeFirst()
        if (events.size >= 2) {
            val span = (events.last() - events.first()).coerceAtLeast(1L)
            cadence = (((events.size - 1) * 60_000f) / span).roundToInt()
        }
    }

    fun reset() {
        events.clear()
        cadence = 0
        count = 0
    }
}

/** Visual helper: length of a segment in aspect-corrected normalized coordinates. */
fun segmentLength(a: JointPoint, b: JointPoint, aspect: Float): Float {
    val dx = (a.x - b.x) * aspect
    val dy = a.y - b.y
    return sqrt(dx * dx + dy * dy)
}
