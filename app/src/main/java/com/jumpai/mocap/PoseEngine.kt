package com.jumpai.mocap

import android.content.Context
import android.graphics.Bitmap
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker.PoseLandmarkerOptions

data class Landmark(val x: Float, val y: Float, val z: Float, val visibility: Float)
data class PoseResult(val landmarks: List<Landmark>, val inferenceMs: Long)

/** On-device MediaPipe Pose Landmarker (Lite), fully offline, bundled in assets/. */
class PoseEngine(private val context: Context) {

    private var landmarker: PoseLandmarker? = null
    private var lastTimestamp = -1L

    val isReady: Boolean get() = landmarker != null

    fun initialize(onDone: (ok: Boolean, delegate: String, error: String?) -> Unit) {
        try {
            landmarker = build(Delegate.GPU)
            onDone(true, "GPU", null)
        } catch (e: Exception) {
            try {
                landmarker = build(Delegate.CPU)
                onDone(true, "CPU", null)
            } catch (e2: Exception) {
                onDone(false, "", e2.message ?: "模型初始化失败")
            }
        }
    }

    private fun build(delegate: Delegate): PoseLandmarker {
        val baseOptions = BaseOptions.builder()
            .setModelAssetPath("pose_landmarker_lite.task")
            .setDelegate(delegate)
            .build()
        val options = PoseLandmarkerOptions.builder()
            .setBaseOptions(baseOptions)
            .setRunningMode(RunningMode.VIDEO)
            .setNumPoses(1)
            .setMinPoseDetectionConfidence(0.5f)
            .setMinPosePresenceConfidence(0.5f)
            .setMinTrackingConfidence(0.5f)
            .build()
        return PoseLandmarker.createFromOptions(context, options)
    }

    fun detect(bitmap: Bitmap, timestampMs: Long): PoseResult? {
        val engine = landmarker ?: return null
        val ts = maxOf(lastTimestamp + 1L, timestampMs)
        lastTimestamp = ts
        val start = System.currentTimeMillis()
        val mpImage = BitmapImageBuilder(bitmap).build()
        val result = engine.detectForVideo(mpImage, ts)
        val cost = System.currentTimeMillis() - start
        val first = result.landmarks().firstOrNull() ?: return null
        val list = ArrayList<Landmark>(first.size)
        for (lm in first) {
            list.add(
                Landmark(
                    x = lm.x(),
                    y = lm.y(),
                    z = lm.z(),
                    visibility = lm.visibility().orElse(0f)
                )
            )
        }
        return PoseResult(list, cost)
    }

    fun close() {
        landmarker?.close()
        landmarker = null
    }
}
