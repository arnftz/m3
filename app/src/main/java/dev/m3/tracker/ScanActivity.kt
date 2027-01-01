@file:Suppress("DEPRECATION")

package dev.m3.tracker

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.Camera
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max

/** Finds a UPI QR code with the camera and opens it in [PayActivity]. The camera’s pictures are read in memory and never kept. */
class ScanActivity : ComponentActivity() {
    private var allowed by mutableStateOf(false)
    private var message by mutableStateOf<String?>(null)
    private var light by mutableStateOf(false)
    private var camera: QrCamera? = null
    private val ask = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (!hasCamera() && savedInstanceState == null) ask.launch(Manifest.permission.CAMERA)
        setContent {
            LedgerTheme {
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    if (allowed) {
                        AndroidView({ context -> QrCamera(context, ::found) { message = it }.also { camera = it } }, Modifier.fillMaxSize())
                        Box(Modifier.align(Alignment.Center).size(260.dp).border(3.dp, Color.White, RoundedCornerShape(26.dp)))
                    }
                    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(8.dp), Arrangement.SpaceBetween) {
                        IconButton(::finish) { Icon(LedgerIcons.Close, "Close", tint = Color.White) }
                        if (allowed) TextButton({ light = !light; camera?.light(light) }) {
                            Text(if (light) "Light off" else "Light on", color = Color.White)
                        }
                    }
                    Column(
                        Modifier.align(if (allowed) Alignment.BottomCenter else Alignment.Center).navigationBarsPadding().padding(24.dp),
                        Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally,
                    ) {
                        Text(
                            if (!allowed) "M³ needs the camera to scan a QR code." else message ?: "Point at a UPI QR code",
                            Modifier.background(Color(0xB3000000), RoundedCornerShape(12.dp)).padding(horizontal = 14.dp, vertical = 10.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                            color = Color.White, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center,
                        )
                        if (!allowed) AccentButton("Allow camera", ::allowCamera, Modifier.heightIn(min = 52.dp))
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        allowed = hasCamera()
        light = false
        camera?.resume()
    }

    override fun onPause() {
        camera?.pause()
        super.onPause()
    }

    override fun onDestroy() {
        camera?.release()
        super.onDestroy()
    }

    private fun hasCamera() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    /** After two refusals Android stops asking, and only its settings page can change it. */
    private fun allowCamera() {
        if (shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) ask.launch(Manifest.permission.CAMERA)
        else startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }

    /** Returns whether the code was a payment, so the camera can stop looking. */
    private fun found(text: String): Boolean {
        if (isFinishing) return true
        if (UpiLink.parse(text) == null) {
            message = "That isn’t a UPI payment code"
            return false
        }
        startActivity(Intent(this, PayActivity::class.java).setAction(Intent.ACTION_VIEW).setData(Uri.parse(text.trim()))
            .putExtra(PayActivity.SCANNED, true))
        finish()
        return true
    }
}

internal object QrReader {
    private val hints = mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true)

    /** [luminance] is a camera frame, whose first width × height bytes are its brightness. Any rotation works. */
    fun read(luminance: ByteArray, width: Int, height: Int): String? {
        if (luminance.size < width * height) return null
        val picture = PlanarYUVLuminanceSource(luminance, width, height, 0, 0, width, height, false)
        // Some shops print white codes on a dark ground.
        return decode(picture) ?: decode(picture.invert())
    }

    private fun decode(picture: LuminanceSource): String? =
        runCatching { MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(picture)), hints).text }.getOrNull()
}

/** The back camera's picture, filling the view, with a QR reader on its frames. */
private class QrCamera(
    context: Context, private val onCode: (String) -> Boolean, private val onProblem: (String) -> Unit,
) : FrameLayout(context), TextureView.SurfaceTextureListener {
    private val picture = TextureView(context)
    private val reader = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean(false)
    private var camera: Camera? = null
    private var running = true
    private var done = false
    private var frameWidth = 0
    private var frameHeight = 0

    init {
        addView(picture, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        picture.surfaceTextureListener = this
    }

    fun resume() {
        running = true
        open()
    }

    fun pause() {
        running = false
        close()
    }

    fun release() {
        pause()
        reader.shutdown()
    }

    fun light(on: Boolean) {
        runCatching {
            val open = camera ?: return
            open.parameters = open.parameters.apply {
                flashMode = if (on) Camera.Parameters.FLASH_MODE_TORCH else Camera.Parameters.FLASH_MODE_OFF
            }
        }
    }

    private fun open() {
        val target = picture.surfaceTexture
        if (!running || camera != null || target == null || done) return
        runCatching {
            val info = Camera.CameraInfo()
            val id = (0 until Camera.getNumberOfCameras()).first {
                Camera.getCameraInfo(it, info)
                info.facing == Camera.CameraInfo.CAMERA_FACING_BACK
            }
            val opened = Camera.open(id)
            camera = opened
            val settings = opened.parameters
            // Enough detail for a small code, without making each frame slow to read.
            val size = settings.supportedPreviewSizes.minBy { abs(it.width * it.height - 1280 * 720) }
            settings.setPreviewSize(size.width, size.height)
            if (Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE in settings.supportedFocusModes.orEmpty()) {
                settings.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
            }
            opened.parameters = settings
            frameWidth = size.width
            frameHeight = size.height
            val turned = when (context.getSystemService(WindowManager::class.java).defaultDisplay.rotation) {
                Surface.ROTATION_90 -> 90
                Surface.ROTATION_180 -> 180
                Surface.ROTATION_270 -> 270
                else -> 0
            }
            val rotation = (info.orientation - turned + 360) % 360
            opened.setDisplayOrientation(rotation)
            fill(rotation % 180 != 0)
            opened.setPreviewTexture(target)
            opened.setPreviewCallback { frame, _ -> look(frame) }
            opened.startPreview()
        }.onFailure {
            close()
            onProblem("The camera isn’t available. Close other apps that use it and try again.")
        }
    }

    /** Scales the picture to cover the view without stretching it. */
    private fun fill(sideways: Boolean) {
        val wide = (if (sideways) frameHeight else frameWidth).toFloat()
        val tall = (if (sideways) frameWidth else frameHeight).toFloat()
        val cover = max(picture.width / wide, picture.height / tall)
        picture.setTransform(android.graphics.Matrix().apply {
            setScale(wide * cover / picture.width, tall * cover / picture.height, picture.width / 2f, picture.height / 2f)
        })
    }

    private fun look(frame: ByteArray?) {
        if (frame == null || done || reader.isShutdown || !busy.compareAndSet(false, true)) return
        val width = frameWidth
        val height = frameHeight
        reader.execute {
            val text = QrReader.read(frame, width, height)
            if (text != null) post { if (!done && running) done = onCode(text) }
            busy.set(false)
        }
    }

    private fun close() {
        camera?.let {
            it.setPreviewCallback(null)
            runCatching { it.stopPreview() }
            it.release()
        }
        camera = null
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) = open()

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        close()
        open()
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        close()
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
}
