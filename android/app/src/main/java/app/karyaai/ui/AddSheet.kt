package app.karyaai.ui

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.karyaai.KaryaApp
import app.karyaai.Phase
import app.karyaai.R
import app.karyaai.Route
import app.karyaai.phone.Added
import app.karyaai.phone.FILE_TYPES
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** A sheet from the bottom of the screen. [close] puts it away first, and then does what it is given. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(onClosed: () -> Unit, content: @Composable ColumnScope.(close: (() -> Unit) -> Unit) -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    // A sheet is its own window and would use the phone's language instead of the app's.
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    ModalBottomSheet(onClosed, sheetState = sheet, shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp), containerColor = palette.paper, contentColor = palette.ink) {
        CompositionLocalProvider(LocalContext provides context, LocalConfiguration provides configuration) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 20.dp).navigationBarsPadding()) {
                content { then ->
                    scope.launch { sheet.hide() }.invokeOnCompletion {
                        onClosed()
                        then()
                    }
                }
            }
        }
    }
}

/** What the plus button offers: a picture or file to ask about, and the tools. */
@Composable
fun AddSheet(app: KaryaApp, open: Boolean, onClosed: () -> Unit, go: (Route) -> Unit) {
    // These have to outlive the sheet, because the answer comes when it is long gone.
    val picture = File(app.cacheDir, "page/added.jpg")
    val pictureUri = FileProvider.getUriForFile(app, "${app.packageName}.files", picture.also { it.parentFile?.mkdirs() })
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        if (taken) app.files.add(pictureUri) { picture.delete() } else picture.delete()
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? -> uri?.let { app.files.add(it) } }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? -> uri?.let { app.files.add(it) } }
    if (!open) return
    Sheet(onClosed) { close ->
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Source(R.drawable.ic_camera, R.string.add_camera, Modifier.weight(1f)) { close { runCatching { camera.launch(pictureUri) } } }
            Source(R.drawable.ic_image, R.string.add_picture, Modifier.weight(1f)) {
                close { runCatching { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) } }
            }
            Source(R.drawable.ic_file, R.string.add_file, Modifier.weight(1f)) { close { runCatching { files.launch(FILE_TYPES) } } }
        }
        Text(stringResource(R.string.add_note), Modifier.padding(start = 4.dp, end = 4.dp, top = 12.dp, bottom = 8.dp), color = palette.soft, style = Type.small)
        Rule(Modifier.padding(vertical = 6.dp))
        Tool(R.drawable.ic_page, R.string.tool_page, R.string.tool_page_about, palette.blueText) { close { go(Route.Page) } }
        Tool(R.drawable.ic_shield, R.string.tool_check, R.string.tool_check_about, palette.danger) { close { go(Route.Check()) } }
        Tool(R.drawable.ic_heart, R.string.care_title, R.string.care_about, palette.blueText) { close { go(Route.Care) } }
    }
}

@Composable
private fun Source(@DrawableRes icon: Int, @StringRes name: Int, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(onClick, modifier.fillMaxHeight(), shape = RoundedCornerShape(22.dp), color = palette.surface) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 18.dp), Arrangement.spacedBy(8.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
            Icon(painterResource(icon), null, Modifier.size(28.dp), tint = palette.blueText)
            Text(stringResource(name), color = palette.ink, style = Type.small, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun Tool(@DrawableRes icon: Int, @StringRes name: Int, @StringRes about: Int, accent: Color, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(Round).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 4.dp, vertical = 10.dp),
    horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
) {
    RoundIcon(icon, accent)
    Labels(stringResource(name), stringResource(about))
}

/** An icon on a light circle of its own colour. */
@Composable
fun RoundIcon(@DrawableRes icon: Int, accent: Color) = Box(Modifier.size(44.dp).clip(CircleShape).background(accent.copy(alpha = 0.13f)), contentAlignment = Alignment.Center) {
    Icon(painterResource(icon), null, Modifier.size(23.dp), tint = accent)
}

/** The picture or file that goes with the next message, and what can be done with it without typing. */
@Composable
fun AddedFile(app: KaryaApp, file: Added, onExplain: (String) -> Unit, go: (Route) -> Unit, modifier: Modifier = Modifier) = Column(modifier) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        FilePicture(file.preview?.path, Modifier.size(52.dp).clip(RoundedCornerShape(14.dp)))
        Column(Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }) {
            Text(file.name.ifEmpty { stringResource(R.string.add_picture) }, color = palette.ink, style = Type.strong, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val bad = file.step == Added.Step.Failed || file.step == Added.Step.NoWords
            Text(
                stringResource(
                    when (file.step) {
                        Added.Step.Reading -> R.string.add_reading
                        Added.Step.Read -> if (file.cut) R.string.add_cut else R.string.add_ready
                        Added.Step.NoWords -> R.string.page_no_words
                        Added.Step.Failed -> R.string.add_failed
                    },
                ),
                color = if (bad) palette.danger else palette.soft, style = Type.small,
            )
        }
        if (file.step == Added.Step.Reading) VoiceLine(Phase.Thinking, 0f, Modifier.size(34.dp, 22.dp))
        IconTap(R.drawable.ic_close, R.string.add_remove, app.files::drop, tint = palette.soft, iconSize = 20.dp)
    }
    if (file.step == Added.Step.Read) {
        Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val explain = stringResource(R.string.page_explain)
            Chip(R.drawable.ic_page, explain) { onExplain(explain) }
            Chip(R.drawable.ic_speaker, stringResource(R.string.page_read)) { toPage(app, file, go); app.page.readAloud() }
            if (file.words.length >= 20) Chip(R.drawable.ic_edit, stringResource(R.string.page_test)) { toPage(app, file, go); app.page.startTest() }
        }
    }
}

private fun toPage(app: KaryaApp, file: Added, go: (Route) -> Unit) {
    app.page.open(file.words)
    app.files.drop()
    go(Route.Page)
}

/** A short suggestion to tap. */
@Composable
fun Chip(@DrawableRes icon: Int, text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(onClick, modifier, shape = Pill, color = palette.paper, border = BorderStroke(1.dp, palette.line)) {
        Row(Modifier.heightIn(min = 46.dp).padding(start = 14.dp, end = 18.dp), horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(icon), null, Modifier.size(20.dp), tint = palette.blueText)
            Text(text, color = palette.ink, style = Type.small)
        }
    }
}

/** Our small copy of a picture, or the sign for a file. */
@Composable
fun FilePicture(path: String?, modifier: Modifier = Modifier) {
    val image by produceState<ImageBitmap?>(null, path) { value = path?.let { withContext(Dispatchers.IO) { BitmapFactory.decodeFile(it)?.asImageBitmap() } } }
    Box(modifier.background(palette.blueTint), contentAlignment = Alignment.Center) {
        val shown = image
        if (shown != null) Image(shown, null, Modifier.fillMaxSize(), alignment = Alignment.TopCenter, contentScale = ContentScale.Crop) // a page starts at its top
        else Icon(painterResource(R.drawable.ic_page), null, Modifier.size(24.dp), tint = palette.blueText)
    }
}
