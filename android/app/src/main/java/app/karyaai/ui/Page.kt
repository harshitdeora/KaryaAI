package app.karyaai.ui

import android.Manifest
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.karyaai.KaryaApp
import app.karyaai.Phase
import app.karyaai.R
import app.karyaai.phone.PageReader
import app.karyaai.phone.PageState
import app.karyaai.phone.PageWork
import app.karyaai.phone.StudyTest
import java.io.File

/** A page of a book, a letter or a bill: read aloud, explained, or turned into a short test. */
@Composable
fun Page(app: KaryaApp, onBack: () -> Unit) {
    val reader = app.page
    val state by reader.state.collectAsStateWithLifecycle()
    DisposableEffect(Unit) { onDispose { reader.stop() } }
    BackHandler(enabled = state.test != null, onBack = reader::endTest)
    Column(Modifier.fillMaxSize().background(palette.paper).systemBarsPadding().imePadding()) {
        TopBar(stringResource(R.string.page_title), if (state.test != null) reader::endTest else onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            val test = state.test
            if (test == null) PageText(app, reader, state) else Test(app, reader, state, test)
        }
    }
}

@Composable
private fun PageText(app: KaryaApp, reader: PageReader, state: PageState) {
    val picture = File(app.cacheDir, "page/page.jpg")
    val pictureUri = FileProvider.getUriForFile(app, "${app.packageName}.files", picture.also { it.parentFile?.mkdirs() })
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        if (taken) reader.look(pictureUri) { picture.delete() } else picture.delete()
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? -> uri?.let { reader.look(it) } }
    val busy = state.work != PageWork.None

    if (state.text.isBlank()) Text(stringResource(R.string.page_hint), color = palette.ink, style = Type.body)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        BigButton(R.string.page_camera, { runCatching { camera.launch(pictureUri) } }, Modifier.weight(1f), filled = state.text.isBlank(), enabled = !busy)
        BigButton(R.string.page_gallery, { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, Modifier.weight(1f), filled = false, enabled = !busy)
    }
    if (state.noWords) Text(stringResource(R.string.page_no_words), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = palette.danger, style = Type.body)
    OutlinedTextField(
        state.text, reader::edit, Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 320.dp), enabled = !busy, textStyle = Type.body, shape = Round,
        placeholder = { Text(stringResource(R.string.page_paste), style = Type.body) },
    )
    state.notice?.let { Text(stringResource(it.text()), color = palette.danger, style = Type.body) }
    if (busy) {
        Busy(state.work, reader::stop)
    } else if (state.text.isNotBlank()) {
        BigButton(R.string.page_read, reader::readAloud, Modifier.fillMaxWidth(), icon = R.drawable.ic_speaker)
        BigButton(R.string.page_explain, reader::explain, Modifier.fillMaxWidth(), filled = false)
        BigButton(R.string.page_test, reader::startTest, Modifier.fillMaxWidth(), filled = false, enabled = state.text.trim().length >= 20)
        SmallButton(stringResource(R.string.page_clear), reader::clear)
    }
    if (state.explained.isNotBlank()) Text(state.explained, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = palette.ink, style = Type.reply)
    Text(stringResource(R.string.page_note), color = palette.soft, style = Type.small)
}

@Composable
private fun Busy(work: PageWork, onStop: () -> Unit) {
    val label = when (work) {
        PageWork.Looking -> R.string.page_looking
        PageWork.Reading -> R.string.page_reading
        PageWork.Listening -> R.string.mic_listening
        else -> R.string.mic_thinking
    }
    Text(stringResource(label), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = palette.ink, style = Type.strong)
    VoiceLine(if (work == PageWork.Reading) Phase.Speaking else Phase.Thinking, 0f, Modifier.fillMaxWidth().height(40.dp))
    BigButton(R.string.stop, onStop, Modifier.fillMaxWidth(), icon = R.drawable.ic_stop, filled = false)
}

@Composable
private fun Test(app: KaryaApp, reader: PageReader, state: PageState, test: StudyTest) {
    val question = test.question
    if (question == null) {
        val points = if (test.points % 1f == 0f) test.points.toInt().toString() else test.points.toString()
        Text(stringResource(R.string.test_score, points, test.questions.size), Modifier.semantics { heading() }, color = palette.ink, style = Type.title)
        BigButton(R.string.test_again, reader::startTest, Modifier.fillMaxWidth(), enabled = state.work == PageWork.None)
        BigButton(R.string.finish, reader::endTest, Modifier.fillMaxWidth(), filled = false)
        return
    }
    Text(stringResource(R.string.test_count, test.at + 1, test.questions.size), color = palette.soft, style = Type.small)
    Text(question.question, Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite }, color = palette.ink, style = Type.title)
    val verdict = test.verdict
    if (verdict != null) {
        Text(verdict.heard, color = palette.soft, style = Type.body)
        Text(verdict.say, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = if (verdict.verdict == "right") palette.go else palette.ink, style = Type.reply)
        BigButton(if (test.at == test.questions.lastIndex) R.string.finish else R.string.next, reader::nextQuestion, Modifier.fillMaxWidth())
        return
    }
    state.notice?.let { Text(stringResource(it.text()), color = palette.danger, style = Type.body) }
    var text by rememberSaveable(test.at) { mutableStateOf("") }
    val askForMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { yes -> if (yes) reader.answerByVoice() }
    when (state.work) {
        PageWork.None -> {
            BigButton(
                R.string.test_speak, { if (app.recorder.allowed) reader.answerByVoice() else askForMic.launch(Manifest.permission.RECORD_AUDIO) },
                Modifier.fillMaxWidth(), icon = R.drawable.ic_mic,
            )
            // The button below can be behind the keyboard, so the keyboard's own key sends too.
            OutlinedTextField(
                text, { text = it.take(1000) }, Modifier.fillMaxWidth(), textStyle = Type.body, shape = Round,
                placeholder = { Text(stringResource(R.string.answer_hint), style = Type.body) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { if (text.isNotBlank()) reader.answer(text) }),
            )
            if (text.isNotBlank()) BigButton(R.string.send, { reader.answer(text) }, Modifier.fillMaxWidth(), filled = false)
        }
        PageWork.Listening -> {
            Busy(state.work) { app.recorder.drop(); reader.stop() }
            BigButton(R.string.mic_listening_hint, app.recorder::finish, Modifier.fillMaxWidth(), icon = R.drawable.ic_check)
        }
        else -> Busy(state.work, reader::stop)
    }
}
