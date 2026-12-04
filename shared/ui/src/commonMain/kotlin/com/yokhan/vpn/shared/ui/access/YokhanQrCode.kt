package com.yokhan.gates.shared.ui.access

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

internal val YokhanQrPadding: Dp = 10.dp
internal const val YokhanQrFallbackMessage: String = "Не удалось сформировать QR-код"
internal const val YokhanQrDefaultContentDescription: String = "QR-код для входа в GATES"

internal fun qrCanvasInnerSize(outerSize: Dp): Dp = (outerSize - YokhanQrPadding * 2).coerceAtLeast(0.dp)

internal data class YokhanQrMatrix(
    val size: Int,
    val modules: BooleanArray,
)

internal fun encodeYokhanQrMatrix(content: String): YokhanQrMatrix? {
    val trimmed = content.trim()
    if (trimmed.isEmpty()) return null
    return runCatching {
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to 0,
            EncodeHintType.CHARACTER_SET to "UTF-8",
        )
        val matrix = QRCodeWriter().encode(trimmed, BarcodeFormat.QR_CODE, 0, 0, hints)
        val dim = matrix.width.coerceAtLeast(matrix.height)
        val bits = BooleanArray(dim * dim)
        for (y in 0 until dim) {
            for (x in 0 until dim) {
                bits[y * dim + x] = x < matrix.width && y < matrix.height && matrix.get(x, y)
            }
        }
        YokhanQrMatrix(size = dim, modules = bits)
    }.getOrNull()
}

@Composable
fun YokhanQrCode(
    content: String,
    modifier: Modifier = Modifier,
    size: Dp = 172.dp,
    contentDescription: String = YokhanQrDefaultContentDescription,
    fallbackMessage: String = YokhanQrFallbackMessage,
) {
    val safeSize = size.coerceAtLeast(0.dp)
    val qr = remember(content) { encodeYokhanQrMatrix(content) }
    if (qr == null) {
        val shape = RoundedCornerShape(10.dp)
        Box(
            modifier = modifier
                .sizeIn(minWidth = safeSize, minHeight = safeSize)
                .clip(shape)
                .background(Color.White)
                .border(1.dp, Color(0xFFC6CAC7), shape)
                .padding(12.dp)
                .semantics { this.contentDescription = fallbackMessage }
                .testTag("form.auth.qr.fallback"),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = fallbackMessage,
                color = Color(0xFF292C2D),
                fontSize = 12.sp,
                lineHeight = 16.sp,
                textAlign = TextAlign.Center,
            )
        }
        return
    }
    val innerSize = qrCanvasInnerSize(safeSize)
    Box(
        modifier = modifier
            .size(safeSize)
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White)
            .padding(YokhanQrPadding)
            .semantics { this.contentDescription = contentDescription }
            .testTag("form.auth.qr"),
        contentAlignment = Alignment.Center,
    ) {
        if (innerSize > 0.dp) {
            Canvas(modifier = Modifier.size(innerSize)) {
                val moduleSize = this.size.minDimension / qr.size.toFloat()
                if (moduleSize <= 0f) return@Canvas
                for (y in 0 until qr.size) {
                    for (x in 0 until qr.size) {
                        if (qr.modules[y * qr.size + x]) {
                            drawRect(
                                color = Color.Black,
                                topLeft = Offset(x * moduleSize, y * moduleSize),
                                size = Size(moduleSize + 0.5f, moduleSize + 0.5f),
                            )
                        }
                    }
                }
            }
        }
    }
}
