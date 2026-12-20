package it.smartparking.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import it.smartparking.android.data.CarBody
import it.smartparking.android.data.CarColors
import it.smartparking.android.ui.car.Car3D
import it.smartparking.android.ui.car.label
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

    @Test fun headings() {
        val size = 200
        val sheet = Bitmap.createBitmap(size * 8, size * 2, Bitmap.Config.ARGB_8888)
        val c = Canvas(sheet)
        c.drawColor(Color.rgb(239, 241, 236))
        for (i in 0 until 8) for ((row, tilt) in listOf(55f, 0f).withIndex()) {
            val bmp = Car3D.render(
                CarBody.BERLINA, false, CarColors.default, size,
                yawDeg = Car3D.yawForScreenHeading(i * 45f), pitchDeg = Car3D.pitchForMapTilt(tilt),
            )
            c.drawBitmap(bmp, i * size.toFloat(), row * size.toFloat(), null)
        }
        File("build/outputs/roborazzi/12-direzioni.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Esporta le immagini usate sulla mappa (densità 3), per anteprime della mappa vera fuori dal telefono. */
    @Test fun exportSprites() {
        val dir = File("build/outputs/roborazzi/sprites").apply { mkdirs() }
        fun save(name: String, b: Bitmap) = File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val d = 3f
        save("car", Car3D.render(CarBody.UTILITARIA, false, 0xFFDC2626.toInt(), (116 * d).toInt()))
        for (h in listOf(0, 45, 90, 135, 180, 225, 270, 315)) save(
            "me-$h",
            Car3D.render(CarBody.UTILITARIA, false, 0xFFDC2626.toInt(), (90 * d).toInt(), Car3D.yawForScreenHeading(h.toFloat()), Car3D.pitchForMapTilt(55f)),
        )
        save("bay", it.smartparking.android.ui.car.MapArt.bay(d))
        save("sign", it.smartparking.android.ui.car.MapArt.sign(d))
        save("label", it.smartparking.android.ui.car.MapArt.label("≈1,20 €/h", d))
    }
}
