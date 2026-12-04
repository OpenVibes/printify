package com.openvibes.printify.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.systemGestureExclusion
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.RotateLeft
import androidx.compose.material.icons.automirrored.outlined.RotateRight
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.LibraryAdd
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openvibes.printify.ApiException
import com.openvibes.printify.AppModel
import com.openvibes.printify.Crop
import com.openvibes.printify.Format
import com.openvibes.printify.PFile
import com.openvibes.printify.Overlay
import com.openvibes.printify.PrintSettings
import com.openvibes.printify.Tab
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class Panel(val label: String) { Edit("Edit"), Layout("Layout"), Print("Print") }

@Composable
fun EditorScreen(model: AppModel, o: Overlay.Editor) {
    val file = o.file
    var s by remember(file.id) { mutableStateOf(o.initial ?: PrintSettings()) }
    var title by remember(file.id) { mutableStateOf(o.title.ifBlank { file.name.substringBeforeLast('.') }) }
    var save by remember(file.id) { mutableStateOf(o.saved) }
    var panel by remember { mutableStateOf(Panel.Edit) }
    var sheet by remember { mutableIntStateOf(1) }
    var sheets by remember { mutableIntStateOf(1) }
    var previewError by remember { mutableStateOf<String?>(null) }
    var cropping by remember { mutableStateOf(false) }
    var pickingPages by remember { mutableStateOf(false) }
    var printing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // Wait for the user to stop dragging a slider before asking the server.
    var shown by remember(file.id) { mutableStateOf(s) }
    LaunchedEffect(s) { delay(350); shown = s }
    val widthPx = with(LocalDensity.current) { (LocalConfiguration.current.screenWidthDp.dp).toPx() }.toInt().coerceIn(400, 1400)
    val previewPath = model.api.previewPath(file.id, shown, sheet, widthPx)

    if (pickingPages) {
        BackHandler { pickingPages = false }
        PageGrid(model, file, s.pages) { s = s.copy(pages = it); sheet = 1; pickingPages = false }
        return
    }

    if (cropping) {
        BackHandler { cropping = false }
        val firstPage = firstSelectedPage(s.pages, file.pageCount)
        CropEditor(model, model.api.pagePath(file.id, firstPage, 1400), s.crop,
            onCancel = { cropping = false }, onDone = { s = s.copy(crop = it); cropping = false })
        return
    }

    Column(Modifier.fillMaxSize()) {
        // ---------------------------------------------------------- top bar
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ model.closeOverlay() }) { Icon(Icons.Outlined.ArrowBack, "Back") }
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val kind = when {
                    file.source == "photos" -> "${file.pageCount} photos"
                    file.name.startsWith("Drawing ") -> "Drawing"
                    file.isPdf -> "${file.pageCount} page PDF"
                    else -> "Photo"
                }
                Text("$kind · $sheets sheet${if (sheets == 1) "" else "s"}",
                    color = P.Muted, fontSize = 12.sp)
            }
            if (!model.isDevice) IconButton({ save = !save; model.say(if (save) "Will be kept in Saved jobs" else "Won't be saved") }) {
                Icon(if (save) Icons.Outlined.Star else Icons.Outlined.StarBorder, "Save job", tint = if (save) P.Accent else P.Muted)
            }
        }

        // ---------------------------------------------------------- preview
        Box(Modifier.weight(1f).fillMaxWidth().background(Color(0xFFE9E4D9)), contentAlignment = Alignment.Center) {
            RemoteImage(
                model, previewPath,
                Modifier.fillMaxSize().padding(18.dp),
                contentScale = ContentScale.Fit, keepPrevious = true, paper = true,
                onHeaders = { h ->
                    previewError = null
                    h["x-sheets"]?.toIntOrNull()?.let { n -> sheets = n; if (sheet > n) sheet = n }
                },
                onError = { previewError = it },
            )
            model.busy?.let { b ->
                Row(Modifier.align(Alignment.TopCenter).padding(12.dp).clip(RoundedCornerShape(50)).background(P.Ink.copy(alpha = 0.88f))
                    .padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(14.dp), color = P.Paper, strokeWidth = 2.dp)
                    HSpace(8)
                    Text(b, color = P.Paper, fontSize = 13.sp)
                }
            }
            previewError?.let {
                Text(it, color = Color.White, fontSize = 13.sp, modifier = Modifier.align(Alignment.TopCenter).padding(12.dp)
                    .clip(RoundedCornerShape(10.dp)).background(Color(0xCCC0392B)).padding(horizontal = 12.dp, vertical = 8.dp))
            }
            if (sheets > 1) {
                Row(Modifier.align(Alignment.BottomCenter).padding(10.dp).clip(RoundedCornerShape(50)).background(P.Ink.copy(alpha = 0.85f)),
                    verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ if (sheet > 1) sheet-- }, enabled = sheet > 1) { Icon(Icons.Outlined.ChevronLeft, "Previous", tint = P.Paper) }
                    Text("Sheet $sheet of $sheets", color = P.Paper, fontSize = 13.sp)
                    IconButton({ if (sheet < sheets) sheet++ }, enabled = sheet < sheets) { Icon(Icons.Outlined.ChevronRight, "Next", tint = P.Paper) }
                }
            }
        }

        if (file.pageCount > 1) {
            PageStrip(model, file, s.pages, { s = s.copy(pages = it); sheet = 1 }, onOpenGrid = { pickingPages = true })
        }

        // ---------------------------------------------------------- controls
        Column(Modifier.fillMaxWidth().background(P.Surface)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // Copies, two-sided and quality are chosen in Android's print dialog on this phone's printers.
                Panel.entries.filter { it != Panel.Print || !model.isDevice }.forEach { p -> Seg(p.label, panel == p, Modifier.weight(1f)) { panel = p } }
            }
            Column(Modifier.fillMaxWidth().heightIn(max = if (file.pageCount > 1) 190.dp else 250.dp)
                .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                when (panel) {
                    Panel.Edit -> EditPanel(s, { s = it }, onCrop = { cropping = true }, color = model.printsColor)
                    Panel.Layout -> LayoutPanel(s, { s = it }, file.pageCount)
                    Panel.Print -> PrintPanel(s, { s = it }, title, { title = it }, save, { save = it }, model.printer.duplex)
                }
                Spacer(Modifier.height(10.dp))
            }
            Row(Modifier.fillMaxWidth().padding(16.dp, 8.dp, 16.dp, 14.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!model.isDevice) {
                    Stepper(s.copies, { s = s.copy(copies = it) })
                    HSpace(10)
                }
                SaveButton(model, file, s, sheets, enabled = previewError == null)
                HSpace(10)
                val st = model.printer
                val activity = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
                Button(
                    onClick = {
                        if (model.isDevice) {
                            activity?.let { model.printOnDevice(it, file, s, title) }
                            return@Button
                        }
                        printing = true
                        scope.launch {
                            val j = model.print(file, s, title, save)
                            printing = false
                            if (j != null) { model.closeOverlay(); model.tab = Tab.Jobs }
                        }
                    },
                    enabled = !printing && previewError == null && (!model.isDevice || model.busy == null),
                    modifier = Modifier.weight(1f).height(54.dp), shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = P.Accent),
                ) {
                    if (printing) CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
                    else {
                        Icon(Icons.Outlined.Print, null)
                        HSpace(8)
                        val total = sheets * s.copies
                        Text(when {
                            model.isDevice -> "Print…"
                            st.online -> "Print $total sheet${if (total == 1) "" else "s"}"
                            else -> "Queue $total sheet${if (total == 1) "" else "s"}"
                        }, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            if (!model.isDevice && !model.printer.online) {
                Row(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(model.printer.state, 8); HSpace(6)
                    Hint("${printerTitle(model.printer)}. The job will wait and print when it's back.")
                }
            }
        }
    }
}

