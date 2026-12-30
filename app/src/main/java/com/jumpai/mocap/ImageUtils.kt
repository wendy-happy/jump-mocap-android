package com.jumpai.mocap

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.graphics.ImageFormat
import androidx.camera.core.ImageProxy
import java.io.ByteArrayOutputStream

/** CameraX YUV_420_888 -> upright (and optionally mirrored) Bitmap. */
object ImageUtils {

    fun toBitmap(image: ImageProxy, mirror: Boolean): Bitmap {
        val nv21 = yuv420ToNv21(image)
        val yuvImage = YuvImage(nv21, ImageFormat.NV21, image.width, image.height, null)
        val out = ByteArrayOutputStream()
        yuvImage.compressToJpeg(Rect(0, 0, image.width, image.height), 88, out)
        val raw = BitmapFactory.decodeByteArray(out.toByteArray(), 0, out.size())
        val matrix = Matrix()
        val rotation = image.imageInfo.rotationDegrees
        if (rotation != 0) matrix.postRotate(rotation.toFloat())
        if (mirror) matrix.postScale(-1f, 1f)
        val result = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
        if (result != raw) raw.recycle()
        return result
    }

    private fun yuv420ToNv21(image: ImageProxy): ByteArray {
        val w = image.width
        val h = image.height
        val ySize = w * h
        val nv21 = ByteArray(ySize + ySize / 2)
        val planes = image.planes
        require(planes.size >= 3) { "Expected YUV_420_888 planes" }

        val yBuffer = planes[0].buffer
        var pos = 0
        for (row in 0 until h) {
            yBuffer.position(row * planes[0].rowStride)
            yBuffer.get(nv21, pos, w)
            pos += w
        }

        // NV21 stores interleaved V,U after the Y plane.
        val uPlane = planes[1]
        val vPlane = planes[2]
        val uBuffer = uPlane.buffer
        val vBuffer = vPlane.buffer
        pos = ySize
        for (row in 0 until h / 2) {
            for (col in 0 until w / 2) {
                vBuffer.position(row * vPlane.rowStride + col * vPlane.pixelStride)
                nv21[pos++] = vBuffer.get()
                uBuffer.position(row * uPlane.rowStride + col * uPlane.pixelStride)
                nv21[pos++] = uBuffer.get()
            }
        }
        return nv21
    }
}
