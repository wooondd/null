package it.smartparking.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import it.smartparking.android.data.CarBody
import it.smartparking.android.data.CarColors
import it.smartparking.android.ui.car.Car3D
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Disegna tutte le carrozzerie (e la moto) in un'unica tavola, per rivederle senza telefono. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class)
class Car3DRenderTest {
    @Test fun allBodies() {
        val size = 300
        val items = CarBody.entries.map { it to false } + (CarBody.BERLINA to true)
        val colors = CarColors.all.map { it.second }
        val sheet = Bitmap.createBitmap(size * 4, size * 2, Bitmap.Config.ARGB_8888)
        val c = Canvas(sheet)
        c.drawColor(Color.rgb(239, 241, 236))
        items.forEachIndexed { i, (body, moto) ->
            val bmp = Car3D.render(body, moto, colors[i % colors.size], size)
            // l'auto deve occupare l'immagine, non essere un puntino
            var opaque = 0
            for (x in 0 until size step 4) for (y in 0 until size step 4) if (Color.alpha(bmp.getPixel(x, y)) > 200) opaque++
            assertTrue("${body} quasi vuota", opaque > 300)
            c.drawBitmap(bmp, (i % 4) * size.toFloat(), (i / 4) * size.toFloat(), null)
        }
        File("build/outputs/roborazzi").mkdirs()
        File("build/outputs/roborazzi/10-carrozzerie-3d.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