/** Save / share the edited file as PDF or images, or keep an edited copy in the library. */
@Composable
private fun SaveButton(model: AppModel, file: PFile, s: PrintSettings, sheets: Int, enabled: Boolean) {
    var menu by remember { mutableStateOf(false) }
    var keep by remember { mutableStateOf(false) }
    val edited = s.hasEdits || s.pages.isNotBlank() || s.nup != 1
    Box {
        Column(
            Modifier.size(54.dp).clip(RoundedCornerShape(14.dp)).border(1.dp, P.Line, RoundedCornerShape(14.dp))
                .clickable(enabled = enabled && model.busy == null) { menu = true },
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
        ) {
            Icon(Icons.Outlined.SaveAlt, "Save or share", Modifier.size(22.dp), tint = if (enabled) P.Ink else P.Off)
            Text("Save", fontSize = 11.sp, color = if (enabled) P.Ink else P.Off)
        }
        DropdownMenu(menu, { menu = false }) {
            Text("With your edits, in colour", color = P.Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            DropdownMenuItem({ Text("Save as PDF") }, { menu = false; model.exportEdited(file, s, Format.Pdf, share = false) },
                leadingIcon = { Icon(Icons.Outlined.PictureAsPdf, null) })
            DropdownMenuItem({ Text(if (sheets > 1) "Save as $sheets PNG images" else "Save as PNG image") },
                { menu = false; model.exportEdited(file, s, Format.Png, share = false) }, leadingIcon = { Icon(Icons.Outlined.Image, null) })
            DropdownMenuItem({ Text("Share PDF…") }, { menu = false; model.exportEdited(file, s, Format.Pdf, share = true) },
                leadingIcon = { Icon(Icons.Outlined.Share, null) })
            DropdownMenuItem({ Text(if (sheets > 1) "Share as images…" else "Share as image…") },
                { menu = false; model.exportEdited(file, s, Format.Png, share = true) }, leadingIcon = { Icon(Icons.Outlined.Share, null) })
            HorizontalDivider()
            DropdownMenuItem({ Text("Keep edited copy in Library") }, { menu = false; keep = true }, enabled = edited,
                leadingIcon = { Icon(Icons.Outlined.LibraryAdd, null) })
            DropdownMenuItem({ Text("Download original") }, { menu = false; model.downloadOriginal(file, share = false) },
                leadingIcon = { Icon(Icons.Outlined.Download, null) })
        }
    }
    if (keep) {
        var name by remember { mutableStateOf(file.name.substringBeforeLast('.') + " (edited)") }
        AlertDialog(onDismissRequest = { keep = false }, title = { Text("Keep an edited copy") },
            text = {
                Column {
                    Hint("A new PDF with these pages and edits, in colour. The original stays as it is.")
                    Spacer(Modifier.height(12.dp))
                    Field(name, { name = it }, "Name")
                }
            },
            confirmButton = { TextButton({ keep = false; model.saveEditedCopy(file, s, name.trim()) }) { Text("Save") } },
            dismissButton = { TextButton({ keep = false }) { Text("Cancel") } })
    }
}

private fun firstSelectedPage(spec: String, n: Int): Int {
    val m = Regex("^\\s*(\\d+)").find(spec) ?: return 1
    return m.groupValues[1].toIntOrNull()?.coerceIn(1, n) ?: 1
}

// ================================================================== panels

@Composable
private fun EditPanel(s: PrintSettings, set: (PrintSettings) -> Unit, onCrop: () -> Unit, color: Boolean) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onCrop, shape = RoundedCornerShape(12.dp)) {
            Icon(Icons.Outlined.Crop, null, Modifier.size(18.dp)); HSpace(6); Text(if (s.crop.isEmpty) "Crop" else "Cropped")
        }
        OutlinedButton({ set(s.copy(rotate = (s.rotate + 270) % 360)) }, shape = RoundedCornerShape(12.dp)) {
            Icon(Icons.AutoMirrored.Outlined.RotateLeft, "Rotate left", Modifier.size(18.dp))
        }
        OutlinedButton({ set(s.copy(rotate = (s.rotate + 90) % 360)) }, shape = RoundedCornerShape(12.dp)) {
            Icon(Icons.AutoMirrored.Outlined.RotateRight, "Rotate right", Modifier.size(18.dp))
        }
        Spacer(Modifier.weight(1f))
        if (s.hasEdits) IconButton({
            set(s.copy(crop = Crop(), rotate = 0, filter = "none", brightness = 0, contrast = 0, sharpen = false, invert = false))
        }) { Icon(Icons.Outlined.RestartAlt, "Reset edits") }
    }
    Spacer(Modifier.height(10.dp))
    Label("Look")
    ChipRow(listOf("none" to "Original", "document" to "Document", "bw" to "Black & white", "photo" to "Photo"), s.filter) { set(s.copy(filter = it)) }
    Hint(when (s.filter) {
        "document" -> "Cleans up phone photos of paper: white background, dark text, no shadows."
        "bw" -> "Pure black and white. Move Threshold to keep more or less ink."
        "photo" -> "Stretches contrast and sharpens for photos."
        else -> if (color) "Prints as it is." else "Prints as it is, in grey."
    })
    Spacer(Modifier.height(8.dp))
    LabeledSlider("Brightness", s.brightness, -100..100) { set(s.copy(brightness = it)) }
    LabeledSlider("Contrast", s.contrast, -100..100) { set(s.copy(contrast = it)) }
    if (s.filter == "bw") LabeledSlider("Threshold", s.threshold, 1..254, center = 160) { set(s.copy(threshold = it)) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Toggle("Sharpen", s.sharpen) { set(s.copy(sharpen = it)) }
        Toggle("Invert", s.invert) { set(s.copy(invert = it)) }
    }
}

