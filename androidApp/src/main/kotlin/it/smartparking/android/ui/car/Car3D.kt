package it.smartparking.android.ui.car

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import it.smartparking.android.data.CarBody
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Piccolo motore 3D per disegnare l'auto dell'utente (nessuna libreria, nessun modello da scaricare).
 *
 * Ogni carrozzeria è un profilo laterale (in unità: suolo a y = 100, y verso il basso) che viene
 * smussato, tagliato alla linea di cintura ed estruso in larghezza: sotto la cintura la scocca, sopra
 * l'abitacolo più stretto. Si aggiungono vetri, ruote cilindriche con cerchi, fari, luci posteriori e
 * l'ombra a terra; le facce sono illuminate da una luce fissa e disegnate dalla più lontana.
 * Il punto a terra sotto il centro dell'auto finisce esattamente al centro dell'immagine: così sulla
 * mappa l'icona si ancora al centro e l'auto "poggia" sul punto del parcheggio.
 */
object Car3D {

    private class Spec(
        val length: Float, val width: Float, val belt: Float, val wheelR: Float,
        val wheels: List<Float>, val profile: List<Pair<Float, Float>>,
        val fourDoors: Boolean = true, val spoiler: Boolean = false,
    )

    private fun spec(body: CarBody) = when (body) {
        CarBody.UTILITARIA -> Spec(
            128f, 62f, 56f, 13f, listOf(0.17f, 0.81f),
            listOf(0f to 86f, 0f to 60f, 0.02f to 48f, 0.11f to 31f, 0.55f to 29f, 0.66f to 32f, 0.80f to 56f, 0.97f to 60f, 1f to 70f, 1f to 86f),
        )
        CarBody.BERLINA -> Spec(
            176f, 66f, 60f, 14f, listOf(0.17f, 0.80f),
            listOf(0f to 86f, 0f to 68f, 0.02f to 62f, 0.18f to 60f, 0.28f to 40f, 0.39f to 33f, 0.60f to 33f, 0.70f to 40f, 0.80f to 60f, 0.97f to 64f, 1f to 72f, 1f to 86f),
        )
        CarBody.COUPE -> Spec(
            170f, 66f, 62f, 14.5f, listOf(0.18f, 0.80f),
            listOf(0f to 86f, 0f to 70f, 0.03f to 65f, 0.14f to 62f, 0.33f to 40f, 0.45f to 36f, 0.58f to 37f, 0.69f to 46f, 0.79f to 62f, 0.97f to 66f, 1f to 74f, 1f to 86f),
            fourDoors = false,
        )
        CarBody.SPORTIVA -> Spec(
            182f, 72f, 60f, 15f, listOf(0.17f, 0.81f),
            listOf(0f to 86f, 0f to 72f, 0.02f to 67f, 0.12f to 64f, 0.31f to 50f, 0.43f to 46f, 0.55f to 47f, 0.67f to 58f, 0.97f to 70f, 1f to 76f, 1f to 86f),
            fourDoors = false, spoiler = true,
        )
        CarBody.SUV -> Spec(
            172f, 70f, 52f, 17f, listOf(0.18f, 0.80f),
            listOf(0f to 80f, 0f to 50f, 0.02f to 38f, 0.06f to 26f, 0.62f to 25f, 0.72f to 30f, 0.82f to 52f, 0.98f to 55f, 1f to 62f, 1f to 80f),
        )
        CarBody.STATION_WAGON -> Spec(
            186f, 66f, 60f, 14f, listOf(0.16f, 0.81f),
            listOf(0f to 86f, 0f to 64f, 0.02f to 46f, 0.06f to 33f, 0.60f to 32f, 0.70f to 39f, 0.80f to 60f, 0.97f to 64f, 1f to 72f, 1f to 86f),
        )
    }

    // ---------- geometria ----------

    private data class V(val x: Float, val y: Float, val z: Float) {
        operator fun minus(o: V) = V(x - o.x, y - o.y, z - o.z)
        operator fun plus(o: V) = V(x + o.x, y + o.y, z + o.z)
        fun dot(o: V) = x * o.x + y * o.y + z * o.z
        fun norm(): V { val l = sqrt(dot(this)).coerceAtLeast(1e-6f); return V(x / l, y / l, z / l) }
    }

