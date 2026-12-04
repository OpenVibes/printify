@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.openvibes.printify.ui

import android.content.ClipData
import androidx.activity.compose.BackHandler
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.MergeType
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Gesture
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openvibes.printify.ApiException
import com.openvibes.printify.ApiKey
import com.openvibes.printify.AppModel
import com.openvibes.printify.BuildConfig
import com.openvibes.printify.Job
import com.openvibes.printify.Overlay
import com.openvibes.printify.PFile
import com.openvibes.printify.Pickers
import com.openvibes.printify.Tab
import kotlinx.coroutines.launch

@Composable
fun Logo(size: Int) {
    Box(Modifier.size(size.dp).clip(RoundedCornerShape((size * 0.26).dp)).background(P.Ink), contentAlignment = Alignment.Center) {
        Icon(Icons.Outlined.Print, null, tint = P.Accent, modifier = Modifier.size((size * 0.58).dp))
    }
}

@Composable
fun Field(value: String, onChange: (String) -> Unit, label: String, keyboard: KeyboardType = KeyboardType.Text, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value, onChange, label = { Text(label) }, singleLine = true, modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp), keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = ImeAction.Next),
    )
}

// ================================================================== home

@Composable
fun HomeScreen(model: AppModel, pickers: Pickers) {
    val active = model.jobs.filter { it.isActive }
    val saved = model.jobs.filter { it.saved }.take(6)
    val recent = model.files.take(8)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp, 16.dp, 20.dp, 32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    val first = model.user?.name?.takeIf { model.authMode != "none" && !model.isDevice }?.split(" ")?.firstOrNull()
                    Text("Hi${first?.takeIf { it.isNotBlank() }?.let { ", $it" } ?: ""}", fontSize = 28.sp,
                        fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)
                    Hint("What are we printing today?")
                }
                Logo(40)
            }
        }
        item { PrinterCard(model) }
        model.busy?.let { b -> item { BusyRow(b) } }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuickAction("Photos", Icons.Outlined.Image, Modifier.weight(1f), pickers.photos)
                    QuickAction("PDF", Icons.Outlined.PictureAsPdf, Modifier.weight(1f), pickers.pdf)
                    QuickAction("Scan", Icons.Outlined.DocumentScanner, Modifier.weight(1f), pickers.camera)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuickAction("Text", Icons.Outlined.TextFields, Modifier.weight(1f)) { model.overlays.add(Overlay.Compose) }
                    QuickAction("Draw", Icons.Outlined.Gesture, Modifier.weight(1f)) { model.overlays.add(Overlay.Draw) }
                    QuickAction("Merge", Icons.Outlined.MergeType, Modifier.weight(1f)) { model.openMerge(emptyList()) }
                }
            }
        }
        if (active.isNotEmpty()) {
            item { SectionTitle("Printing now", Modifier.padding(top = 6.dp)) }
            items(active, key = { "a" + it.id }) { JobRow(model, it) }
        }
        if (saved.isNotEmpty()) {
            item { SectionTitle("Saved jobs", Modifier.padding(top = 6.dp)) }
            items(saved, key = { "s" + it.id }) { JobRow(model, it, compact = true) }
        }
        if (recent.isNotEmpty()) {
            item {
                Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle("Recent files", Modifier.weight(1f))
                    TextButton({ model.tab = Tab.Library }) { Text("See all", color = P.Accent) }
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    recent.take(4).forEach { f ->
                        FileTile(model, f, Modifier.weight(1f), showName = false)
                    }
                    repeat(4 - recent.take(4).size) { Spacer(Modifier.weight(1f)) }
                }
            }
        } else if (model.filesLoaded) {
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(20.dp)) {
                        Text("Nothing here yet", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                        Spacer(Modifier.height(4.dp))
                        Hint("Pick a photo or PDF above, or use Share → Printify from any app. Scan turns a camera photo into a clean page, Draw opens a whiteboard, and Merge joins PDFs and photos into one PDF. Everything can be printed, or saved to the phone as PDF or PNG.")
                    }
                }
            }
        }
    }
}

