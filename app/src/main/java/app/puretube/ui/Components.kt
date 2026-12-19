package app.puretube.ui

import androidx.compose.foundation.background
import androidx.compose.material.icons.filled.WatchLater
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.NotificationsNone
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.combinedClickable
import androidx.compose.runtime.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import app.puretube.data.ChannelItem
import app.puretube.data.Store
import app.puretube.data.VideoItem
import app.puretube.data.formatCount
import app.puretube.data.formatDuration
import app.puretube.data.shortDate

/** Channel picture; shows the channel's initial while loading or when YouTube gave no picture. */
@Composable
fun Avatar(url: String?, size: Int, modifier: Modifier = Modifier, name: String = "") {
    val usable = url?.takeIf { it.startsWith("http") }
    Box(modifier.size(size.dp).clip(CircleShape)) {
        LetterAvatar(name.ifBlank { "?" }, size)
        if (usable != null) AsyncImage(model = usable, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    }
}

/** Soft colourful circle with the channel's first letter, used when we don't have an avatar. */
@Composable
fun LetterAvatar(name: String, size: Int) {
    val hues = listOf(Color(0xFF4B5563), Color(0xFF475569), Color(0xFF52525B), Color(0xFF57534E), Color(0xFF3F4A5C))
    val c = hues[(name.hashCode() and 0x7fffffff) % hues.size]
    Box(Modifier.size(size.dp).clip(CircleShape).background(c), contentAlignment = Alignment.Center) {
        Text(name.trim().take(1).uppercase(), color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = (size * 0.4).sp)
    }
}

/** True on landscape phones and tablets: lists switch to a compact row layout. */
@Composable
fun isWide(): Boolean = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 600

@Composable
fun VideoCard(v: VideoItem, onClick: () -> Unit, onChannel: (() -> Unit)? = null) {
    var saving by remember { mutableStateOf(false) }
    if (saving) SaveToDialog(v) { saving = false }
    if (isWide()) { VideoRow(v, onClick, onChannel) { saving = true }; return }
    Column(Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = { saving = true }).padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 14.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp)).background(Surface2)) {
            AsyncImage(v.thumbnail, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            val badge = if (v.isLive) "● LIVE" else formatDuration(v.durationSec)
            if (badge.isNotEmpty()) {
                Text(badge, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp)
                        .background(if (v.isLive) Color(0xFFE11D48) else Color(0xB3000000), RoundedCornerShape(8.dp))
                        .padding(horizontal = 7.dp, vertical = 3.dp))
            }
            val pos = Store.position(v.url)
            if (pos > 0 && v.durationSec > 0) {
                val f = (pos / 1000f / v.durationSec).coerceIn(0f, 1f)
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color(0x40FFFFFF)))
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(f).height(4.dp).background(Color(0xFFEF4444)))
            }
        }
        Spacer(Modifier.height(12.dp))
        Row {
            Box(if (onChannel != null) Modifier.clip(CircleShape).clickable(onClick = onChannel) else Modifier) { LetterAvatar(v.channel.ifBlank { "?" }, 36) }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(v.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(3.dp))
                val meta = listOfNotNull(
                    v.channel.ifBlank { null },
                    if (v.views >= 0) formatCount(v.views) + " views" else null,
                    v.shortDate()
                ).joinToString("  ·  ")
                Text(meta, style = MaterialTheme.typography.bodySmall, color = TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Compact card for wide screens: thumbnail on the left, details on the right. */
@Composable
private fun VideoRow(v: VideoItem, onClick: () -> Unit, onChannel: (() -> Unit)?, onLong: () -> Unit) {
    Row(Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLong).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Box(Modifier.width(260.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp)).background(Surface2)) {
            AsyncImage(v.thumbnail, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            val badge = if (v.isLive) "● LIVE" else formatDuration(v.durationSec)
            if (badge.isNotEmpty()) Text(badge, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp)
                    .background(if (v.isLive) Color(0xFFE11D48) else Color(0xB3000000), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp))
            val pos = Store.position(v.url)
            if (pos > 0 && v.durationSec > 0) {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Color(0x40FFFFFF)))
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth((pos / 1000f / v.durationSec).coerceIn(0f, 1f)).height(3.dp).background(Color(0xFFEF4444)))
            }
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f).padding(top = 2.dp)) {
            Text(v.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically,
                modifier = if (onChannel != null) Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onChannel) else Modifier) {
                LetterAvatar(v.channel.ifBlank { "?" }, 22); Spacer(Modifier.width(8.dp))
                Text(v.channel, style = MaterialTheme.typography.bodySmall, color = TextDim, maxLines = 1)
            }
            Spacer(Modifier.height(4.dp))
            Text(listOfNotNull(if (v.views >= 0) formatCount(v.views) + " views" else null, v.shortDate()).joinToString("  ·  "),
                style = MaterialTheme.typography.bodySmall, color = TextDim, maxLines = 1)
        }
    }
}