@Composable
private fun LayoutPanel(s: PrintSettings, set: (PrintSettings) -> Unit, pageCount: Int) {
    Label("Paper")
    ChipRow(listOf("A4", "A5", "B5", "Letter", "Legal").map { it to it }, s.paper) { set(s.copy(paper = it)) }
    Label("Orientation")
    ChipRow(listOf("auto" to "Auto", "portrait" to "Portrait", "landscape" to "Landscape"), s.orientation) { set(s.copy(orientation = it)) }
    Label("Size")
    ChipRow(listOf("fit" to "Fit page", "fill" to "Fill page", "actual" to "Actual size"), s.fit) { set(s.copy(fit = it)) }
    Label("Pages per sheet")
    ChipRow(listOf("1" to "1", "2" to "2", "4" to "4"), s.nup.toString()) { set(s.copy(nup = it.toInt())) }
    LabeledSlider("Margin (mm)", s.marginMm.roundToInt(), 0..20, center = 5) { set(s.copy(marginMm = it.toFloat())) }
    if (pageCount > 1) {
        Label("Page ranges")
        OutlinedTextField(s.pages, { set(s.copy(pages = it.trim())) }, singleLine = true,
            placeholder = { Text("All $pageCount pages, or e.g. 1-3,5") }, modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
    }
}

@Composable
private fun PrintPanel(
    s: PrintSettings, set: (PrintSettings) -> Unit,
    title: String, setTitle: (String) -> Unit, save: Boolean, setSave: (Boolean) -> Unit, duplex: String,
) {
    Label("Job name")
    OutlinedTextField(title, setTitle, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp))
    Spacer(Modifier.height(6.dp))
    when (duplex) {
        "auto" -> SwitchRow("Two-sided", "Prints on both sides of the paper.", s.manualDuplex) { set(s.copy(manualDuplex = it)) }
        "manual" -> SwitchRow("Two-sided (manual)", "Prints one side first, then you put the stack back in for the other.", s.manualDuplex) { set(s.copy(manualDuplex = it)) }
    }
    SwitchRow("Draft quality", "Lighter print that uses less ink or toner. Good for drafts.", s.tonerSave) { set(s.copy(tonerSave = it)) }
    SwitchRow("Keep in Saved jobs", "Reprint later in one tap.", save, setSave)
}

