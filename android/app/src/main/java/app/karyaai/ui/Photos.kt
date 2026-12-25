package app.karyaai.ui

import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.karyaai.AssistantState
import app.karyaai.KaryaApp
import app.karyaai.R
import app.karyaai.Route
import app.karyaai.phone.Photo
import java.text.DateFormat
import java.util.Date

/** Photos that match what the user described. Tap one to open it in the gallery. */
@Composable
fun Photos(app: KaryaApp, go: (Route) -> Unit) {
    val search by app.photos.state.collectAsStateWithLifecycle()
    val state by app.assistant.state.collectAsStateWithLifecycle()
    val level by app.assistant.level.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().background(palette.paper)) {
        Column(Modifier.statusBarsPadding()) { TopBar(stringResource(R.string.photos_heading)) { go(Route.Home) } }
        LazyVerticalGrid(
            GridCells.Fixed(2), Modifier.weight(1f).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(Modifier.padding(horizontal = 8.dp, vertical = 12.dp)) {
                    val status = when {
                        search.searching && search.done < search.total -> stringResource(R.string.photos_looking, search.done, search.total)
                        search.searching -> stringResource(R.string.photos_searching)
                        search.results.isEmpty() && search.query.isNotEmpty() -> stringResource(R.string.photos_none)
                        search.query.isNotEmpty() -> stringResource(R.string.photos_for, state.heard.ifBlank { search.query })
                        else -> ""
                    }
                    Text(status, Modifier.padding(bottom = 6.dp), color = palette.soft, style = Type.small)
                    if (state != AssistantState()) Latest(state.copy(heard = ""), app.assistant::answer, app.assistant::pick)
                }
            }
            items(search.results, key = { it.id }) { Tile(it) }
        }
        Composer(app.assistant, state.phase, level, go)
    }
}

@Composable
private fun Tile(photo: Photo) {
    val context = LocalContext.current
    val image = rememberPhoto(photo.uri, 600)
    Box(
        Modifier.fillMaxWidth().aspectRatio(1f).clip(Round).background(palette.line).clickable(role = Role.Image) {
            val open = Intent(Intent.ACTION_VIEW).setDataAndType(photo.uri, "image/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            runCatching { context.startActivity(open) }
        },
    ) {
        val taken = DateFormat.getDateInstance(DateFormat.LONG).format(Date(photo.takenAt))
        if (image != null) Image(image, taken, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}