/** Primary call-to-action with the brand gradient. */
@Composable
fun GradientButton(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(modifier.height(48.dp).clip(RoundedCornerShape(12.dp)).background(Fg)
        .clickable(onClick = onClick).padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        if (icon != null) { androidx.compose.material3.Icon(icon, null, tint = Bg, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(10.dp)) }
        Text(text, color = Bg, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    }
}

/** Quiet secondary action. */
@Composable
fun GhostButton(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(modifier.height(48.dp).clip(RoundedCornerShape(12.dp)).background(Surface2).clickable(onClick = onClick).padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        if (icon != null) { androidx.compose.material3.Icon(icon, null, tint = Fg, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(10.dp)) }
        Text(text, color = Fg, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    }
}

@Composable
fun ChannelRow(c: ChannelItem, onClick: () -> Unit, trailing: @Composable (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Avatar(c.avatar, 48, name = c.name)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(c.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (c.subscribers > 0) Text("${formatCount(c.subscribers)} subscribers", fontSize = 12.sp, color = TextDim)
        }
        trailing?.invoke()
    }
}

@Composable
fun SubscribeButton(c: ChannelItem, subscribed: Boolean) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val mod = Modifier.height(38.dp).clip(RoundedCornerShape(50))
    if (subscribed) {
        var menu by remember { mutableStateOf(false) }
        var confirm by remember { mutableStateOf(false) }
        var bell by remember(c.url) { mutableStateOf(Store.isNotify(c.url)) }
        val ask = androidx.activity.compose.rememberLauncherForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { ok ->
            if (!ok) android.widget.Toast.makeText(ctx, "Notifications are off for PureTube. Turn them on in Android settings to get alerts.", android.widget.Toast.LENGTH_LONG).show()
        }
        Box {
            Row(mod.background(Surface2).clickable { menu = true }.padding(start = 12.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.Icon(if (bell) androidx.compose.material.icons.Icons.Default.NotificationsActive else androidx.compose.material.icons.Icons.Default.NotificationsNone, null,
                    tint = if (bell) Accent else TextDim, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Subscribed", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = Fg)
                androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Default.ExpandMore, null, tint = TextDim, modifier = Modifier.size(18.dp))
            }
            androidx.compose.material3.DropdownMenu(menu, { menu = false }) {
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text(if (bell) "Notifications on" else "Notify me of new videos") },
                    leadingIcon = { androidx.compose.material3.Icon(if (bell) androidx.compose.material.icons.Icons.Default.NotificationsActive else androidx.compose.material.icons.Icons.Default.NotificationsNone, null) },
                    trailingIcon = { if (bell) androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Default.Check, null, tint = Accent) },
                    onClick = {
                        bell = !bell; Store.setNotify(c.url, bell); app.puretube.notify.NewVideos.schedule(ctx); menu = false
                        if (bell && android.os.Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(ctx,
                                android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                            ask.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                        android.widget.Toast.makeText(ctx, if (bell) "You'll be notified when ${c.name} posts (checked about every 30 minutes)" else "Notifications off for ${c.name}", android.widget.Toast.LENGTH_SHORT).show()
                    })
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text("Unsubscribe") },
                    leadingIcon = { androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Default.PersonRemove, null) },
                    onClick = { menu = false; confirm = true })
            }
        }
        if (confirm) androidx.compose.material3.AlertDialog(onDismissRequest = { confirm = false },
            title = { Text("Unsubscribe from ${c.name}?") },
            text = { Text("Their videos will no longer appear in your Following feed.") },
            confirmButton = { androidx.compose.material3.TextButton({ Store.unsubscribe(c.url); app.puretube.notify.NewVideos.schedule(ctx); confirm = false }) { Text("Unsubscribe") } },
            dismissButton = { androidx.compose.material3.TextButton({ confirm = false }) { Text("Cancel") } })
    } else {
      Box(mod.background(Fg).clickable {
        Store.subscribe(c)
        val who = Store.currentAccount()?.name ?: "this profile"
        android.widget.Toast.makeText(ctx, "Subscribed in PureTube ($who). New videos from ${c.name} will show on your Home feed. " +
            "This doesn't change your YouTube account.", android.widget.Toast.LENGTH_LONG).show()
      }.padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
        Text("Subscribe", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Bg)
      }
    }
}

