package it.smartparking.android.ui.car

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface

/**
 * Grafica stilizzata attorno all'auto parcheggiata: lo stallo dipinto a terra con la "P" (steso sulla
 * mappa, segue l'inclinazione) e il cartello del parcheggio su palo (sempre in piedi verso chi guarda).
 */
object MapArt {
    private const val BLUE = 0xFF2563EB.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()

    /** Stallo a terra, più largo che alto: l'auto 3D ci si posa sopra. */
    fun bay(density: Float): Bitmap {
        val w = (150 * density).toInt(); val h = (96 * density).toInt()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val pad = 6 * density
        val r = RectF(pad, pad, w - pad, h - pad)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = BLUE; alpha = 120 }
        c.drawRoundRect(r, 14 * density, 14 * density, fill)
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = WHITE; style = Paint.Style.STROKE; strokeWidth = 4.5f * density
            pathEffect = DashPathEffect(floatArrayOf(14 * density, 8 * density), 0f)
        }
        c.drawRoundRect(r, 14 * density, 14 * density, line)
        // "P" dipinta sull'asfalto, in un angolo, come la segnaletica orizzontale.
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = WHITE; alpha = 235; textSize = 34 * density; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        c.drawText("P", r.right - 30 * density, r.bottom - 12 * density, p)
        return bmp
    }

    /** Cartello del parcheggio: quadrato blu con P bianca su un palo grigio, con ombra a terra. */
    fun sign(density: Float): Bitmap {
        val w = (40 * density).toInt(); val h = (78 * density).toInt()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val cx = w / 2f
        c.drawOval(RectF(cx - 10 * density, h - 7 * density, cx + 10 * density, h - 1 * density), Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x50000000; maskFilter = BlurMaskFilter(2.5f * density, BlurMaskFilter.Blur.NORMAL)
        })
        val pole = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF8A94A6.toInt() }
        c.drawRoundRect(RectF(cx - 2.2f * density, 26 * density, cx + 2.2f * density, h - 4 * density), 2 * density, 2 * density, pole)
        val plate = RectF(3 * density, 2 * density, w - 3 * density, 36 * density)
        c.drawRoundRect(RectF(plate.left, plate.top + 2 * density, plate.right, plate.bottom + 2 * density), 7 * density, 7 * density,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1E3A8A.toInt() })
        c.drawRoundRect(plate, 7 * density, 7 * density, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = BLUE })
        c.drawRoundRect(RectF(plate.left + 2.5f * density, plate.top + 2.5f * density, plate.right - 2.5f * density, plate.bottom - 2.5f * density),
            5 * density, 5 * density, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = WHITE; style = Paint.Style.STROKE; strokeWidth = 1.6f * density })
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = WHITE; textSize = 26 * density; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD); textAlign = Paint.Align.CENTER
        }
        c.drawText("P", cx, plate.centerY() + 9.5f * density, p)
        return bmp
    }
}

/** Etichetta di una zona a pagamento: "P" e tariffa, in una pillola blu (stile cartello). */
fun MapArt.label(text: String, density: Float): Bitmap {
    val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF0F172A.toInt(); textSize = 13 * density; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    val pad = 6 * density
    val badge = 18 * density
    val w = (pad + badge + 6 * density + tp.measureText(text) + pad * 1.6f).toInt()
    val h = (badge + pad * 1.4f).toInt()
    val bmp = Bitmap.createBitmap(w, h + (5 * density).toInt(), Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    val r = RectF(1f, 1f, w - 1f, h - 1f)
    c.drawRoundRect(RectF(r.left, r.top + 2 * density, r.right, r.bottom + 2 * density), h / 2f, h / 2f,
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33000000 })
    c.drawRoundRect(r, h / 2f, h / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() })
    c.drawRoundRect(r, h / 2f, h / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF2563EB.toInt(); style = Paint.Style.STROKE; strokeWidth = 1.5f * density
    })
    val bx = pad; val by = (h - badge) / 2f
    c.drawRoundRect(RectF(bx, by, bx + badge, by + badge), 5 * density, 5 * density, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2563EB.toInt() })
    c.drawText("P", bx + badge / 2f, by + badge * 0.78f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt(); textSize = 14 * density; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD); textAlign = Paint.Align.CENTER
    })
    c.drawText(text, bx + badge + 6 * density, h / 2f + tp.textSize * 0.36f, tp)
    return bmp
}
