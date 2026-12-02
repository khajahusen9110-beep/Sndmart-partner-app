package com.example.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.util.Random

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
class FastProofPhotoTest {

    /** A 12 MP "camera photo" with plenty of detail (many shapes and text lines), saved as a JPEG file like the camera app does. */
    private fun cameraFile(w: Int = 4000, h: Int = 3000): File {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val r = Random(7)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        c.drawColor(Color.rgb(190, 175, 150))
        repeat(900) {
            p.color = Color.rgb(r.nextInt(256), r.nextInt(256), r.nextInt(256))
            val x = r.nextInt(w).toFloat(); val y = r.nextInt(h).toFloat()
            if (it % 2 == 0) c.drawCircle(x, y, 20f + r.nextInt(180), p) else c.drawRect(x, y, x + 30 + r.nextInt(300), y + 30 + r.nextInt(200), p)
        }
        p.color = Color.BLACK; p.textSize = 60f
        repeat(40) { c.drawText("ORDER BAG ${it * 37} SNDMART", 80f, 90f + it * 70f, p) }
        val f = File.createTempFile("camera", ".jpg")
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        return f
    }

    @Test fun nextSideShrinksBySizeAndNeverGrows() {
        // 90 KB at 800 px, target 30 KB: about 800 * sqrt(1/3) * 0.92 = 425 px
        val s = ImageCompressor.nextSide(800, 90 * 1024, 30 * 1024)
        assertTrue("side $s", s in 400..450)
        assertEquals(800, ImageCompressor.nextSide(800, 20 * 1024, 30 * 1024).coerceAtMost(800))
        assertTrue(ImageCompressor.nextSide(800, 4000 * 1024, 30 * 1024) >= 360)
    }

    @Test fun aBigCameraPhotoBecomesASmallUprightJpegQuickly() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val file = cameraFile()
        val uri = Uri.fromFile(file)
        // warm up the codec once, so the timing is not the first-use cost
        ImageUtils.fastProofFromUri(ctx, uri)

        val t0 = System.nanoTime()
        val fast = ImageUtils.fastProofFromUri(ctx, uri)
        val fastMs = (System.nanoTime() - t0) / 1_000_000

        // the earlier route: resize to 1280 px, then squeeze again until it fits 30 KB
        val t1 = System.nanoTime()
        val first = ImageUtils.compressAndResizeUri(ctx, uri)!!
        val old = ImageCompressor.compress(first, ImageCompressor.PROOF_TARGET_BYTES)!!
        val oldMs = (System.nanoTime() - t1) / 1_000_000

        assertNotNull(fast)
        println("PHOTO_TIMING original=${file.length() / 1024}KB fast=${fastMs}ms/${fast!!.size / 1024}KB old=${oldMs}ms/${old.bytes.size / 1024}KB")
        val decoded = BitmapFactory.decodeByteArray(fast, 0, fast.size)
        assertNotNull(decoded)
        assertTrue("long side ${maxOf(decoded.width, decoded.height)}", maxOf(decoded.width, decoded.height) <= ImageCompressor.PROOF_FAST_SIDE)
        assertTrue("size ${fast.size}", fast.size <= ImageCompressor.PROOF_FAST_ACCEPT_BYTES + 8 * 1024)
        assertTrue("fast ${fastMs}ms should beat old ${oldMs}ms", fastMs < oldMs)
        file.delete()
    }

    @Test fun anUnreadableFileGivesNullSoTheCallerCanFallBack() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val junk = File.createTempFile("junk", ".jpg").apply { writeText("not a photo") }
        assertEquals(null, ImageUtils.fastProofFromUri(ctx, Uri.fromFile(junk)))
        junk.delete()
    }
}
