package app.vaultstickies.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vaultstickies.data.NoteImages
import app.vaultstickies.data.Vault
import app.vaultstickies.note.Images
import app.vaultstickies.sync.CloudSync
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first

/** A photo or drawing that has a line of its own. [onRemove] shows an × that removes it. */
@Composable
fun NoteImage(file: String, p: Paper, compact: Boolean, onClick: () -> Unit, onRemove: (() -> Unit)? = null) {
    val vault = Vault.get(LocalContext.current)
    val side = if (compact) NoteImages.CARD else NoteImages.FULL
    var image by remember(file) { mutableStateOf<Bitmap?>(NoteImages.cached(file, side)) }
    var missing by remember(file) { mutableStateOf(false) }
    LaunchedEffect(file) {
        while (image == null) {
            image = NoteImages.load(vault, file, side)
            missing = image == null
            // It may arrive with the next sync.
            if (missing) CloudSync.changes.drop(1).first()
        }
    }
    val what = if (Images.isDrawing(file)) "Drawing" else "Photo"
    Box(Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick)) {
        val b = image
        if (b != null) {
            Image(
                b.asImageBitmap(), what, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().then(
                    if (compact) Modifier.heightIn(max = 180.dp) else Modifier,
                ).aspectRatio((b.width.toFloat() / b.height).coerceAtLeast(if (compact) 0.9f else 0.4f)),
            )
        } else {
            Row(
                Modifier.fillMaxWidth().background(p.ink.copy(alpha = 0.06f)).heightIn(min = 56.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Image, null, tint = p.faint, modifier = Modifier.size(20.dp))
                if (missing) Text("$what not on this phone yet", color = p.faint, fontSize = 12.sp, modifier = Modifier.padding(start = 8.dp))
            }
        }
        if (onRemove != null) {
            Icon(
                Icons.Filled.Close, "Remove ${what.lowercase()}", tint = p.ink,
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).clip(RoundedCornerShape(50))
                    .background(p.paper.copy(alpha = 0.85f)).clickable(onClick = onRemove).padding(6.dp).size(18.dp),
            )
        }
    }
}
