package com.example.myapplication.ui.screens

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.ResultPoint
import com.journeyapps.barcodescanner.BarcodeCallback
import com.journeyapps.barcodescanner.BarcodeResult
import com.journeyapps.barcodescanner.DecoratedBarcodeView
import com.journeyapps.barcodescanner.DefaultDecoderFactory

@Composable
fun SalesBarcodeScannerV9(onBarcodeScanned: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnBarcodeScanned = rememberUpdatedState(onBarcodeScanned)

    val barcodeView = remember(context) {
        DecoratedBarcodeView(context).apply {
            barcodeView.decoderFactory = DefaultDecoderFactory(
                listOf(
                    BarcodeFormat.QR_CODE,
                    BarcodeFormat.CODE_128,
                    BarcodeFormat.EAN_13,
                    BarcodeFormat.EAN_8,
                    BarcodeFormat.UPC_A,
                    BarcodeFormat.UPC_E
                )
            )
            cameraSettings.isContinuousFocusEnabled = true
            // Keep the preview in the normal view-composition pipeline so Compose
            // content (including the live sales cart) can redraw above/below it.
            getBarcodeView().setUseTextureView(true)
        }
    }

    androidx.compose.runtime.DisposableEffect(lifecycleOwner, barcodeView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> barcodeView.resume()
                Lifecycle.Event.ON_PAUSE -> barcodeView.pause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            barcodeView.resume()
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            barcodeView.pause()
        }
    }

    androidx.compose.runtime.LaunchedEffect(barcodeView) {
        var lastAcceptedBarcode: String? = null
        var lastAcceptedAtMs = 0L
        barcodeView.decodeContinuous(object : BarcodeCallback {
            override fun barcodeResult(result: BarcodeResult?) {
                val barcode = result?.text?.trim().orEmpty()
                if (barcode.isEmpty()) return

                val now = android.os.SystemClock.elapsedRealtime()
                val isNewBarcode = barcode != lastAcceptedBarcode
                val cooldownPassed = now - lastAcceptedAtMs >= 1800L
                if (isNewBarcode || cooldownPassed) {
                    lastAcceptedBarcode = barcode
                    lastAcceptedAtMs = now
                    Handler(Looper.getMainLooper()).post {
                        currentOnBarcodeScanned.value(barcode)
                    }
                }
            }

            override fun possibleResultPoints(resultPoints: MutableList<ResultPoint>?) = Unit
        })
    }

    AndroidView(
        factory = { barcodeView },
        modifier = Modifier.fillMaxSize()
    )
}
