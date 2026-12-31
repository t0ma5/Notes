package notesync.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlin.math.floor
import notesync.app.R

// Empty around it, as many squares as readers need
private const val EDGE = 4

// One bit for each square, with its edge
fun qrCodeOf(text: String): BitMatrix =
    QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to EDGE))

// Black on white in both themes: not every reader takes it the other way around
@Composable
fun QrCode(text: String) {
    val code = remember(text) { qrCodeOf(text) }
    val label = stringResource(R.string.qr_code)
    Canvas(Modifier.fillMaxWidth().aspectRatio(1f).background(Color.White).semantics { contentDescription = label }) {
        // Whole pixels, or thin lines would show between the squares
        val side = floor(size.width / code.width).coerceAtLeast(1f)
        val start = floor((size.width - side * code.width) / 2)
        for (y in 0 until code.height) {
            for (x in 0 until code.width) {
                if (code[x, y]) {
                    drawRect(Color.Black, Offset(start + x * side, start + y * side), Size(side, side))
                }
            }
        }
    }
}
