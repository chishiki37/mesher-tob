package app.hermes.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Casino
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hermes.android.core.Haptics
import app.hermes.android.model.AVATAR_SWATCHES
import app.hermes.android.model.AvatarShape
import app.hermes.android.model.parseColor

/**
 * Shape + colour for a bot's face, from the same set the desktop offers, plus a shuffle.
 * `color` is stored as the desktop writes it (`hsl(…)`), so picks look identical on every device.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AvatarStylePicker(shape: AvatarShape, color: String, onChange: (AvatarShape, String) -> Unit) {
    val tint = Color(parseColor(color) ?: 0xFF888888)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("SHAPE", color = Theme.textTertiary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (s in AvatarShape.entries) {
                Box(Modifier.size(48.dp).clip(RoundedCornerShape(14.dp))
                    .background(if (s == shape) Theme.surfaceRaised else Color.Transparent)
                    .border(1.5.dp, if (s == shape) Theme.textPrimary else Theme.stroke, RoundedCornerShape(14.dp))
                    .clickable { Haptics.tap(); onChange(s, color) }, contentAlignment = Alignment.Center) {
                    BotFace(s, tint, 34.dp)
                }
            }
        }
        Text("COLOUR", color = Theme.textTertiary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (c in AVATAR_SWATCHES) {
                val same = parseColor(c) == parseColor(color)
                Box(Modifier.size(34.dp).border(2.dp, if (same) Theme.textPrimary else Color.Transparent, CircleShape).padding(3.dp)
                    .clip(CircleShape).background(Color(parseColor(c) ?: 0xFF888888))
                    .clickable { Haptics.tap(); onChange(shape, c) })
            }
        }
        Pill("Shuffle", PillStyle.SECONDARY, icon = Icons.Default.Casino) {
            var next = AvatarShape.random()
            while (next.first == shape && next.second == color) next = AvatarShape.random()
            onChange(next.first, next.second)
        }
    }
}