@Composable
fun Centered(text: String, sub: String? = null) {
    Column(Modifier.fillMaxWidth().padding(40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
        if (sub != null) { Spacer(Modifier.height(6.dp)); Text(sub, color = TextDim, fontSize = 13.sp) }
    }
}

/** Rounded filter pill: white when selected, subtle when not. Never wraps. */
@Composable
fun PillChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val bg by androidx.compose.animation.animateColorAsState(if (selected) Fg else Surface2, androidx.compose.animation.core.tween(200), label = "pill")
    val fg by androidx.compose.animation.animateColorAsState(if (selected) Bg else Fg, androidx.compose.animation.core.tween(200), label = "pillText")
    Box(Modifier.height(34.dp).clip(RoundedCornerShape(8.dp)).background(bg)
        .clickable(onClick = onClick).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
        Text(label, maxLines = 1, softWrap = false, fontSize = 13.sp, fontWeight = FontWeight.Medium,
            color = fg)
    }
}


/** "Save to…": Watch later plus your own playlists, with a quick way to make a new one. */
@Composable
fun SaveToDialog(v: VideoItem, onDismiss: () -> Unit) {
    val mine by Store.myPlaylists.collectAsState()
    val later by Store.later.collectAsState()
    var creating by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = onDismiss, containerColor = Surface1,
        title = { Text("Save to…") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                @Composable fun row(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, checked: Boolean, toggle: () -> Unit) =
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = toggle).padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked, { toggle() }); Icon(icon, null, tint = TextDim, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp)); Text(label)
                    }
                row("Watch later", androidx.compose.material.icons.Icons.Filled.WatchLater, later.any { it.url == v.url }) { Store.toggleLater(v) }
                mine.forEach { p -> row("${p.name} (${p.videos.size})", androidx.compose.material.icons.Icons.Filled.PlaylistPlay,
                    p.videos.any { it.url == v.url }) { Store.togglePlaylistVideo(p.id, v) } }
                if (creating) {
                    OutlinedTextField(name, { name = it }, singleLine = true, placeholder = { Text("Playlist name") }, modifier = Modifier.fillMaxWidth())
                    TextButton(onClick = { if (name.isNotBlank()) { Store.createPlaylist(name, v); name = ""; creating = false } }) { Text("Create and save") }
                } else TextButton(onClick = { creating = true }) {
                    Icon(androidx.compose.material.icons.Icons.Filled.Add, null); Text(" New playlist")
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } })
}
