package com.ablets.uaeplatereader

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.View
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.ablets.uaeplatereader.databinding.ActivityMainBinding
import com.ablets.uaeplatereader.ocr.ImagePreprocessor
import com.ablets.uaeplatereader.plate.PlateStabilizer
import com.ablets.uaeplatereader.plate.UaePlateParser
import com.ablets.uaeplatereader.plate.UaePlateResult
import com.google.android.material.tabs.TabLayout
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var cameraExecutor: ExecutorService
    private val textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val stabilizer = PlateStabilizer(windowSize = 8, minConsensus = 3)

    private var camera: Camera? = null
    private var torchEnabled = false
    private var scanLocked = false
    private var lastDetectedPlate: UaePlateResult? = null

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startCamera()
        } else {
            Toast.makeText(this, R.string.camera_permission_rationale, Toast.LENGTH_LONG).show()
        }
    }

    private val photoPickerLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        uri?.let { processSelectedPhoto(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        cameraExecutor = Executors.newSingleThreadExecutor()

        setupTabs()
        setupButtons()
        ensureCameraPermissionAndStart()
    }

    private fun setupTabs() {
        binding.tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                if (tab.position == 0) {
                    binding.cameraContainer.visibility = View.VISIBLE
                    binding.photoContainer.visibility = View.GONE
                    scanLocked = false
                    stabilizer.reset()
                    binding.btnRescan.visibility = View.GONE
                } else {
                    binding.cameraContainer.visibility = View.GONE
                    binding.photoContainer.visibility = View.VISIBLE
                    binding.btnRescan.visibility = View.GONE
                }
            }

            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })
    }

    private fun setupButtons() {
        binding.btnPickPhoto.setOnClickListener {
            photoPickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        }

        binding.btnCopy.setOnClickListener {
            val plate = lastDetectedPlate ?: return@setOnClickListener
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("UAE Plate", plate.formatted))
            Toast.makeText(this, R.string.copied_toast, Toast.LENGTH_SHORT).show()
        }

        binding.btnRescan.setOnClickListener {
            scanLocked = false
            stabilizer.reset()
            binding.btnRescan.visibility = View.GONE
            binding.tvPlateResult.setText(R.string.no_plate_found)
            binding.tvPlateMeta.visibility = View.GONE
            binding.btnCopy.isEnabled = false
        }

        binding.btnTorch.setOnClickListener {
            torchEnabled = !torchEnabled
            camera?.cameraControl?.enableTorch(torchEnabled)
        }
    }

    private fun ensureCameraPermissionAndStart() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            val preview = Preview.Builder().build().also {
                it.surfaceProvider = binding.previewView.surfaceProvider
            }

            val imageAnalyzer = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also { analysis ->
                    analysis.setAnalyzer(cameraExecutor) { imageProxy ->
                        processCameraFrame(imageProxy)
                    }
                }

            try {
                cameraProvider.unbindAll()
                camera = cameraProvider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    imageAnalyzer
                )
            } catch (_: Exception) {
                // Camera binding failed on this device/emulator
            }
        }, ContextCompat.getMainExecutor(this))
    }

    @OptIn(ExperimentalGetImage::class)
    private fun processCameraFrame(imageProxy: ImageProxy) {
        if (scanLocked || binding.tabLayout.selectedTabPosition != 0) {
            imageProxy.close()
            return
        }

        val mediaImage = imageProxy.image
        if (mediaImage == null) {
            imageProxy.close()
            return
        }

        val image = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
        textRecognizer.process(image)
            .addOnSuccessListener { visionText ->
                val parsed = UaePlateParser.parse(visionText.text)
                if (parsed != null) {
                    val stabilized = stabilizer.add(parsed)
                    if (stabilized != null) {
                        runOnUiThread {
                            scanLocked = true
                            showPlateResult(stabilized, showRescan = true)
                        }
                    }
                }
            }
            .addOnCompleteListener {
                imageProxy.close()
            }
    }

    private fun processSelectedPhoto(uri: Uri) {
        val bitmap = loadBitmapFromUri(uri) ?: return
        binding.ivSelectedPhoto.setImageBitmap(bitmap)

        val prepared = ImagePreprocessor.prepareForOcr(bitmap)
        val inputImage = InputImage.fromBitmap(prepared, 0)

        textRecognizer.process(inputImage)
            .addOnSuccessListener { visionText ->
                val parsed = UaePlateParser.parse(visionText.text)
                if (parsed != null) {
                    showPlateResult(parsed, showRescan = false)
                } else {
                    // Fallback pass with high-contrast grayscale enhancement
                    val enhanced = ImagePreprocessor.enhanceContrast(prepared)
                    textRecognizer.process(InputImage.fromBitmap(enhanced, 0))
                        .addOnSuccessListener { retryText ->
                            val retryParsed = UaePlateParser.parse(retryText.text)
                            if (retryParsed != null) {
                                showPlateResult(retryParsed, showRescan = false)
                            } else {
                                showNoPlateFound(retryText.text)
                            }
                        }
                }
            }
    }

    private fun loadBitmapFromUri(uri: Uri): Bitmap? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val source = ImageDecoder.createSource(contentResolver, uri)
                ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
                    decoder.isMutableRequired = true
                }
            } else {
                @Suppress("DEPRECATION")
                MediaStore.Images.Media.getBitmap(contentResolver, uri)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun showPlateResult(result: UaePlateResult, showRescan: Boolean) {
        lastDetectedPlate = result
        binding.tvPlateResult.text = result.formatted
        binding.tvPlateMeta.text = "Emirate: ${result.emirate} • Confidence: ${(result.confidence * 100).toInt()}%"
        binding.tvPlateMeta.visibility = View.VISIBLE
        binding.btnCopy.isEnabled = true
        binding.btnRescan.visibility = if (showRescan) View.VISIBLE else View.GONE
    }

    private fun showNoPlateFound(rawText: String) {
        lastDetectedPlate = null
        binding.tvPlateResult.setText(R.string.no_plate_found)
        binding.tvPlateMeta.text = if (rawText.isNotBlank()) "OCR saw: ${rawText.replace("\n", " ").take(60)}" else ""
        binding.tvPlateMeta.visibility = if (rawText.isNotBlank()) View.VISIBLE else View.GONE
        binding.btnCopy.isEnabled = false
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
        textRecognizer.close()
    }
}