    private enum class Mat { PAINT, GLASS, TYRE, RIM, DARK, HEADLIGHT, TAILLIGHT, CHROME }

    /** [ref]: punto interno al solido, per orientare la normale verso l'esterno (default: centro dell'auto). */
    private class Face(val pts: List<V>, val mat: Mat, val twoSided: Boolean = false, val ref: V? = null)

    private fun newell(p: List<V>): V {
        var nx = 0f; var ny = 0f; var nz = 0f
        for (i in p.indices) {
            val a = p[i]; val b = p[(i + 1) % p.size]
            nx += (a.y - b.y) * (a.z + b.z); ny += (a.z - b.z) * (a.x + b.x); nz += (a.x - b.x) * (a.y + b.y)
        }
        return V(nx, ny, nz).norm()
    }

    private fun centroid(p: List<V>) = V(p.map { it.x }.average().toFloat(), p.map { it.y }.average().toFloat(), p.map { it.z }.average().toFloat())

    /** Smussa un poligono chiuso (Chaikin). */
    private fun chaikin(p: List<Pair<Float, Float>>, rounds: Int): List<Pair<Float, Float>> {
        var cur = p
        repeat(rounds) {
            val out = ArrayList<Pair<Float, Float>>(cur.size * 2)
            for (i in cur.indices) {
                val (ax, ay) = cur[i]; val (bx, by) = cur[(i + 1) % cur.size]
                out += (0.75f * ax + 0.25f * bx) to (0.75f * ay + 0.25f * by)
                out += (0.25f * ax + 0.75f * bx) to (0.25f * ay + 0.75f * by)
            }
            cur = out
        }
        return cur
    }

    /** Taglia un poligono con una retta orizzontale (keepBelow: y >= line, con y verso il basso). */
    private fun clipY(p: List<Pair<Float, Float>>, line: Float, keepBelow: Boolean): List<Pair<Float, Float>> {
        fun inside(q: Pair<Float, Float>) = if (keepBelow) q.second >= line else q.second <= line
        val out = ArrayList<Pair<Float, Float>>()
        for (i in p.indices) {
            val a = p[i]; val b = p[(i + 1) % p.size]
            if (inside(a)) out += a
            if (inside(a) != inside(b)) {
                val t = (line - a.second) / (b.second - a.second)
                out += (a.first + t * (b.first - a.first)) to line
            }
        }
        return out
    }

    private fun clipX(p: List<Pair<Float, Float>>, line: Float, keepLeft: Boolean): List<Pair<Float, Float>> {
        fun inside(q: Pair<Float, Float>) = if (keepLeft) q.first <= line else q.first >= line
        val out = ArrayList<Pair<Float, Float>>()
        for (i in p.indices) {
            val a = p[i]; val b = p[(i + 1) % p.size]
            if (inside(a)) out += a
            if (inside(a) != inside(b)) {
                val t = (line - a.first) / (b.first - a.first)
                out += line to (a.second + t * (b.second - a.second))
            }
        }
        return out
    }

    private fun circle(cx: Float, cy: Float, r: Float, n: Int = 20) =
        (0 until n).map { i -> val a = (2 * Math.PI * i / n); (cx + r * cos(a).toFloat()) to (cy + r * sin(a).toFloat()) }

    // ---------- costruzione del modello ----------

    private class Model(val back: List<Face>, val body: List<Face>, val decals: List<Face>, val front: List<Face>, val groundHalf: Pair<Float, Float>)