@Composable
fun PrinterCard(model: AppModel) {
    if (model.isDevice) {
        Card(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(52.dp).clip(RoundedCornerShape(14.dp)).background(P.OkSoft), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Print, null, tint = P.Ok, modifier = Modifier.size(28.dp))
                }
                HSpace(14)
                Column(Modifier.weight(1f)) {
                    Text("This phone's printers", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                    Text("Print opens Android's print dialog, with every printer this phone can reach.",
                        color = P.Muted, fontSize = 13.sp, lineHeight = 17.sp)
                }
            }
        }
        return
    }
    val s = model.printer
    val (fg, bg) = statusColor(s.state)
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(52.dp).clip(RoundedCornerShape(14.dp)).background(bg), contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.Print, null, tint = fg, modifier = Modifier.size(28.dp))
            }
            HSpace(14)
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(s.state)
                    HSpace(8)
                    Text(printerTitle(s), fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                }
                Text(
                    when (s.state) {
                        "online", "printing" -> s.label
                        "offline" -> "Turn it on or plug it in. Jobs wait and print when it's back."
                        else -> s.message
                    },
                    color = P.Muted, fontSize = 13.sp, lineHeight = 17.sp,
                )
            }
            if (s.myActiveJobs > 0) Pill("${s.myActiveJobs} waiting", fg, bg)
        }
    }
}

@Composable
fun BusyRow(text: String) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(text, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = P.Accent, trackColor = P.AccentSoft)
        }
    }
}

@Composable
fun QuickAction(label: String, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).background(P.Ink).clickable(onClick = onClick).padding(vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, tint = P.Paper, modifier = Modifier.size(26.dp))
        Spacer(Modifier.height(6.dp))
        Text(label, color = P.Paper, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

// ================================================================== library

@Composable
fun LibraryScreen(model: AppModel, pickers: Pickers) {
    var query by remember { mutableStateOf("") }
    // Selection, in tap order (that's the merge order).
    var selecting by remember { mutableStateOf(false) }
    val picked = remember { mutableStateListOf<String>() }
    var confirmDelete by remember { mutableStateOf(false) }
    val shown = model.files.filter { query.isBlank() || it.name.contains(query.trim(), true) }
    LaunchedEffect(Unit) { model.refreshFiles() }
    if (selecting) BackHandler { selecting = false; picked.clear() }
    fun toggle(f: PFile) { if (f.id in picked) picked.remove(f.id) else picked.add(f.id) }
    Column(Modifier.fillMaxSize()) {
    LazyVerticalGrid(
        GridCells.Adaptive(150.dp), Modifier.weight(1f).fillMaxWidth(),
        contentPadding = PaddingValues(20.dp, 16.dp, 20.dp, 32.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selecting) {
                    IconButton({ selecting = false; picked.clear() }) { Icon(Icons.Outlined.Close, "Stop selecting") }
                    Text(if (picked.isEmpty()) "Select files" else "${picked.size} selected", fontSize = 22.sp,
                        fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    TextButton({ picked.clear(); picked.addAll(shown.map { it.id }) }) { Text("All", color = P.Accent) }
                } else {
                    Text("Library", fontSize = 28.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    if (model.files.isNotEmpty()) TextButton({ selecting = true }) { Text("Select", color = P.Ink) }
                    IconButton(pickers.any) { Icon(Icons.Outlined.Add, "Add file") }
                }
            }
        }
        if (selecting) item(span = { GridItemSpan(maxLineSpan) }) {
            Hint("Tap files in the order you want them merged.")
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            OutlinedTextField(query, { query = it }, placeholder = { Text("Search files") }, singleLine = true,
                leadingIcon = { Icon(Icons.Outlined.Search, null) }, shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth())
        }
        model.busy?.let { b -> item(span = { GridItemSpan(maxLineSpan) }) { BusyRow(b) } }
        if (model.filesLoaded && shown.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Hint(if (query.isBlank()) "Your uploaded photos and PDFs appear here. Edit and print them again any time." else "No files match “$query”.",
                    Modifier.padding(top = 24.dp))
            }
        }
        items(shown, key = { it.id }) { f ->
            FileTile(model, f, Modifier, showName = true, menu = true,
                selected = if (selecting) f.id in picked else null, onSelect = { toggle(f) },
                onStartSelect = { selecting = true; picked.clear(); picked.add(f.id) })
        }
    }
    if (selecting) {
        Row(Modifier.fillMaxWidth().background(P.Surface).padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton({ confirmDelete = true }, enabled = picked.isNotEmpty(), shape = RoundedCornerShape(14.dp),
                modifier = Modifier.height(50.dp)) {
                Icon(Icons.Outlined.Delete, null, Modifier.size(18.dp)); HSpace(6); Text("Delete")
            }
            Button({
                val chosen = picked.mapNotNull { id -> model.files.firstOrNull { it.id == id } }
                selecting = false; picked.clear()
                model.openMerge(chosen)
            }, enabled = picked.isNotEmpty(), shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f).height(50.dp),
                colors = ButtonDefaults.buttonColors(containerColor = P.Accent)) {
                Icon(Icons.Outlined.MergeType, null, Modifier.size(18.dp)); HSpace(6)
                Text(if (picked.size > 1) "Merge ${picked.size} into one PDF" else "Merge…")
            }
        }
    }
    }
    if (confirmDelete) {
        AlertDialog(onDismissRequest = { confirmDelete = false }, title = { Text("Delete ${picked.size} file${if (picked.size == 1) "" else "s"}?") },
            text = { Text("They're removed from the server. Past jobs can still be reprinted.") },
            confirmButton = { TextButton({
                confirmDelete = false
                picked.mapNotNull { id -> model.files.firstOrNull { it.id == id } }.forEach { model.deleteFile(it) }
                picked.clear(); selecting = false
            }) { Text("Delete", color = Color(0xFFC0392B)) } },
            dismissButton = { TextButton({ confirmDelete = false }) { Text("Cancel") } })
    }
}

