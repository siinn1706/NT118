package vn.uit.healthos.feature.ppg

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import kotlin.math.sqrt

/**
 * Extracts mean luminance (Y), chroma (U, V), spatial uniformity, and reconstructed Red channel
 * in the center 50% ROI of each YUV_420_888 frame and emits a [PpgSample].
 */
class PpgAnalyzer(
    private val onSample: (PpgSample) -> Unit,
) : ImageAnalysis.Analyzer {

    override fun analyze(image: ImageProxy) {
        try {
            if (image.planes.size < 3) return
            val yPlane = image.planes[0]
            val uPlane = image.planes[1]
            val vPlane = image.planes[2]

            val yBuffer = yPlane.buffer
            val uBuffer = uPlane.buffer
            val vBuffer = vPlane.buffer

            val yRowStride = yPlane.rowStride
            val yPixelStride = yPlane.pixelStride
            val uRowStride = uPlane.rowStride
            val uPixelStride = uPlane.pixelStride
            val vRowStride = vPlane.rowStride
            val vPixelStride = vPlane.pixelStride

            val chromaWidth = image.width / 2
            val chromaHeight = image.height / 2
            if (chromaWidth <= 4 || chromaHeight <= 4) return

            val xStart = chromaWidth / 4
            val xEnd = (chromaWidth * 3) / 4
            val yStart = chromaHeight / 4
            val yEnd = (chromaHeight * 3) / 4

            val yCap = yBuffer.capacity()
            val uCap = uBuffer.capacity()
            val vCap = vBuffer.capacity()

            var sumY = 0.0
            var sumU = 0.0
            var sumV = 0.0
            var sumSqV = 0.0
            var count = 0

            var cy = yStart
            while (cy < yEnd) {
                val yRowOffset = (cy * 2) * yRowStride
                val uRowOffset = cy * uRowStride
                val vRowOffset = cy * vRowStride
                var cx = xStart
                while (cx < xEnd) {
                    val yIdx = yRowOffset + (cx * 2) * yPixelStride
                    val uIdx = uRowOffset + cx * uPixelStride
                    val vIdx = vRowOffset + cx * vPixelStride
                    if (yIdx in 0 until yCap && uIdx in 0 until uCap && vIdx in 0 until vCap) {
                        val yVal = (yBuffer.get(yIdx).toInt() and 0xFF).toDouble()
                        val uVal = (uBuffer.get(uIdx).toInt() and 0xFF).toDouble()
                        val vVal = (vBuffer.get(vIdx).toInt() and 0xFF).toDouble()
                        sumY += yVal
                        sumU += uVal
                        sumV += vVal
                        sumSqV += vVal * vVal
                        count++
                    }
                    cx += 2
                }
                cy += 2
            }

            if (count > 0) {
                val meanY = sumY / count
                val meanU = sumU / count
                val meanV = sumV / count
                val varianceV = (sumSqV / count - meanV * meanV).coerceAtLeast(0.0)
                val tsMs = image.imageInfo.timestamp / 1_000_000L
                val signal = PpgChannels.extractSignal(meanY, meanU, meanV)
                onSample(
                    PpgSample(
                        timestampMs = tsMs,
                        value = signal,
                        spatialStdDev = sqrt(varianceV),
                        meanY = meanY,
                        meanU = meanU,
                        meanV = meanV,
                    ),
                )
            }
        } finally {
            image.close()
        }
    }
}