    /** Coordinate mondo: X avanti (centro auto in 0), Y in alto (suolo 0), Z verso il lato destro. */
    private fun carModel(body: CarBody): Model {
        val s = spec(body)
        val L = s.length
        fun w(x: Float, y: Float, z: Float) = V(x - L / 2, 100f - y, z)
        val raw = s.profile.map { (f, y) -> f * L to y }
        val prof = chaikin(raw, 3)
        val lower = clipY(prof, s.belt, keepBelow = true)
        val cabin = clipY(prof, s.belt, keepBelow = false)
        val hLow = s.width / 2
        val hCab = s.width / 2 * 0.80f
        val bodyFaces = ArrayList<Face>()
        val decals = ArrayList<Face>()

        fun extrude(poly: List<Pair<Float, Float>>, h: Float, isCabin: Boolean) {
            if (poly.size < 3) return
            bodyFaces += Face(poly.map { (x, y) -> w(x, y, h) }, Mat.PAINT)
            bodyFaces += Face(poly.reversed().map { (x, y) -> w(x, y, -h) }, Mat.PAINT)
            for (i in poly.indices) {
                val a = poly[i]; val b = poly[(i + 1) % poly.size]
                val onBelt = abs(a.second - s.belt) < 0.01f && abs(b.second - s.belt) < 0.01f
                if (onBelt) {
                    if (!isCabin) {
                        // "spalla": il piano orizzontale tra scocca larga e abitacolo stretto
                        for (sg in listOf(1f, -1f)) bodyFaces += Face(
                            listOf(w(a.first, a.second, sg * hCab), w(b.first, b.second, sg * hCab), w(b.first, b.second, sg * hLow), w(a.first, a.second, sg * hLow)),
                            Mat.PAINT, twoSided = true,
                        )
                    }
                    continue
                }
                val dx = abs(b.first - a.first); val dy = abs(b.second - a.second)
                val mat = if (isCabin && dy > dx * 0.45f) Mat.GLASS else Mat.PAINT
                bodyFaces += Face(listOf(w(a.first, a.second, h), w(b.first, b.second, h), w(b.first, b.second, -h), w(a.first, a.second, -h)), mat)
            }
        }
        extrude(lower, hLow, false)
        extrude(cabin, hCab, true)

        // Finestrini laterali: l'abitacolo rimpicciolito, diviso dal montante centrale.
        if (cabin.size >= 3) {
            val minX = cabin.minOf { it.first }; val maxX = cabin.maxOf { it.first }
            val minY = cabin.minOf { it.second }
            val cx = (minX + maxX) / 2
            val kx = ((maxX - minX) - 9f) / (maxX - minX)
            val ky = ((s.belt - minY) - 6f) / (s.belt - minY)
            val win = cabin.map { (x, y) -> (cx + (x - cx) * kx) to (s.belt - 2.5f - (s.belt - y) * ky) }
            val pillar = cx + (maxX - minX) * 0.04f
            val parts = if (s.fourDoors) listOf(clipX(win, pillar - 2.2f, true), clipX(win, pillar + 2.2f, false)) else listOf(win)
            for (part in parts) if (part.size >= 3) for (sg in listOf(1f, -1f)) {
                val pts = part.map { (x, y) -> w(x, y, sg * (hCab + 0.25f)) }
                decals += Face(if (sg > 0) pts else pts.reversed(), Mat.GLASS)
            }
        }

        // Passaruota scuri sulla fiancata, solo sopra il fondo della scocca.
        val bottom = prof.maxOf { it.second }
        for (wf in s.wheels) for (sg in listOf(1f, -1f)) {
            val arch = clipY(circle(wf * L, 100f - s.wheelR, s.wheelR + 3f), bottom - 0.5f, keepBelow = false)
            if (arch.size >= 3) {
                val pts = arch.map { (x, y) -> w(x, y, sg * (hLow + 0.15f)) }
                decals += Face(if (sg > 0) pts else pts.reversed(), Mat.DARK)
            }
        }

        // Fari e luci posteriori sulle facce anteriore e posteriore.
        fun xAt(y: Float, front: Boolean): Float {
            val xs = ArrayList<Float>()
            for (i in prof.indices) {
                val a = prof[i]; val b = prof[(i + 1) % prof.size]
                if ((a.second - y) * (b.second - y) <= 0 && a.second != b.second) xs += a.first + (y - a.second) / (b.second - a.second) * (b.first - a.first)
            }
            return if (front) xs.maxOrNull() ?: L else xs.minOrNull() ?: 0f
        }
        val lightY = s.belt + 6f
        val fx = xAt(lightY, true) + 0.4f
        val rx = xAt(lightY, false) - 0.4f
        for (sg in listOf(1f, -1f)) {
            val z0 = sg * hLow * 0.55f; val z1 = sg * hLow * 0.92f
            val head = listOf(w(fx, lightY - 2f, z0), w(fx, lightY - 2f, z1), w(fx, lightY + 3f, z1), w(fx, lightY + 3f, z0))
            decals += Face(if (sg > 0) head.reversed() else head, Mat.HEADLIGHT)
            val tail = listOf(w(rx, lightY - 2f, z0), w(rx, lightY - 2f, z1), w(rx, lightY + 3f, z1), w(rx, lightY + 3f, z0))
            decals += Face(if (sg > 0) tail else tail.reversed(), Mat.TAILLIGHT)
        }
        // Griglia
        run {
            val gy = s.belt + 13f
            val gx = xAt(gy, true) + 0.4f
            decals += Face(listOf(w(gx, gy - 2.5f, -hLow * 0.45f), w(gx, gy - 2.5f, hLow * 0.45f), w(gx, gy + 2.5f, hLow * 0.45f), w(gx, gy + 2.5f, -hLow * 0.45f)), Mat.DARK)
        }

        if (s.spoiler) {
            val x0 = 0.01f * L; val x1 = 0.10f * L
            val deck = prof.filter { it.first < x1 + 4 }.minOf { it.second }
            val y0 = deck - 7f; val y1 = deck - 9f
            bodyFaces += box(w(x0, y1, -hLow * 0.95f), w(x1, y0, hLow * 0.95f), Mat.DARK)
            for (sg in listOf(-0.55f, 0.55f)) bodyFaces += box(w(x0 + 3, y0, sg * hLow - 1.5f), w(x0 + 6, deck + 1f, sg * hLow + 1.5f), Mat.DARK)
        }

        val back = ArrayList<Face>(); val front = ArrayList<Face>()
        for (wf in s.wheels) for (sg in listOf(1f, -1f)) {
            val target = if (sg > 0) front else back
            target += wheel(V(wf * L - L / 2, s.wheelR, sg * (hLow + 0.8f)), s.wheelR, s.width * 0.22f, outward = sg)
        }
        return Model(back, bodyFaces, decals, front, (L / 2 + 6f) to (hLow + 6f))
    }