@Composable
fun FileTile(
    model: AppModel, f: PFile, modifier: Modifier, showName: Boolean, menu: Boolean = false,
    selected: Boolean? = null, onSelect: (() -> Unit)? = null, onStartSelect: (() -> Unit)? = null,
) {
    var open by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    Column(if (selected != null) modifier.clip(RoundedCornerShape(14.dp)).clickable { onSelect?.invoke() } else modifier) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(0.77f).clip(RoundedCornerShape(14.dp)).background(Color.White)
                .border(1.dp, P.Line, RoundedCornerShape(14.dp))
                .then(if (selected == true) Modifier.border(3.dp, P.Accent, RoundedCornerShape(14.dp)) else Modifier)
                .combinedClickable(
                    onClick = { if (selected != null) onSelect?.invoke() else model.overlays.add(Overlay.Editor(f)) },
                    onLongClick = { if (selected != null) onSelect?.invoke() else if (menu) open = true },
                ),
        ) {
            RemoteImage(model, model.api.thumbPath(f.id), Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Fit)
            if (f.pageCount > 1) Pill("${f.pageCount} pages", P.Paper, P.Ink.copy(alpha = 0.8f), Modifier.align(Alignment.BottomEnd).padding(6.dp))
            if (selected != null) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(8.dp).size(24.dp).clip(CircleShape)
                        .background(if (selected) P.Accent else Color.White).border(1.5.dp, if (selected) P.Accent else P.Off, CircleShape),
                    contentAlignment = Alignment.Center,
                ) { if (selected) Icon(Icons.Outlined.Check, null, tint = Color.White, modifier = Modifier.size(16.dp)) }
            }
            DropdownMenu(open, { open = false }) {
                DropdownMenuItem({ Text("Edit & print") }, { open = false; model.overlays.add(Overlay.Editor(f)) }, leadingIcon = { Icon(Icons.Outlined.Print, null) })
                DropdownMenuItem({ Text("Save to phone") }, { open = false; model.downloadOriginal(f, share = false) }, leadingIcon = { Icon(Icons.Outlined.Download, null) })
                DropdownMenuItem({ Text("Share…") }, { open = false; model.downloadOriginal(f, share = true) }, leadingIcon = { Icon(Icons.Outlined.Share, null) })
                DropdownMenuItem({ Text("Merge with others…") }, { open = false; model.openMerge(listOf(f)) }, leadingIcon = { Icon(Icons.Outlined.MergeType, null) })
                if (onStartSelect != null) DropdownMenuItem({ Text("Select") }, { open = false; onStartSelect() }, leadingIcon = { Icon(Icons.Outlined.CheckCircle, null) })
                DropdownMenuItem({ Text("Rename") }, { open = false; rename = true }, leadingIcon = { Icon(Icons.Outlined.Edit, null) })
                DropdownMenuItem({ Text("Delete") }, { open = false; confirmDelete = true }, leadingIcon = { Icon(Icons.Outlined.Delete, null) })
            }
        }
        if (showName) {
            Spacer(Modifier.height(6.dp))
            Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium, fontSize = 14.sp)
            Text("${if (f.isPdf) "PDF" else "Photo"} · ${sizeLabel(f.size)} · ${ago(f.createdAt)}", color = P.Muted, fontSize = 12.sp, maxLines = 1)
        }
    }
    if (rename) {
        var name by remember { mutableStateOf(f.name) }
        AlertDialog(onDismissRequest = { rename = false }, title = { Text("Rename") },
            text = { Field(name, { name = it }, "Name") },
            confirmButton = { TextButton({ rename = false; if (name.isNotBlank()) model.renameFile(f, name.trim()) }) { Text("Save") } },
            dismissButton = { TextButton({ rename = false }) { Text("Cancel") } })
    }
    if (confirmDelete) {
        AlertDialog(onDismissRequest = { confirmDelete = false }, title = { Text("Delete ${f.name}?") },
            text = { Text("It's removed from the server. Past jobs can still be reprinted.") },
            confirmButton = { TextButton({ confirmDelete = false; model.deleteFile(f) }) { Text("Delete", color = Color(0xFFC0392B)) } },
            dismissButton = { TextButton({ confirmDelete = false }) { Text("Cancel") } })
    }
}

