package com.example.notessync

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.util.Log
import android.view.MotionEvent
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.view.PreviewView
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import java.io.File

@OptIn(ExperimentalCamera2Interop::class)
object CameraXManager {
    private var recording: Recording? = null

    @SuppressLint("ClickableViewAccessibility")
    @Composable
    fun CameraPreview(
        modifier: Modifier = Modifier,
        cameraSelector: CameraSelector = CameraSelector.DEFAULT_BACK_CAMERA,
        onCaptureReady: (ImageCapture?, VideoCapture<Recorder>?) -> Unit
    ) {
        val context = LocalContext.current
        val lifecycleOwner = LocalLifecycleOwner.current
        val cameraProviderFuture = remember { ProcessCameraProvider.getInstance(context) }
        
        var camera: Camera? by remember { mutableStateOf(null) }
        val previewView = remember { PreviewView(context) }
        var focusPoint by remember { mutableStateOf<Offset?>(null) }

        // Clear focus point after 2 seconds
        LaunchedEffect(focusPoint) {
            if (focusPoint != null) {
                kotlinx.coroutines.delay(2000)
                focusPoint = null
            }
        }

        // Effect to handle camera binding and re-binding when cameraSelector changes
        LaunchedEffect(cameraSelector) {
            val cameraProvider = cameraProviderFuture.get()
            
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }

            val imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .also { builder ->
                    val extender = Camera2Interop.Extender(builder)
                    extender.setCaptureRequestOption(
                        android.hardware.camera2.CaptureRequest.NOISE_REDUCTION_MODE,
                        android.hardware.camera2.CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY
                    )
                    extender.setCaptureRequestOption(
                        android.hardware.camera2.CaptureRequest.EDGE_MODE,
                        android.hardware.camera2.CaptureRequest.EDGE_MODE_HIGH_QUALITY
                    )
                }
                .build()

            val recorder = Recorder.Builder()
                .setQualitySelector(QualitySelector.from(Quality.HIGHEST))
                .build()
            val videoCapture = VideoCapture.withOutput(recorder)

            try {
                cameraProvider.unbindAll()
                camera = cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    cameraSelector,
                    preview,
                    imageCapture,
                    videoCapture
                )
                onCaptureReady(imageCapture, videoCapture)
                
                // Add Tap-to-Focus
                previewView.setOnTouchListener { _, event ->
                    if (event.action == MotionEvent.ACTION_DOWN) {
                        val factory = previewView.meteringPointFactory
                        val point = factory.createPoint(event.x, event.y)
                        val action = FocusMeteringAction.Builder(point).build()
                        camera?.cameraControl?.startFocusAndMetering(action)
                        focusPoint = Offset(event.x, event.y)
                    }
                    true
                }
            } catch (e: Exception) {
                Log.e("CameraX", "Use case binding failed", e)
            }
        }

        Box(modifier = modifier) {
            AndroidView(
                factory = { previewView },
                modifier = Modifier.fillMaxSize()
            )
            
            // Draw Focus Ring
            focusPoint?.let { point ->
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawCircle(
                        color = Color.Yellow,
                        radius = 100f,
                        center = point,
                        style = Stroke(width = 4.dp.toPx())
                    )
                }
            }
        }
    }

    fun takePhoto(
        context: Context,
        imageCapture: ImageCapture,
        isFrontCamera: Boolean,
        onImageCaptured: (Uri) -> Unit,
        onError: (ImageCaptureException) -> Unit
    ) {
        val photoFile = File(context.cacheDir, "camera_${System.currentTimeMillis()}.jpg")
        val metadata = ImageCapture.Metadata().apply {
            isReversedHorizontal = isFrontCamera
        }
        val outputOptions = ImageCapture.OutputFileOptions.Builder(photoFile).setMetadata(metadata).build()

        imageCapture.takePicture(
            outputOptions,
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    onImageCaptured(Uri.fromFile(photoFile))
                }
                override fun onError(exc: ImageCaptureException) {
                    onError(exc)
                }
            }
        )
    }

    fun startRecording(
        context: Context,
        videoCapture: VideoCapture<Recorder>,
        isFrontCamera: Boolean,
        onVideoSaved: (Uri) -> Unit
    ) {
        val videoFile = File(context.cacheDir, "video_${System.currentTimeMillis()}.mp4")
        val outputOptions = FileOutputOptions.Builder(videoFile).build()

        recording = videoCapture.output
            .prepareRecording(context, outputOptions)
            .apply { 
                if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    withAudioEnabled()
                }
            }
            .start(ContextCompat.getMainExecutor(context)) { event ->
                if (event is VideoRecordEvent.Finalize) {
                    if (!event.hasError()) {
                        onVideoSaved(Uri.fromFile(videoFile))
                    }
                }
            }
    }

    fun stopRecording() {
        recording?.stop()
        recording = null
    }
}
