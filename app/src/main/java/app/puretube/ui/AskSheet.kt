package app.puretube.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.puretube.data.Ask
import app.puretube.player.PlayerHolder

/** Ask a question about the video: instant answers from the transcript, or hand it to Claude. */
@Composable
fun AskSheet(close: () -> Unit) {
    val ctx = LocalContext.current
    val transcript by PlayerHolder.transcript.collectAsState()
    val video by PlayerHolder.current.collectAsState()
    var q by remember { mutableStateOf("") }
    var asked by remember { mutableStateOf("") }
    val hits = remember(asked, transcript) { if (asked.isBlank()) emptyList() else Ask.answer(asked, transcript) }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current

    // no scroll of its own: the bottom-sheet host already scrolls (nested scrolling crashes)
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 16.dp)) {
        Text("Ask this video", style = MaterialTheme.typography.titleLarge)
        Text("Finds where it's discussed in the transcript. Tap a result to jump there.", color = TextDim, fontSize = 13.sp)
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth(), singleLine = true,
            placeholder = { Text("e.g. What does he say about index funds?") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { asked = q; keyboard?.hide() }))
        Spacer(Modifier.height(12.dp))
        when {
            transcript.isEmpty() -> Text("This video has no transcript yet, so only Claude can answer. It can still read the title and description.", color = TextDim, fontSize = 13.sp)
            asked.isNotBlank() && hits.isEmpty() -> Text("Nothing in the transcript matches that. Try other words, or ask Claude.", color = TextDim, fontSize = 13.sp)
        }
        hits.forEach { h ->
            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp).clip(RoundedCornerShape(12.dp)).background(Surface2)
                .clickable { PlayerHolder.seekTo(h.startMs); PlayerHolder.player.play(); close() }.padding(12.dp)) {
                Row(Modifier.clip(RoundedCornerShape(8.dp)).background(Accent).padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.PlayArrow, null, tint = androidx.compose.ui.graphics.Color.White, modifier = Modifier.size(14.dp))
                    Text(clock(h.startMs), color = androidx.compose.ui.graphics.Color.White, fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
                Spacer(Modifier.width(10.dp))
                Text(h.text, fontSize = 14.sp, maxLines = 4, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = {
            val v = video ?: return@OutlinedButton
            val question = (if (q.isNotBlank()) q else asked).ifBlank { "Summarise this video and list its key points." }
            val prompt = "I'm watching \"${v.title}\" (${v.url}) in PureTube. $question\n\n" +
                "Use the PureTube connector's get_transcript tool to read it and answer with timestamps. " +
                "If I ask you to, use control_playback with action \"seek\" to jump my phone to that moment."
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, prompt)
            val claude = Intent(send).setPackage("com.anthropic.claude")
            runCatching { ctx.startActivity(claude) }.onFailure { ctx.startActivity(Intent.createChooser(send, "Ask with")) }
        }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.AutoAwesome, null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Ask Claude instead")
        }
        Text("Opens the Claude app with your question. With the PureTube connector added, Claude reads the transcript and can jump your phone to the answer.",
            color = TextDim, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
    }
}
