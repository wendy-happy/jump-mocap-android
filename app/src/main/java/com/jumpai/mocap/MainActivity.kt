package com.jumpai.mocap

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.AspectRatio
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.max

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var overlayView: OverlayView
    private lateinit var statusText: TextView
    private lateinit var reportPanel: LinearLayout
    private lateinit var reportTitle: TextView
    private lateinit var reportMetrics: TextView
    private lateinit var reportAdvices: TextView

    private lateinit var engine: PoseEngine
    private lateinit var analysisExecutor: ExecutorService
    private val jumpAnalyzer = JumpAnalyzer()
    private val cadence = CadenceTracker()

    private var mode = SportMode.LONG_JUMP
    private var useFrontCamera = false
    private var showGhost = true
    private var running = true
    private var delegateName = "GPU"
    private var fps = 0f
    private var lastFrameTs = -1L
    private var lastReportStamp = 0L

    private val requestCamera = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCamera() else statusText.text = "需要授予摄像头权限才能实时分析"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        previewView = findViewById(R.id.previewView)
        overlayView = findViewById(R.id.overlayView)
        statusText = findViewById(R.id.statusText)
        reportPanel = findViewById(R.id.reportPanel)
        reportTitle = findViewById(R.id.reportTitle)
        reportMetrics = findViewById(R.id.reportMetrics)
        reportAdvices = findViewById(R.id.reportAdvices)

        engine = PoseEngine(this)
        analysisExecutor = Executors.newSingleThreadExecutor()

        val btnModeJump = findViewById<Button>(R.id.btnModeJump)
        val btnModeRun = findViewById<Button>(R.id.btnModeRun)
        val btnModeRope = findViewById<Button>(R.id.btnModeRope)
        val btnGhost = findViewById<Button>(R.id.btnGhost)
        val btnCamera = findViewById<Button>(R.id.btnCamera)
        val btnFreeze = findViewById<Button>(R.id.btnFreeze)
        val btnReset = findViewById<Button>(R.id.btnReset)
        val btnReport = findViewById<Button>(R.id.btnReport)
        val btnSave = findViewById<Button>(R.id.btnSave)
        val btnCloseReport = findViewById<Button>(R.id.btnCloseReport)

        fun selectMode(m: SportMode) {
            mode = m
            jumpAnalyzer.reset()
            cadence.reset()
            btnModeJump.setBackgroundColor(if (m == SportMode.LONG_JUMP) 0xFFB6FF3B.toInt() else 0xFF23323D.toInt())
            btnModeRun.setBackgroundColor(if (m == SportMode.RUNNING) 0xFFB6FF3B.toInt() else 0xFF23323D.toInt())
            btnModeRope.setBackgroundColor(if (m == SportMode.ROPE_SKIP) 0xFFB6FF3B.toInt() else 0xFF23323D.toInt())
            Toast.makeText(this, "已切换：${m.label}", Toast.LENGTH_SHORT).show()
        }
        btnModeJump.setOnClickListener { selectMode(SportMode.LONG_JUMP) }
        btnModeRun.setOnClickListener { selectMode(SportMode.RUNNING) }
        btnModeRope.setOnClickListener { selectMode(SportMode.ROPE_SKIP) }
        selectMode(SportMode.LONG_JUMP)

        btnGhost.setOnClickListener {
            showGhost = !showGhost
            btnGhost.text = if (showGhost) "叠影 ON" else "叠影 OFF"
        }
        btnCamera.setOnClickListener {
            useFrontCamera = !useFrontCamera
            previewView.rotationY = if (useFrontCamera) 180f else 0f
            startCamera()
        }
        btnFreeze.setOnClickListener {
            val r = jumpAnalyzer.freezeCurrentAsTakeoff()
            if (r != null) {
                showReport(r)
                Toast.makeText(this, "已定格当前起跳瞬间", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "请先站进画面，让 AI 捕捉到人体", Toast.LENGTH_SHORT).show()
            }
        }
        btnReset.setOnClickListener {
            jumpAnalyzer.reset()
            cadence.reset()
            reportPanel.visibility = android.view.View.GONE
            Toast.makeText(this, "已重置，准备下一次试跳", Toast.LENGTH_SHORT).show()
        }
        btnReport.setOnClickListener {
            val r = jumpAnalyzer.lastReport
            if (r != null) showReport(r)
            else Toast.makeText(this, "还没有完成一次起跳，先跳一次或点「定格起跳」", Toast.LENGTH_SHORT).show()
        }
        btnSave.setOnClickListener { saveReport() }
        btnCloseReport.setOnClickListener { reportPanel.visibility = android.view.View.GONE }

        engine.initialize { ok, delegate, err ->
            runOnUiThread {
                if (ok) {
                    delegateName = delegate
                    statusText.visibility = android.view.View.GONE
                    if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                        == PackageManager.PERMISSION_GRANTED
                    ) startCamera() else requestCamera.launch(Manifest.permission.CAMERA)
                } else {
                    statusText.text = "模型加载失败：$err"
                }
            }
        }
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                val preview = Preview.Builder()
                    .setTargetAspectRatio(AspectRatio.RATIO_4_3)
                    .build()
                    .also { it.setSurfaceProvider(previewView.surfaceProvider) }

                val analysis = ImageAnalysis.Builder()
                    .setTargetAspectRatio(AspectRatio.RATIO_4_3)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                    .build()

                analysis.setAnalyzer(analysisExecutor) { proxy -> processFrame(proxy) }

                val selector = if (useFrontCamera) CameraSelector.DEFAULT_FRONT_CAMERA
                else CameraSelector.DEFAULT_BACK_CAMERA
                provider.unbindAll()
                provider.bindToLifecycle(this, selector, preview, analysis)
                previewView.rotationY = if (useFrontCamera) 180f else 0f
            } catch (e: Exception) {
                runOnUiThread { statusText.visibility = android.view.View.VISIBLE; statusText.text = "相机启动失败：${e.message}" }
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun processFrame(proxy: androidx.camera.core.ImageProxy) {
        if (!running) {
            proxy.close()
            return
        }
        val bitmap = try {
            ImageUtils.toBitmap(proxy, useFrontCamera)
        } catch (e: Exception) {
            proxy.close()
            return
        }
        val w = bitmap.width
        val h = bitmap.height
        val tsMs = proxy.imageInfo.timestamp / 1_000_000L
        val pose = engine.detect(bitmap, tsMs)
        proxy.close()

        val dt = tsMs - lastFrameTs
        if (dt in 1..500) fps = fps * 0.85f + (1000f / dt) * 0.15f
        lastFrameTs = tsMs

        var geometry: PoseGeometry? = null
        var angles: Angles? = null
        if (pose != null) {
            geometry = Biomechanics.geometry(pose.landmarks, w.toFloat() / h.toFloat())
            if (geometry != null) {
                val raw = Biomechanics.angles(geometry)
                angles = if (mode == SportMode.LONG_JUMP) {
                    jumpAnalyzer.update(raw, geometry.hip.y, maxOf(geometry.ankle.y, geometry.foot.y), tsMs)
                } else {
                    cadence.update(raw.knee, tsMs)
                    raw
                }
                jumpAnalyzer.lastReport?.let { rep ->
                    if (rep.createdAtMs != lastReportStamp) {
                        lastReportStamp = rep.createdAtMs
                        runOnUiThread {
                            showReport(rep)
                            Toast.makeText(this, "起跳分析完成 · 评分 ${rep.score}", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }

        val report = jumpAnalyzer.lastReport
        val shot = OverlayView.RenderState(
            geometry = geometry,
            angles = angles,
            phase = jumpAnalyzer.phase,
            mode = mode,
            fps = fps,
            inferenceMs = pose?.inferenceMs ?: 0L,
            delegate = delegateName,
            takeoffWindowMs = jumpAnalyzer.takeoffWindowMs,
            flightMs = jumpAnalyzer.flightMs,
            cadence = cadence.cadence,
            showGhost = showGhost,
            imgW = w,
            imgH = h,
            mirrorX = false,
            report = report
        )
        runOnUiThread { overlayView.render(shot) }
    }

    private fun showReport(r: RepReport) {
        reportTitle.text = "起跳瞬间分析报告 · 评分 ${r.score}"
        val a = r.takeoffAngles
        reportMetrics.text = "展髋 %.1f° (标准 170°) · 膝蹬伸 %.1f° (175°) · 踝 %.1f° (165°)\n蹬伸 ${r.takeoffWindowMs}ms · 腾空 ${r.flightMs}ms · 参考增益 +${r.estimatedGainCm}cm"
            .format(a.hip, a.knee, a.ankle)
        reportAdvices.text = r.advices.joinToString("\n\n") { "• $it" }
        reportPanel.visibility = android.view.View.VISIBLE
    }

    private fun saveReport() {
        val r = jumpAnalyzer.lastReport ?: return
        val dir = File(filesDir, "reports")
        dir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.CHINA).format(Date(r.createdAtMs))
        val a = r.takeoffAngles
        val text = buildString {
            append("立定跳远 AI 动捕报告 $stamp\n")
            append("评分：${r.score}\n")
            append("展髋：%.1f°（参考 170°）\n".format(a.hip))
            append("膝蹬伸：%.1f°（参考 175°）\n".format(a.knee))
            append("踝蹬伸：%.1f°（参考 165°）\n".format(a.ankle))
            append("躯干前倾：%.1f°（参考 18°）\n".format(a.trunkLean))
            append("摆臂角：%.1f°（参考 155°）\n".format(a.armSwing))
            append("蹬伸用时：${r.takeoffWindowMs}ms，腾空：${r.flightMs}ms\n")
            append("角度对标参考增益：+${r.estimatedGainCm}cm（非精确测距）\n\n改进建议：\n")
            r.advices.forEach { append("- $it\n") }
        }
        val file = File(dir, "jump_$stamp.txt")
        file.writeText(text)
        Toast.makeText(this, "已保存：${file.absolutePath}", Toast.LENGTH_LONG).show()
    }

    override fun onDestroy() {
        running = false
        analysisExecutor.shutdownNow()
        engine.close()
        super.onDestroy()
    }
}