    private fun motoModel(): Model {
        val faces = ArrayList<Face>()
        faces += box(V(-12f, 14f, -7f), V(12f, 30f, 7f), Mat.CHROME) // motore
        faces += box(V(-2f, 33f, -9f), V(20f, 45f, 9f), Mat.PAINT) // serbatoio
        faces += box(V(-30f, 38f, -7f), V(-1f, 43f, 7f), Mat.DARK) // sella
        faces += box(V(-38f, 33f, -6f), V(-20f, 40f, 6f), Mat.PAINT) // codino
        faces += box(V(21f, 16f, -2f), V(25f, 50f, 2f), Mat.CHROME) // forcella
        faces += box(V(17f, 49f, -15f), V(21f, 52f, 15f), Mat.DARK) // manubrio
        faces += box(V(25f, 40f, -5f), V(31f, 47f, 5f), Mat.PAINT) // cupolino
        faces += box(V(31f, 41f, -3.5f), V(31.6f, 46f, 3.5f), Mat.HEADLIGHT)
        faces += box(V(-24f, 12f, 8f), V(4f, 16f, 11f), Mat.CHROME) // scarico
        faces += wheel(V(-34f, 15f, 3.5f), 15f, 7f, outward = 1f)
        faces += wheel(V(32f, 15f, 3.5f), 15f, 7f, outward = 1f)
        return Model(emptyList(), faces, emptyList(), emptyList(), 52f to 18f)
    }

