package com.retrocam.app.export

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.Surface
import androidx.exifinterface.media.ExifInterface
import com.retrocam.app.gl.EglOffscreenSurface
import com.retrocam.app.gl.RetroGlRenderer
import com.retrocam.app.model.AspectMode
import com.retrocam.app.model.RetroSettings
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

object MediaExporter {

    private val IDENTITY_MATRIX = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        0f, 0f, 0f, 1f,
    )

    // Flip Y for glReadPixels -> Android Bitmap
    private val FLIP_Y_MATRIX = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, -1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        0f, 1f, 0f, 1f,
    )

    fun loadBitmapOriented(context: Context, uri: Uri, maxSide: Int? = null): Bitmap {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, boundsOpts)
        }

        var sampleSize = 1
        if (maxSide != null && boundsOpts.outWidth > 0 && boundsOpts.outHeight > 0) {
            val maxDim = maxOf(boundsOpts.outWidth, boundsOpts.outHeight)
            while (maxDim / sampleSize > maxSide * 2) {
                sampleSize *= 2
            }
        }

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val raw = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, decodeOpts)
        } ?: error("Cannot decode image")

        val orientation = context.contentResolver.openInputStream(uri)?.use {
            ExifInterface(it).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        } ?: ExifInterface.ORIENTATION_NORMAL

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
        }

        val oriented = if (!matrix.isIdentity) {
            Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true).also {
                if (it !== raw) raw.recycle()
            }
        } else raw

        if (maxSide != null && maxOf(oriented.width, oriented.height) > maxSide) {
            val scale = maxSide.toFloat() / maxOf(oriented.width, oriented.height).toFloat()
            val nw = (oriented.width * scale).roundToInt().coerceAtLeast(2)
            val nh = (oriented.height * scale).roundToInt().coerceAtLeast(2)
            return Bitmap.createScaledBitmap(oriented, nw, nh, true).also {
                if (it !== oriented) oriented.recycle()
            }
        }
        return oriented
    }

    private fun computeOutputDims(srcW: Int, srcH: Int, targetShort: Int?, aspect: AspectMode, maxLong: Int? = null): Pair<Int, Int> {
        var w = srcW
        var h = srcH
        when (aspect) {
            AspectMode.SQUARE -> {
                val side = minOf(srcW, srcH)
                w = side; h = side
            }
            AspectMode.RATIO_4_3 -> {
                val srcRatio = srcW.toFloat() / srcH.toFloat()
                val targetRatio = if (srcW >= srcH) 4f / 3f else 3f / 4f
                if (srcRatio > targetRatio) {
                    w = (srcH * targetRatio).roundToInt()
                } else {
                    h = (srcW / targetRatio).roundToInt()
                }
            }
            AspectMode.ORIGINAL -> {}
        }

        if (targetShort != null) {
            val curShort = minOf(w, h)
            val scale = targetShort.toFloat() / curShort.coerceAtLeast(1)
            if (scale < 1f || curShort != targetShort) {
                w = (w * scale).roundToInt()
                h = (h * scale).roundToInt()
            }
        }
        if (maxLong != null && maxOf(w, h) > maxLong) {
            val scale = maxLong.toFloat() / maxOf(w, h).toFloat()
            w = (w * scale).roundToInt()
            h = (h * scale).roundToInt()
        }
        w = (w / 2) * 2
        h = (h / 2) * 2
        return w.coerceAtLeast(16) to h.coerceAtLeast(16)
    }

    fun exportPhoto(context: Context, srcUri: Uri, settings: RetroSettings): Uri {
        val bmp = loadBitmapOriented(context, srcUri, maxSide = settings.camera.maxPhotoLongSide)
        val (outW, outH) = computeOutputDims(
            bmp.width, bmp.height, null, settings.aspectMode, settings.camera.maxPhotoLongSide
        )

        val egl = EglOffscreenSurface.createPbuffer(outW, outH)
        try {
            egl.makeCurrent()
            val renderer = RetroGlRenderer(context)
            renderer.initGl()
            renderer.uploadPhoto(bmp)
            val exportSettings = settings.copy(splitPosition = 0f)
            renderer.draw2D(outW, outH, bmp.width, bmp.height, exportSettings, FLIP_Y_MATRIX, timeSeed = 1.0f)

            val buf = ByteBuffer.allocateDirect(outW * outH * 4).order(ByteOrder.nativeOrder())
            GLES30.glReadPixels(0, 0, outW, outH, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
            buf.rewind()
            val outBmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            outBmp.copyPixelsFromBuffer(buf)
            bmp.recycle()

            val fileName = "RetroCam_${settings.camera.key}_${settings.filter.key}_${System.currentTimeMillis()}.jpg"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/RetroCam")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }
            val outUri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("Failed to create MediaStore image entry")

            val tempFile = File(context.cacheDir, fileName)
            tempFile.outputStream().use { fos ->
                outBmp.compress(Bitmap.CompressFormat.JPEG, settings.jpegQuality, fos)
            }
            outBmp.recycle()

            if (settings.writeRetroExif) {
                ExifInterface(tempFile).apply {
                    setAttribute(ExifInterface.TAG_MAKE, "RetroCam")
                    setAttribute(ExifInterface.TAG_MODEL, settings.camera.exifModel)
                    setAttribute(ExifInterface.TAG_SOFTWARE, "RetroCam 1.0")
                    saveAttributes()
                }
            }

            context.contentResolver.openOutputStream(outUri)?.use { out ->
                tempFile.inputStream().use { it.copyTo(out) }
            }
            tempFile.delete()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                context.contentResolver.update(outUri, values, null, null)
            }
            return outUri
        } finally {
            egl.release()
        }
    }

    fun exportVideo(
        context: Context,
        srcUri: Uri,
        settings: RetroSettings,
        onProgress: (Float) -> Unit,
        cancelled: AtomicBoolean,
    ): Uri {
        val retriever = MediaMetadataRetriever()
        retriever.setDataSource(context, srcUri)
        val rawW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1280
        val rawH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 720
        val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 1000L
        retriever.release()

        val (srcW, srcH) = if (rot == 90 || rot == 270) rawH to rawW else rawW to rawH
        val (outW, outH) = computeOutputDims(srcW, srcH, settings.camera.videoShortSide, settings.aspectMode)

        val fileName = "RetroCam_${settings.camera.key}_${settings.filter.key}_${System.currentTimeMillis()}.mp4"
        val tempOut = File(context.cacheDir, fileName)

        val extractor = MediaExtractor()
        val fd = context.contentResolver.openFileDescriptor(srcUri, "r") ?: error("Cannot open video")
        extractor.setDataSource(fd.fileDescriptor)

        var videoTrack = -1
        var audioTrack = -1
        var videoFormat: MediaFormat? = null
        var audioFormat: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val fmt = extractor.getTrackFormat(i)
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("video/") && videoTrack == -1) {
                videoTrack = i; videoFormat = fmt
            } else if (mime.startsWith("audio/") && audioTrack == -1) {
                audioTrack = i; audioFormat = fmt
            }
        }
        check(videoTrack != -1 && videoFormat != null) { "No video track found" }

        val bitrate = if (settings.camera.videoShortSide <= 720) 3_500_000 else 6_500_000
        val encFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, outW, outH).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }

        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        encoder.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val encSurface = encoder.createInputSurface()
        encoder.start()

        val egl = EglOffscreenSurface.createWindowSurface(encSurface)
        egl.makeCurrent()
        val renderer = RetroGlRenderer(context)
        renderer.initGl()

        val oesTex = IntArray(1)
        GLES30.glGenTextures(1, oesTex, 0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex[0])
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)

        val surfaceTex = SurfaceTexture(oesTex[0])
        val decSurface = Surface(surfaceTex)
        val frameAvailableLock = Object()
        var frameAvailable = false
        surfaceTex.setOnFrameAvailableListener {
            synchronized(frameAvailableLock) {
                frameAvailable = true
                frameAvailableLock.notifyAll()
            }
        }

        val decMime = videoFormat.getString(MediaFormat.KEY_MIME)!!
        val decoder = MediaCodec.createDecoderByType(decMime)
        decoder.configure(videoFormat, decSurface, null, 0)
        decoder.start()

        val muxer = MediaMuxer(tempOut.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerVideoTrack = -1
        var muxerAudioTrack = -1
        var muxerStarted = false

        val exportSettings = settings.copy(splitPosition = 0f)
        val texMatrix = FloatArray(16)

        try {
            extractor.selectTrack(videoTrack)
            val decInfo = MediaCodec.BufferInfo()
            val encInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var decodeDone = false
            var encodeDone = false
            var frameCount = 0

            while (!encodeDone) {
                if (cancelled.get()) error("Export cancelled")

                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(5_000)
                    if (inIdx >= 0) {
                        val buf = decoder.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(buf, 0)
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                if (!decodeDone) {
                    val outIdx = decoder.dequeueOutputBuffer(decInfo, 5_000)
                    if (outIdx >= 0) {
                        val doRender = decInfo.size != 0
                        decoder.releaseOutputBuffer(outIdx, doRender)
                        if (doRender) {
                            synchronized(frameAvailableLock) {
                                while (!frameAvailable) {
                                    frameAvailableLock.wait(2_000)
                                    if (!frameAvailable) break
                                }
                                frameAvailable = false
                            }
                            surfaceTex.updateTexImage()
                            surfaceTex.getTransformMatrix(texMatrix)
                            renderer.drawOes(
                                oesTex[0], outW, outH, srcW, srcH,
                                exportSettings, texMatrix, timeSeed = (frameCount++).toFloat()
                            )
                            egl.setPresentationTime(decInfo.presentationTimeUs * 1000L)
                            egl.swapBuffers()

                            val pct = (decInfo.presentationTimeUs / 1000f) / durationMs.coerceAtLeast(1L)
                            onProgress(pct.coerceIn(0f, 0.95f))
                        }
                        if ((decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            encoder.signalEndOfInputStream()
                            decodeDone = true
                        }
                    }
                }

                while (true) {
                    val encIdx = encoder.dequeueOutputBuffer(encInfo, 2_000)
                    if (encIdx == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    if (encIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        muxerVideoTrack = muxer.addTrack(encoder.outputFormat)
                        if (audioTrack != -1 && audioFormat != null) {
                            muxerAudioTrack = muxer.addTrack(audioFormat)
                        }
                        muxer.start()
                        muxerStarted = true
                    } else if (encIdx >= 0) {
                        val outBuf = encoder.getOutputBuffer(encIdx)!!
                        if ((encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && encInfo.size > 0 && muxerStarted) {
                            outBuf.position(encInfo.offset)
                            outBuf.limit(encInfo.offset + encInfo.size)
                            muxer.writeSampleData(muxerVideoTrack, outBuf, encInfo)
                        }
                        encoder.releaseOutputBuffer(encIdx, false)
                        if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            encodeDone = true
                            break
                        }
                    }
                }
            }

            // Copy audio track cleanly
            if (audioTrack != -1 && muxerStarted && muxerAudioTrack != -1) {
                extractor.unselectTrack(videoTrack)
                extractor.selectTrack(audioTrack)
                extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                val audioBuf = ByteBuffer.allocate(256 * 1024)
                val audioInfo = MediaCodec.BufferInfo()
                while (true) {
                    if (cancelled.get()) error("Export cancelled")
                    val sz = extractor.readSampleData(audioBuf, 0)
                    if (sz < 0) break
                    audioInfo.offset = 0
                    audioInfo.size = sz
                    audioInfo.presentationTimeUs = extractor.sampleTime
                    audioInfo.flags = extractor.sampleFlags
                    muxer.writeSampleData(muxerAudioTrack, audioBuf, audioInfo)
                    extractor.advance()
                }
            }

            onProgress(0.98f)

            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/RetroCam")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
            }
            val outUri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("Failed to create MediaStore video entry")

            context.contentResolver.openOutputStream(outUri)?.use { out ->
                tempOut.inputStream().use { it.copyTo(out) }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                context.contentResolver.update(outUri, values, null, null)
            }
            onProgress(1.0f)
            return outUri
        } finally {
            decoder.stop(); decoder.release()
            encoder.stop(); encoder.release()
            decSurface.release()
            surfaceTex.release()
            if (muxerStarted) muxer.stop()
            muxer.release()
            extractor.release()
            fd.close()
            egl.release()
            tempOut.delete()
        }
    }
}