// ================================================================== jobs

@Composable
fun JobsScreen(model: AppModel) {
    var savedOnly by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { model.refreshJobs() }
    val shown = model.jobs.filter { !savedOnly || it.saved }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp, 16.dp, 20.dp, 32.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Jobs", fontSize = 28.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                val scope = rememberCoroutineScope()
                IconButton({ scope.launch { model.refreshJobs() } }) { Icon(Icons.Outlined.Refresh, "Refresh") }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("All", !savedOnly) { savedOnly = false }
                Chip("Saved", savedOnly) { savedOnly = true }
            }
        }
        item { PrinterCard(model) }
        if (model.jobsLoaded && shown.isEmpty()) {
            item { Hint(if (savedOnly) "Star a job to keep it here for one-tap reprints." else "Jobs you print show up here.", Modifier.padding(top = 20.dp)) }
        }
        items(shown, key = { it.id }) { JobRow(model, it) }
    }
}

@Composable
fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(selected, onClick, label = { Text(label) }, shape = RoundedCornerShape(50),
        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = P.Ink, selectedLabelColor = P.Paper,
            containerColor = P.Surface))
}

@Composable
fun JobRow(model: AppModel, j: Job, compact: Boolean = false) {
    var menu by remember { mutableStateOf(false) }
    val (fg, bg) = jobColors(j.status)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.clickable { menu = true }.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(46.dp).clip(RoundedCornerShape(10.dp)).background(Color.White).border(1.dp, P.Line, RoundedCornerShape(10.dp))) {
                    j.fileId?.let { RemoteImage(model, model.api.thumbPath(it), Modifier.fillMaxSize()) }
                }
                HSpace(12)
                Column(Modifier.weight(1f)) {
                    Text(j.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                    val sheets = j.sheets * j.copies
                    Text("${j.summary} · $sheets sheet${if (sheets == 1) "" else "s"} · ${ago(j.createdAt)}" +
                        if (j.source == "mcp") " · AI" else "", color = P.Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton({ model.toggleSaved(j) }) {
                    Icon(if (j.saved) Icons.Outlined.Star else Icons.Outlined.StarBorder, "Save", tint = if (j.saved) P.Accent else P.Muted)
                }
            }
            if (!compact || j.isActive) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Pill(jobStatusLabel(j), fg, bg)
                    HSpace(8)
                    if (j.message.isNotBlank() && j.status != "done" && j.status != "cancelled")
                        Text(j.message, color = P.Muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    else Spacer(Modifier.weight(1f))
                    if (j.isActive) TextButton({ model.cancel(j) }) { Text("Cancel", color = P.Accent) }
                    else TextButton({ model.reprint(j) }) { Text("Print again", color = P.Ink) }
                }
                if (j.status == "printing") {
                    Spacer(Modifier.height(4.dp))
                    LinearProgressIndicator(Modifier.fillMaxWidth().height(3.dp), color = P.Accent, trackColor = P.AccentSoft)
                }
            }
        }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text("Print again") }, { menu = false; model.reprint(j) }, leadingIcon = { Icon(Icons.Outlined.Print, null) })
            if (j.fileId != null) DropdownMenuItem({ Text("Edit settings & print") }, { menu = false; model.editJob(j) }, leadingIcon = { Icon(Icons.Outlined.Edit, null) })
            DropdownMenuItem({ Text(if (j.saved) "Remove from saved" else "Save job") }, { menu = false; model.toggleSaved(j) },
                leadingIcon = { Icon(if (j.saved) Icons.Outlined.StarBorder else Icons.Outlined.Star, null) })
            HorizontalDivider()
            DropdownMenuItem({ Text("Save PDF to phone") }, { menu = false; model.downloadJob(j, share = false) },
                leadingIcon = { Icon(Icons.Outlined.Download, null) })
            DropdownMenuItem({ Text("Share PDF…") }, { menu = false; model.downloadJob(j, share = true) },
                leadingIcon = { Icon(Icons.Outlined.Share, null) })
            HorizontalDivider()
            if (j.isActive) DropdownMenuItem({ Text("Cancel") }, { menu = false; model.cancel(j) }, leadingIcon = { Icon(Icons.Outlined.Close, null) })
            else DropdownMenuItem({ Text("Delete") }, { menu = false; model.deleteJob(j) }, leadingIcon = { Icon(Icons.Outlined.Delete, null) })
        }
    }
}