    private fun box(a: V, b: V, mat: Mat): List<Face> {
        val x0 = min(a.x, b.x); val x1 = max(a.x, b.x); val y0 = min(a.y, b.y); val y1 = max(a.y, b.y); val z0 = min(a.z, b.z); val z1 = max(a.z, b.z)
        fun v(x: Float, y: Float, z: Float) = V(x, y, z)
        val c = V((x0 + x1) / 2, (y0 + y1) / 2, (z0 + z1) / 2)
        return listOf(
            Face(listOf(v(x0, y0, z1), v(x1, y0, z1), v(x1, y1, z1), v(x0, y1, z1)), mat, ref = c),
            Face(listOf(v(x1, y0, z0), v(x0, y0, z0), v(x0, y1, z0), v(x1, y1, z0)), mat, ref = c),
            Face(listOf(v(x0, y1, z0), v(x0, y1, z1), v(x1, y1, z1), v(x1, y1, z0)), mat, ref = c),
            Face(listOf(v(x0, y0, z0), v(x1, y0, z0), v(x1, y0, z1), v(x0, y0, z1)), mat, ref = c),
            Face(listOf(v(x1, y0, z1), v(x1, y0, z0), v(x1, y1, z0), v(x1, y1, z1)), mat, ref = c),
            Face(listOf(v(x0, y0, z0), v(x0, y0, z1), v(x0, y1, z1), v(x0, y1, z0)), mat, ref = c),
        )
    }

    /** Ruota: battistrada cilindrico + fianco esterno con cerchio e mozzo. [c] è il centro del fianco esterno. */
    private fun wheel(c: V, r: Float, width: Float, outward: Float): List<Face> {
        val n = 18
        val inner = c.z - outward * width
        fun ring(rr: Float, z: Float) = (0 until n).map { i -> val a = 2 * Math.PI * i / n; V(c.x + rr * cos(a).toFloat(), c.y + rr * sin(a).toFloat(), z) }
        val out = ring(r, c.z); val inn = ring(r, inner)
        val faces = ArrayList<Face>()
        val axis = V(c.x, c.y, c.z - outward * width / 2)
        val behind = V(c.x, c.y, c.z - outward * (width + 1f))
        for (i in 0 until n) { val j = (i + 1) % n; faces += Face(listOf(out[i], out[j], inn[j], inn[i]), Mat.TYRE, ref = axis) }
        faces += Face(out, Mat.TYRE, ref = behind)
        faces += Face(ring(r * 0.62f, c.z + outward * 0.15f), Mat.RIM, ref = behind)
        faces += Face(ring(r * 0.2f, c.z + outward * 0.3f), Mat.DARK, ref = behind)
        return faces
    }

    // ---------- disegno ----------

    private val light = V(0.45f, 0.85f, 0.35f).norm()