// ================================================================== bits

@Composable
private fun Seg(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier.clip(RoundedCornerShape(12.dp)).background(if (selected) P.Ink else Color(0xFFEDE8DD)).clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, color = if (selected) P.Paper else P.Ink, fontWeight = FontWeight.SemiBold, fontSize = 14.sp) }
}

@Composable
private fun Label(text: String) {
    Text(text, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = P.Muted, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
}

@Composable
private fun ChipRow(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (value, label) ->
            FilterChip(selected == value, { onSelect(value) }, label = { Text(label) }, shape = RoundedCornerShape(50),
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = P.Ink, selectedLabelColor = P.Paper, containerColor = P.Surface))
        }
    }
}

@Composable
private fun Toggle(label: String, on: Boolean, set: (Boolean) -> Unit) {
    FilterChip(on, { set(!on) }, label = { Text(label) }, shape = RoundedCornerShape(50),
        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = P.Ink, selectedLabelColor = P.Paper, containerColor = P.Surface))
}

@Composable
private fun LabeledSlider(label: String, value: Int, range: IntRange, center: Int = 0, set: (Int) -> Unit) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Text(if (range.first < 0 && value > 0) "+$value" else "$value", color = P.Muted, fontSize = 13.sp)
            if (value != center) TextButton({ set(center) }) { Text("Reset", color = P.Accent, fontSize = 12.sp) }
        }
        Slider(value.toFloat(), { set(it.roundToInt()) }, valueRange = range.first.toFloat()..range.last.toFloat(),
            colors = SliderDefaults.colors(thumbColor = P.Ink, activeTrackColor = P.Ink, inactiveTrackColor = P.Line),
            modifier = Modifier.height(32.dp))
    }
}

