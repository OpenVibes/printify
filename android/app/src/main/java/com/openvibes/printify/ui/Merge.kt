package com.openvibes.printify.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.MergeType
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openvibes.printify.AppModel
import com.openvibes.printify.PFile
import com.openvibes.printify.Pickers

/** Line up PDFs and photos, reorder them, and join them into one PDF. */
@Composable
fun MergeScreen(model: AppModel, pickers: Pickers) {
    val list = model.mergeList
    var name by remember { mutableStateOf("") }
    var fromLibrary by remember { mutableStateOf(false) }
    val pages = list.sumOf { it.pageCount }

    if (fromLibrary) {
        BackHandler { fromLibrary = false }
        LibraryPicker(model, onCancel = { fromLibrary = false }) { chosen -> list.addAll(chosen); fromLibrary = false }
        return
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ model.closeOverlay() }) { Icon(Icons.Outlined.ArrowBack, "Back") }
            Column(Modifier.weight(1f)) {
                Text("Merge into one PDF", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                Text(if (list.isEmpty()) "Add PDFs and photos" else "${list.size} file${if (list.size == 1) "" else "s"} · $pages page${if (pages == 1) "" else "s"}",
                    color = P.Muted, fontSize = 12.sp)
            }
        }
        Field(name, { name = it }, "Name of the new PDF (optional)", modifier = Modifier.padding(horizontal = 16.dp))
        Spacer(Modifier.height(10.dp))
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton({ fromLibrary = true }, shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(1f)) {
                Icon(Icons.Outlined.PhotoLibrary, null, Modifier.size(18.dp)); HSpace(6); Text("From library")
            }
            OutlinedButton(pickers.forMerge, shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(1f), enabled = model.busy == null) {
                Icon(Icons.Outlined.PhoneAndroid, null, Modifier.size(18.dp)); HSpace(6); Text("From phone")
            }
        }
        model.busy?.let { b -> Box(Modifier.padding(16.dp, 10.dp, 16.dp, 0.dp)) { BusyRow(b) } }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (list.isEmpty()) {
                Column(Modifier.align(Alignment.Center).padding(40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Outlined.MergeType, null, Modifier.size(48.dp), tint = P.Off)
                    Spacer(Modifier.height(10.dp))
                    Hint("Add PDFs and photos in the order you want them. Each photo becomes a page of its own, and colour is kept. You can then print the result, or save it to the phone.")
                }
            } else LazyColumn(contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(list, key = { i, f -> "$i-${f.id}" }) { i, f ->
                    MergeRow(model, i, f, last = i == list.lastIndex,
                        onUp = { if (i > 0) { val x = list.removeAt(i); list.add(i - 1, x) } },
                        onDown = { if (i < list.lastIndex) { val x = list.removeAt(i); list.add(i + 1, x) } },
                        onRemove = { list.removeAt(i) })
                }
            }
        }
        Column(Modifier.fillMaxWidth().background(P.Surface).padding(16.dp, 10.dp, 16.dp, 14.dp)) {
            Button(
                { model.merge(name.trim()) }, enabled = list.isNotEmpty() && model.busy == null,
                modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = P.Accent),
            ) {
                if (model.busy?.startsWith("Merging") == true) CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
                else {
                    Icon(Icons.Outlined.MergeType, null); HSpace(8)
                    Text(if (list.size < 2) "Make PDF" else "Merge ${list.size} files", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Hint("Then print it, or save it as PDF or PNG.", Modifier.padding(top = 6.dp).align(Alignment.CenterHorizontally))
        }
    }
}

@Composable
private fun MergeRow(model: AppModel, i: Int, f: PFile, last: Boolean, onUp: () -> Unit, onDown: () -> Unit, onRemove: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${i + 1}", fontWeight = FontWeight.Bold, color = P.Muted, modifier = Modifier.width(22.dp))
            Box(Modifier.size(44.dp, 56.dp).clip(RoundedCornerShape(8.dp)).background(Color.White).border(1.dp, P.Line, RoundedCornerShape(8.dp))) {
                RemoteImage(model, model.api.thumbPath(f.id), Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            }
            HSpace(12)
            Column(Modifier.weight(1f)) {
                Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                Text(if (f.isPdf) "PDF · ${f.pageCount} page${if (f.pageCount == 1) "" else "s"}" else "Photo · 1 page", color = P.Muted, fontSize = 12.sp)
            }
            IconButton(onUp, Modifier.size(40.dp), enabled = i > 0) { Icon(Icons.Outlined.KeyboardArrowUp, "Move up") }
            IconButton(onDown, Modifier.size(40.dp), enabled = !last) { Icon(Icons.Outlined.KeyboardArrowDown, "Move down") }
            IconButton(onRemove, Modifier.size(40.dp)) { Icon(Icons.Outlined.Close, "Remove", tint = P.Muted) }
        }
    }
}

/** Pick files from the library, in tap order. */
@Composable
private fun LibraryPicker(model: AppModel, onCancel: () -> Unit, onDone: (List<PFile>) -> Unit) {
    val picked = remember { mutableStateListOf<String>() }
    LaunchedEffect(Unit) { model.refreshFiles() }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onCancel) { Icon(Icons.Outlined.Close, "Cancel") }
            Column(Modifier.weight(1f)) {
                Text("Add from library", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                Hint(if (picked.isEmpty()) "Tap files in the order you want them" else "${picked.size} selected")
            }
        }
        LazyVerticalGrid(
            GridCells.Adaptive(110.dp), Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(model.files, key = { it.id }) { f ->
                FileTile(model, f, Modifier, showName = true, selected = f.id in picked,
                    onSelect = { if (f.id in picked) picked.remove(f.id) else picked.add(f.id) })
            }
        }
        Button(
            { onDone(picked.mapNotNull { id -> model.files.firstOrNull { it.id == id } }) }, enabled = picked.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().padding(16.dp).height(52.dp), shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = P.Accent),
        ) { Text(if (picked.isEmpty()) "Pick files" else "Add ${picked.size}", fontSize = 16.sp) }
    }
}