    private fun shade(color: Int, mat: Mat, lambert: Float): Int {
        fun mix(c: Int, k: Float, add: Float = 0f): Int {
            val r = (((c shr 16) and 255) * k + add).toInt().coerceIn(0, 255)
            val g = (((c shr 8) and 255) * k + add).toInt().coerceIn(0, 255)
            val b = ((c and 255) * k + add).toInt().coerceIn(0, 255)
            return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        val l = lambert.coerceIn(0f, 1f)
        return when (mat) {
            Mat.PAINT -> mix(color, 0.52f + 0.55f * l, if (l > 0.85f) (l - 0.85f) * 160f else 0f)
            Mat.GLASS -> mix(0xFF2A3D57.toInt(), 0.75f + 0.5f * l, 40f * l)
            Mat.TYRE -> mix(0xFF22252B.toInt(), 0.7f + 0.5f * l)
            Mat.RIM -> mix(0xFFC7CED9.toInt(), 0.7f + 0.35f * l)
            Mat.CHROME -> mix(0xFF9AA3B2.toInt(), 0.65f + 0.45f * l)
            Mat.DARK -> mix(0xFF161A22.toInt(), 0.9f + 0.4f * l)
            Mat.HEADLIGHT -> 0xFFFFF4CC.toInt()
            Mat.TAILLIGHT -> 0xFFE0263B.toInt()
        }
    }

    /**
     * Angolo [yawDeg] per un'auto che sullo schermo punta verso [screenHeadingDeg]
     * (0 = verso l'alto dello schermo, 90 = verso destra), vista come dalla camera della mappa.
     */
    fun yawForScreenHeading(screenHeadingDeg: Float): Float = screenHeadingDeg - 90f

    /** Inclinazione della vista per una mappa inclinata di [mapTiltDeg] (0 = vista dall'alto). */
    fun pitchForMapTilt(mapTiltDeg: Float): Float = (90f - mapTiltDeg).coerceIn(30f, 80f)

    /**
     * Disegna l'auto (o la moto) in prospettiva tre quarti, vista dall'alto a destra.
     * Il punto a terra sotto il centro del veicolo è il centro dell'immagine.
     */
    fun render(body: CarBody, motorcycle: Boolean, color: Int, sizePx: Int, yawDeg: Float = 38f, pitchDeg: Float = 30f): Bitmap {
        val m = if (motorcycle) motoModel() else carModel(body)
        val yaw = Math.toRadians(yawDeg.toDouble()); val pitch = Math.toRadians(pitchDeg.toDouble())
        val cy = cos(yaw).toFloat(); val sy = sin(yaw).toFloat(); val cp = cos(pitch).toFloat(); val sp = sin(pitch).toFloat()
        fun view(v: V): V {
            val x1 = v.x * cy - v.z * sy; val z1 = v.x * sy + v.z * cy
            return V(x1, v.y * cp - z1 * sp, v.y * sp + z1 * cp)
        }
        val dist = 520f
        fun proj(v: V): Pair<Float, Float> { val p = view(v); val k = dist / (dist - p.z); return p.x * k to -p.y * k }
        fun visible(f: Face, center: V): Pair<Boolean, V> {
            var n = newell(f.pts)
            if (n.dot(centroid(f.pts) - (f.ref ?: center)) < 0) n = V(-n.x, -n.y, -n.z)
            val facing = view(n).z > 0.02f
            return (facing || f.twoSided) to (if (!facing && f.twoSided) V(-n.x, -n.y, -n.z) else n)
        }

        val (gx, gz) = m.groundHalf
        val ground = listOf(V(-gx, 0f, -gz), V(gx, 0f, -gz), V(gx, 0f, gz), V(-gx, 0f, gz)).map(::proj)
        val all = (m.back + m.body + m.decals + m.front).flatMap { it.pts }.map(::proj) + ground
        val ext = all.maxOf { max(abs(it.first), abs(it.second)) }
        val scale = sizePx / 2f * 0.94f / ext
        val c0 = sizePx / 2f

        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL_AND_STROKE; strokeJoin = Paint.Join.ROUND; strokeWidth = max(1f, sizePx / 260f) }
        fun path(pts: List<Pair<Float, Float>>) = Path().apply {
            pts.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(c0 + x * scale, c0 + y * scale) else lineTo(c0 + x * scale, c0 + y * scale) }
            close()
        }

        // Ombra morbida a terra.
        canvas.drawPath(path(ground), Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = 0x55000000
            maskFilter = BlurMaskFilter(sizePx / 28f, BlurMaskFilter.Blur.NORMAL)
        })

        val center = V(0f, 40f, 0f)
        fun drawSorted(faces: List<Face>) {
            faces.map { f -> Triple(f, visible(f, center), view(centroid(f.pts)).z) }
                .filter { it.second.first }
                .sortedBy { it.third }
                .forEach { (f, vis, _) ->
                    paint.color = shade(color, f.mat, vis.second.dot(light))
                    canvas.drawPath(path(f.pts.map(::proj)), paint)
                }
        }
        // Le ruote del lato rivolto a chi guarda vanno sopra la scocca, quelle dell'altro lato sotto:
        // con l'auto girata (direzione di marcia) i due lati si scambiano.
        // Se la fiancata è quasi di taglio (auto vista da davanti, da dietro o dall'alto) tutte le
        // ruote stanno sotto la scocca.
        val side = view(V(0f, 0f, 1f)).z
        val nearIsRight = side >= 0f
        if (abs(side) < 0.4f) {
            drawSorted(m.back + m.front)
            drawSorted(m.body)
            drawSorted(m.decals)
        } else {
            drawSorted(if (nearIsRight) m.back else m.front)
            drawSorted(m.body)
            drawSorted(m.decals)
            drawSorted(if (nearIsRight) m.front else m.back)
        }
        return bmp
    }
}