@Composable
private fun SwitchRow(title: String, hint: String, on: Boolean, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { set(!on) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium)
            Hint(hint)
        }
        Switch(on, set, colors = SwitchDefaults.colors(checkedTrackColor = P.Accent))
    }
}

@Composable
private fun Stepper(value: Int, set: (Int) -> Unit) {
    Row(Modifier.clip(RoundedCornerShape(14.dp)).border(1.dp, P.Line, RoundedCornerShape(14.dp)).height(54.dp),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton({ if (value > 1) set(value - 1) }, Modifier.width(40.dp), enabled = value > 1) { Icon(Icons.Outlined.Remove, "Fewer copies") }
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(36.dp)) {
            Text("$value", fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Text(if (value == 1) "copy" else "copies", fontSize = 10.sp, color = P.Muted)
        }
        IconButton({ if (value < 99) set(value + 1) }, Modifier.width(40.dp), enabled = value < 99) { Icon(Icons.Outlined.Add, "More copies") }
    }
}

// ================================================================== crop

private enum class Grab { None, Move, TL, TR, BL, BR, L, T, R, B }

@Composable
private fun CropEditor(model: AppModel, path: String, initial: Crop, onCancel: () -> Unit, onDone: (Crop) -> Unit) {
    var bmp by remember { mutableStateOf<Bitmap?>(model.images.get(path)) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(path) {
        if (bmp == null) try {
            val (b, _) = model.store.bitmap(path)
            model.images.put(path, b)
            bmp = b
        } catch (e: ApiException) { error = e.message }
    }
    // Crop as an edge-inset rectangle in 0..1 of the original page.
    var l by remember { mutableStateOf(initial.left) }
    var t by remember { mutableStateOf(initial.top) }
    var r by remember { mutableStateOf(1 - initial.right) }
    var b by remember { mutableStateOf(1 - initial.bottom) }

    Column(Modifier.fillMaxSize().background(P.Ink)) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onCancel) { Text("Cancel", color = P.Paper) }
            Text("Crop", color = P.Paper, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, modifier = Modifier.weight(1f),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            TextButton({ l = 0f; t = 0f; r = 1f; b = 1f }) { Text("Reset", color = P.Paper) }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 32.dp, vertical = 20.dp), contentAlignment = Alignment.Center) {
            val image = bmp
            if (image == null) {
                if (error != null) Text(error!!, color = P.Paper) else CircularProgressIndicator(color = P.Accent)
                return@BoxWithConstraints
            }
            val density = LocalDensity.current
            val boxW = with(density) { maxWidth.toPx() }
            val boxH = with(density) { maxHeight.toPx() }
            val scale = minOf(boxW / image.width, boxH / image.height)
            val iw = image.width * scale
            val ih = image.height * scale
            val ox = (boxW - iw) / 2
            val oy = (boxH - ih) / 2
            val img: ImageBitmap = remember(image) { image.asImageBitmap() }
            val touch = with(density) { 36.dp.toPx() }
            var grab by remember { mutableStateOf(Grab.None) }
            val minFrac = 0.06f
            Canvas(
                Modifier.fillMaxSize().systemGestureExclusion().pointerInput(iw, ih) {
                    detectDragGestures(
                        onDragStart = { p ->
                            val x0 = ox + l * iw; val x1 = ox + r * iw; val y0 = oy + t * ih; val y1 = oy + b * ih
                            fun near(ax: Float, ay: Float) = abs(p.x - ax) < touch && abs(p.y - ay) < touch
                            grab = when {
                                near(x0, y0) -> Grab.TL
                                near(x1, y0) -> Grab.TR
                                near(x0, y1) -> Grab.BL
                                near(x1, y1) -> Grab.BR
                                abs(p.x - x0) < touch && p.y in y0..y1 -> Grab.L
                                abs(p.x - x1) < touch && p.y in y0..y1 -> Grab.R
                                abs(p.y - y0) < touch && p.x in x0..x1 -> Grab.T
                                abs(p.y - y1) < touch && p.x in x0..x1 -> Grab.B
                                p.x in x0..x1 && p.y in y0..y1 -> Grab.Move
                                else -> Grab.None
                            }
                        },
                        onDragEnd = { grab = Grab.None },
                        onDrag = { change, d ->
                            change.consume()
                            val dx = d.x / iw
                            val dy = d.y / ih
                            when (grab) {
                                Grab.Move -> {
                                    val w = r - l; val h = b - t
                                    val nl = (l + dx).coerceIn(0f, 1f - w); val nt = (t + dy).coerceIn(0f, 1f - h)
                                    l = nl; r = nl + w; t = nt; b = nt + h
                                }
                                else -> {
                                    if (grab in setOf(Grab.TL, Grab.BL, Grab.L)) l = (l + dx).coerceIn(0f, r - minFrac)
                                    if (grab in setOf(Grab.TR, Grab.BR, Grab.R)) r = (r + dx).coerceIn(l + minFrac, 1f)
                                    if (grab in setOf(Grab.TL, Grab.TR, Grab.T)) t = (t + dy).coerceIn(0f, b - minFrac)
                                    if (grab in setOf(Grab.BL, Grab.BR, Grab.B)) b = (b + dy).coerceIn(t + minFrac, 1f)
                                }
                            }
                        },
                    )
                },
            ) {
                drawImage(img, dstOffset = IntOffset(ox.roundToInt(), oy.roundToInt()), dstSize = IntSize(iw.roundToInt(), ih.roundToInt()))
                val rect = Rect(ox + l * iw, oy + t * ih, ox + r * iw, oy + b * ih)
                val shade = Color.Black.copy(alpha = 0.55f)
                drawRect(shade, Offset(ox, oy), Size(iw, rect.top - oy))
                drawRect(shade, Offset(ox, rect.bottom), Size(iw, oy + ih - rect.bottom))
                drawRect(shade, Offset(ox, rect.top), Size(rect.left - ox, rect.height))
                drawRect(shade, Offset(rect.right, rect.top), Size(ox + iw - rect.right, rect.height))
                drawRect(Color.White, rect.topLeft, rect.size, style = Stroke(2.dp.toPx()))
                // thirds
                for (k in 1..2) {
                    val gx = rect.left + rect.width * k / 3; val gy = rect.top + rect.height * k / 3
                    drawLine(Color.White.copy(alpha = 0.35f), Offset(gx, rect.top), Offset(gx, rect.bottom), 1.dp.toPx())
                    drawLine(Color.White.copy(alpha = 0.35f), Offset(rect.left, gy), Offset(rect.right, gy), 1.dp.toPx())
                }
                val hl = 18.dp.toPx(); val hw = 4.dp.toPx()
                for ((cx, cy, sx, sy) in listOf(
                    Quad(rect.left, rect.top, 1f, 1f), Quad(rect.right, rect.top, -1f, 1f),
                    Quad(rect.left, rect.bottom, 1f, -1f), Quad(rect.right, rect.bottom, -1f, -1f),
                )) {
                    drawLine(P.Accent, Offset(cx, cy), Offset(cx + hl * sx, cy), hw)
                    drawLine(P.Accent, Offset(cx, cy), Offset(cx, cy + hl * sy), hw)
                }
            }
        }
        Hint("Drag the corners or edges. Drag inside to move.", Modifier.align(Alignment.CenterHorizontally).padding(bottom = 8.dp))
        Button({ onDone(Crop(l, t, 1 - r, 1 - b).let { c -> if (c.left < 0.003f && c.top < 0.003f && c.right < 0.003f && c.bottom < 0.003f) Crop() else c }) },
            modifier = Modifier.fillMaxWidth().padding(16.dp).height(52.dp), shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = P.Accent)) { Text("Done", fontSize = 16.sp) }
    }
}

private data class Quad(val a: Float, val b: Float, val c: Float, val d: Float)