// ================================================================== settings

@Composable
fun SettingsScreen(model: AppModel) {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val keys = remember { mutableStateListOf<ApiKey>() }
    var newKey by remember { mutableStateOf<String?>(null) }
    var makeKey by remember { mutableStateOf(false) }
    var changePw by remember { mutableStateOf(false) }
    val accounts = !model.isDevice && model.authMode != "none"
    LaunchedEffect(accounts) { if (accounts) model.guard { model.api.keys() }?.let { keys.clear(); keys.addAll(it) } }

    fun copy(text: String, what: String) {
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(what, text))
        model.say("Copied $what")
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp, 16.dp, 20.dp, 32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Settings", fontSize = 28.sp, fontWeight = FontWeight.Bold)

        val changeSetup = @Composable {
            OutlinedButton({ model.changeSetup() }, shape = RoundedCornerShape(12.dp)) {
                Icon(Icons.Outlined.SwapHoriz, null, Modifier.size(18.dp)); HSpace(6); Text("Change setup")
            }
        }
        when {
            model.isDevice -> Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp)) {
                    SectionTitle("Printing")
                    Spacer(Modifier.height(8.dp))
                    Text("This phone's printers", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                    Spacer(Modifier.height(4.dp))
                    Hint("Print opens Android's print dialog. It lists the printers this phone can reach: most Wi-Fi printers " +
                        "work through the built-in print service, and others need their maker's print plug-in from the Play Store. " +
                        "Copies, two-sided printing and colour are chosen there. Your files stay on this phone.")
                    Row(Modifier.fillMaxWidth().clickable { model.useDeviceColor(!model.deviceColor) }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Black-and-white printer", fontWeight = FontWeight.Medium)
                            Hint("Show previews in grey, the way they will print.")
                        }
                        androidx.compose.material3.Switch(!model.deviceColor, { model.useDeviceColor(!it) },
                            colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = P.Accent))
                    }
                    var used by remember { mutableStateOf<Long?>(null) }
                    LaunchedEffect(model.files) { used = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { model.device.usage() } }
                    used?.let { Hint("Library uses ${sizeLabel(it)} of this phone's storage.") }
                    Spacer(Modifier.height(12.dp))
                    changeSetup()
                }
            }
            !accounts -> Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp)) {
                    SectionTitle("Server")
                    Spacer(Modifier.height(8.dp))
                    Text("No sign-in", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                    Hint("Server: ${model.server}")
                    Spacer(Modifier.height(4.dp))
                    Hint("This server has no accounts: everyone who can reach it shares one library.")
                    Spacer(Modifier.height(12.dp))
                    changeSetup()
                }
            }
            else -> Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp)) {
                    SectionTitle("Account")
                    Spacer(Modifier.height(8.dp))
                    Text(model.user?.name ?: "", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                    Text(model.user?.email ?: "", color = P.Muted)
                    Spacer(Modifier.height(4.dp))
                    Hint("Server: ${model.server}")
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton({ changePw = true }, shape = RoundedCornerShape(12.dp)) {
                            Icon(Icons.Outlined.Lock, null, Modifier.size(18.dp)); HSpace(6); Text("Password")
                        }
                        OutlinedButton({ model.signOut() }, shape = RoundedCornerShape(12.dp)) {
                            Icon(Icons.AutoMirrored.Outlined.Logout, null, Modifier.size(18.dp)); HSpace(6); Text("Sign out")
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    changeSetup()
                }
            }
        }

        if (!model.isDevice) Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.AutoAwesome, null, tint = P.Accent)
                    HSpace(8)
                    SectionTitle("AI access (MCP)", Modifier.weight(1f))
                }
                Spacer(Modifier.height(8.dp))
                Hint(if (accounts) "Let an AI assistant like Claude print for you: it can check the printer, add files, preview and send jobs to your account. Create a key, then add the server to the assistant."
                else "Let an AI assistant like Claude print for you: it can check the printer, add files, preview and send jobs. This server has no sign-in, so the assistant needs only this address.")
                Spacer(Modifier.height(12.dp))
                val mcpUrl = model.server.trimEnd('/') + "/mcp"
                Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(P.Ink).clickable { copy(mcpUrl, "MCP address") }.padding(12.dp)) {
                    Text(mcpUrl, color = P.Paper, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                }
                Spacer(Modifier.height(10.dp))
                if (accounts) keys.forEach { k ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Key, null, tint = P.Muted, modifier = Modifier.size(18.dp))
                        HSpace(10)
                        Column(Modifier.weight(1f)) {
                            Text(k.name, fontWeight = FontWeight.Medium)
                            Text("${k.prefix}… · " + (k.lastUsedAt?.let { "used " + ago(it) } ?: "never used"), color = P.Muted, fontSize = 12.sp)
                        }
                        IconButton({ scope.launch { model.guard { model.api.deleteKey(k.id) }?.let { keys.remove(k) } } }) {
                            Icon(Icons.Outlined.Delete, "Revoke", tint = P.Muted)
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                if (accounts) Button({ makeKey = true }, shape = RoundedCornerShape(12.dp)) {
                    Icon(Icons.Outlined.Add, null, Modifier.size(18.dp)); HSpace(6); Text("Create key")
                }
            }
        }

        if (!model.isDevice) Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp)) {
                SectionTitle("Printer")
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(model.printer.state); HSpace(8)
                    Text("${model.printer.label}: ${printerTitle(model.printer)}", fontWeight = FontWeight.Medium)
                }
                Spacer(Modifier.height(4.dp))
                val p = model.printer
                Hint((if (p.color) "Prints in colour" else "Prints in black and white") + when (p.duplex) {
                    "auto" -> ", two-sided by itself."
                    "manual" -> ". Two-sided printing is manual: it prints one side, then you put the stack back in for the other."
                    else -> ", one side only."
                })
            }
        }
        Hint("Printify ${BuildConfig.VERSION_NAME}", Modifier.align(Alignment.CenterHorizontally))
    }

    if (makeKey) {
        var name by remember { mutableStateOf("Claude") }
        AlertDialog(onDismissRequest = { makeKey = false }, title = { Text("New AI key") },
            text = { Field(name, { name = it }, "Name (who will use it)") },
            confirmButton = {
                TextButton({
                    makeKey = false
                    scope.launch {
                        model.guard { model.api.createKey(name.ifBlank { "AI assistant" }) }?.let { (raw, k) -> keys.add(0, k); newKey = raw }
                    }
                }) { Text("Create") }
            },
            dismissButton = { TextButton({ makeKey = false }) { Text("Cancel") } })
    }
    newKey?.let { raw ->
        val cmd = "claude mcp add --transport http printify ${model.server.trimEnd('/')}/mcp --header \"Authorization: Bearer $raw\""
        AlertDialog(onDismissRequest = { newKey = null }, title = { Text("Your key") },
            text = {
                Column {
                    Hint("Copy it now. It isn't shown again.")
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(P.Ink).padding(12.dp)) {
                        Text(raw, color = P.Paper, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    }
                    Spacer(Modifier.height(10.dp))
                    Hint("For Claude Code, the command is copied with the key included.")
                }
            },
            confirmButton = { TextButton({ copy(raw, "key") }) { Icon(Icons.Outlined.ContentCopy, null, Modifier.size(16.dp)); HSpace(4); Text("Key") } },
            dismissButton = { TextButton({ copy(cmd, "Claude Code command") }) { Text("Claude Code command") } })
    }
    if (changePw) {
        var cur by remember { mutableStateOf("") }
        var new by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { changePw = false }, title = { Text("Change password") },
            text = {
                Column {
                    OutlinedTextField(cur, { cur = it }, label = { Text("Current password") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(new, { new = it }, label = { Text("New password (8+ characters)") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton({
                    scope.launch {
                        model.guard { model.api.changePassword(cur, new) }?.let { changePw = false; model.say("Password changed. Other devices were signed out.") }
                    }
                }) { Text("Change") }
            },
            dismissButton = { TextButton({ changePw = false }) { Text("Cancel") } })
    }
}

// ================================================================== compose text

@Composable
fun ComposeTextScreen(model: AppModel) {
    val pending = remember { model.pendingText.also { model.pendingText = null } }
    var title by remember { mutableStateOf(pending?.first ?: "") }
    var text by remember { mutableStateOf(pending?.second ?: "") }
    var size by remember { mutableStateOf(12f) }
    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ model.closeOverlay() }) { Icon(Icons.Outlined.ArrowBack, "Back") }
            Text("Write something", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Button({ model.createText(title, text, size) { model.closeOverlay() } },
                enabled = (title.isNotBlank() || text.isNotBlank()) && model.busy == null,
                shape = RoundedCornerShape(12.dp), modifier = Modifier.padding(end = 8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = P.Accent)) { Text("Next") }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            OutlinedTextField(title, { title = it }, placeholder = { Text("Title (optional)") }, singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold),
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp))
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(text, { text = it }, placeholder = { Text("Notes, a list, a letter…\n\n# Heading\n- bullet") },
                modifier = Modifier.fillMaxWidth().height(380.dp), shape = RoundedCornerShape(14.dp))
            Spacer(Modifier.height(14.dp))
            Text("Text size: ${size.toInt()} pt", fontWeight = FontWeight.Medium)
            Slider(size, { size = it }, valueRange = 8f..28f, steps = 19,
                colors = SliderDefaults.colors(thumbColor = P.Accent, activeTrackColor = P.Accent))
            Hint("Use # for headings and - for bullet points. You'll see a preview before printing.")
            Spacer(Modifier.height(24.dp))
        }
    }
}

