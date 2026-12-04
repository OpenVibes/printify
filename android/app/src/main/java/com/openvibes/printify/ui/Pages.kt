package com.openvibes.printify.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openvibes.printify.AppModel
import com.openvibes.printify.PFile

/** "1-3,5,8-" -> {1,2,3,5,8..n} (1-based). Blank or unreadable means every page. */
fun parsePageSet(spec: String, n: Int): Set<Int> {
    if (spec.isBlank()) return (1..n).toSet()
    val out = sortedSetOf<Int>()
    for (raw in spec.replace(" ", "").split(",")) {
        if (raw.isEmpty()) continue
        val m = Regex("^(\\d*)-(\\d*)$").find(raw)
        if (m != null) {
            val a = m.groupValues[1].toIntOrNull() ?: 1
            val b = m.groupValues[2].toIntOrNull() ?: n
            for (i in a..b) if (i in 1..n) out.add(i)
        } else raw.toIntOrNull()?.let { if (it in 1..n) out.add(it) }
    }
    return if (out.isEmpty()) (1..n).toSet() else out
}

/** {1,2,3,5} -> "1-3,5"; all pages -> "" (the server's "everything"). */
fun formatPageSet(pages: Set<Int>, n: Int): String {
    val sorted = pages.filter { it in 1..n }.sorted()
    if (sorted.size == n) return ""
    val parts = mutableListOf<String>()
    var i = 0
    while (i < sorted.size) {
        var j = i
        while (j + 1 < sorted.size && sorted[j + 1] == sorted[j] + 1) j++
        parts.add(if (j == i) "${sorted[i]}" else "${sorted[i]}-${sorted[j]}")
        i = j + 1
    }
    return parts.joinToString(",")
}

private fun noun(file: PFile, n: Int) = if (file.source == "photos") {
    if (n == 1) "photo" else "photos"
} else if (n == 1) "page" else "pages"

/** Thumbnail strip under the preview: tap a page to include or skip it. */
@Composable
fun PageStrip(model: AppModel, file: PFile, spec: String, onChange: (String) -> Unit, onOpenGrid: () -> Unit) {
    val n = file.pageCount
    val chosen = parsePageSet(spec, n)
    Column(Modifier.fillMaxWidth().background(P.Surface).padding(top = 8.dp, bottom = 6.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (chosen.size == n) "All $n ${noun(file, n)}" else "${chosen.size} of $n ${noun(file, n)}",
                fontWeight = FontWeight.SemiBold, fontSize = 14.sp, modifier = Modifier.weight(1f),
            )
            if (chosen.size < n) TextButton({ onChange("") }) { Text("All", color = P.Accent) }
            IconButton(onOpenGrid, Modifier.size(36.dp)) { Icon(Icons.Outlined.GridView, "Choose pages") }
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items((1..n).toList(), key = { it }) { p ->
                PageThumb(model, file, p, p in chosen, Modifier.width(58.dp)) {
                    toggle(chosen, p, n, onChange, model)
                }
            }
        }
    }
}

private fun toggle(chosen: Set<Int>, p: Int, n: Int, onChange: (String) -> Unit, model: AppModel) {
    val next = if (p in chosen) chosen - p else chosen + p
    if (next.isEmpty()) { model.say("Keep at least one page"); return }
    onChange(formatPageSet(next, n))
}

@Composable
private fun PageThumb(model: AppModel, file: PFile, page: Int, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(0.72f).clip(RoundedCornerShape(8.dp)).background(Color.White)
                .border(if (on) 2.dp else 1.dp, if (on) P.Accent else P.Line, RoundedCornerShape(8.dp))
                .clickable(onClick = onClick),
        ) {
            RemoteImage(model, model.api.pagePath(file.id, page, 240), Modifier.fillMaxSize().alpha(if (on) 1f else 0.35f),
                contentScale = ContentScale.Fit)
            Box(
                Modifier.align(Alignment.TopEnd).padding(4.dp).size(20.dp).clip(CircleShape)
                    .background(if (on) P.Accent else Color.White).border(1.dp, if (on) P.Accent else P.Off, CircleShape),
                contentAlignment = Alignment.Center,
            ) { if (on) Icon(Icons.Outlined.Check, null, tint = Color.White, modifier = Modifier.size(14.dp)) }
        }
        Text("$page", fontSize = 11.sp, color = if (on) P.Ink else P.Off, modifier = Modifier.padding(top = 2.dp))
    }
}

/** Full-screen grid for long documents: tap pages, or use All / None / Odd / Even. */
@Composable
fun PageGrid(model: AppModel, file: PFile, spec: String, onDone: (String) -> Unit) {
    val n = file.pageCount
    var chosen by remember { mutableStateOf(parsePageSet(spec, n)) }
    Column(Modifier.fillMaxSize().background(P.Paper)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Choose ${noun(file, 2)}", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                Hint("${chosen.size} of $n selected")
            }
        }
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("All", chosen.size == n) { chosen = (1..n).toSet() }
            Chip("None", chosen.isEmpty()) { chosen = emptySet() }
            if (n > 2) {
                Chip("Odd", chosen == (1..n step 2).toSet()) { chosen = (1..n step 2).toSet() }
                Chip("Even", chosen == (2..n step 2).toSet()) { chosen = (2..n step 2).toSet() }
            }
        }
        LazyVerticalGrid(
            GridCells.Adaptive(96.dp), Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items((1..n).toList(), key = { it }) { p ->
                PageThumb(model, file, p, p in chosen, Modifier) { chosen = if (p in chosen) chosen - p else chosen + p }
            }
        }
        Button(
            { onDone(formatPageSet(chosen, n)) }, enabled = chosen.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().padding(16.dp).height(52.dp), shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = P.Accent),
        ) { Text(if (chosen.isEmpty()) "Pick at least one" else "Use ${chosen.size} ${noun(file, chosen.size)}", fontSize = 16.sp) }
    }
}
