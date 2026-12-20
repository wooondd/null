package it.smartparking.android.ui.car

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import it.smartparking.android.data.CarBody
import it.smartparking.android.data.CarColors

/** Immagine 3D dell'auto, ricalcolata solo quando cambiano carrozzeria, colore o dimensione. */
@Composable
fun CarImage(body: CarBody, color: Int, motorcycle: Boolean, size: Dp, modifier: Modifier = Modifier) {
    val px = with(LocalDensity.current) { size.roundToPx() }
    val img = remember(body, color, motorcycle, px) { Car3D.render(body, motorcycle, color, px).asImageBitmap() }
    Image(img, contentDescription = if (motorcycle) "Moto" else body.label, modifier = modifier.size(size))
}

/** Scelta di carrozzeria e colore, con anteprima grande. */
@Composable
fun CarPicker(body: CarBody, color: Int, motorcycle: Boolean, onBody: (CarBody) -> Unit, onColor: (Int) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(
            Modifier.fillMaxWidth().height(170.dp).background(cs.surfaceVariant, RoundedCornerShape(24.dp)),
            contentAlignment = Alignment.Center,
        ) { CarImage(body, color, motorcycle, 190.dp) }

        if (!motorcycle) {
            Text("Carrozzeria", style = MaterialTheme.typography.titleSmall)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CarBody.entries.forEach { b ->
                    val sel = b == body
                    Surface(
                        onClick = { onBody(b) },
                        shape = RoundedCornerShape(18.dp),
                        color = if (sel) cs.primaryContainer else cs.surfaceContainerHigh,
                        modifier = Modifier.width(104.dp)
                            .border(2.dp, if (sel) cs.primary else Color.Transparent, RoundedCornerShape(18.dp))
                            .semantics { selected = sel; role = Role.RadioButton },
                    ) {
                        Column(Modifier.padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            CarImage(b, color, false, 84.dp)
                            Text(b.label, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
        }

        Text("Colore", style = MaterialTheme.typography.titleSmall)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CarColors.all.forEach { (name, c) ->
                val sel = c == color
                Surface(
                    onClick = { onColor(c) }, shape = CircleShape, color = Color(c),
                    modifier = Modifier.size(44.dp)
                        .border(if (sel) 3.dp else 1.dp, if (sel) cs.primary else cs.outline, CircleShape)
                        .semantics { contentDescription = name; selected = sel; role = Role.RadioButton },
                ) {}
            }
        }
    }
}
