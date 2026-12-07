package com.husnexa.netcontrol

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.husnexa.netcontrol.ui.qrModules
import com.husnexa.netcontrol.update.Updater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QrCodeTest {
    /** Draws the modules like the screen does (4-module white border, 8 px per module) and reads them back with an independent reader. */
    private fun read(text: String): String {
        val modules = qrModules(text)
        val scale = 8
        val border = 4
        val side = (modules.size + 2 * border) * scale
        val pixels = IntArray(side * side) { 0xFFFFFF }
        for (y in modules.indices) for (x in modules.indices) if (modules[y][x]) {
            for (dy in 0 until scale) for (dx in 0 until scale) pixels[((y + border) * scale + dy) * side + (x + border) * scale + dx] = 0x000000
        }
        return QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(side, side, pixels)))).text
    }

    @Test fun downloadLinkPointsAtTheLatestApk() {
        assertEquals("https://github.com/Husnexa/Husnexa-Net-Control-Android/releases/latest/download/HusnexaNetControl.apk", Updater.DOWNLOAD_URL)
    }

    @Test fun theDownloadQrReadsBackToTheSameLink() {
        assertEquals(Updater.DOWNLOAD_URL, read(Updater.DOWNLOAD_URL))
    }

    @Test fun theCodeIsSquareAndNotTooDense() {
        val m = qrModules(Updater.DOWNLOAD_URL)
        assertTrue(m.all { it.size == m.size })
        assertTrue("a phone camera needs a code that is not too dense, was ${m.size}", m.size <= 49)
    }
}
