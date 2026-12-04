package com.openvibes.printify.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material.icons.outlined.Create
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.HorizontalRule
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.AutoFixNormal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openvibes.printify.AppModel
import com.openvibes.printify.Tool
import com.openvibes.printify.drawBoard

// The printer is black and white, so the palette is ink shades.
private val inks = listOf(0xFF111111.toInt(), 0xFF555555.toInt(), 0xFF8C8C8C.toInt(), 0xFFBEBEBE.toInt())
// Widths as a fraction of the page width (A4 210 mm): ~0.6 mm, 1.2 mm, 2.5 mm, 5 mm
private val widths = listOf(0.003f, 0.006f, 0.012f, 0.024f)

@Composable
fun DrawScreen(model: AppModel) {
    val b = model.board
    var tool by remember { mutableStateOf(Tool.Pen) }
    var ink by remember { mutableIntStateOf(inks[0]) }
    var widthIdx by remember { mutableIntStateOf(1) }
    var menu by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        // ---------------------------------------------------------- top bar
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ model.closeOverlay() }) { Icon(Icons.Outlined.ArrowBack, "Back") }
            Text("Whiteboard", fontWeight = FontWeight.SemiBold, fontSize = 18.sp, modifier = Modifier.weight(1f))
            IconButton({ b.undo() }, enabled = b.strokes.isNotEmpty()) { Icon(Icons.AutoMirrored.Outlined.Undo, "Undo") }
            IconButton({ b.redo() }, enabled = b.canRedo) { Icon(Icons.AutoMirrored.Outlined.Redo, "Redo") }
            Box {
                IconButton({ menu = true }) { Icon(Icons.Outlined.MoreVert, "More") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Save as PNG to phone") }, { menu = false; model.saveBoard(share = false) },
                        leadingIcon = { Icon(Icons.Outlined.SaveAlt, null) }, enabled = b.strokes.isNotEmpty() && model.busy == null)
                    DropdownMenuItem({ Text("Share as PNG…") }, { menu = false; model.saveBoard(share = true) },
                        leadingIcon = { Icon(Icons.Outlined.Share, null) }, enabled = b.strokes.isNotEmpty() && model.busy == null)
                    HorizontalDivider()
                    DropdownMenuItem({ Text(if (b.landscape) "Portrait page" else "Landscape page") }, { menu = false; b.setPage(!b.landscape) })
                    HorizontalDivider()
                    for ((key, label) in listOf("blank" to "Blank paper", "lines" to "Lined paper", "grid" to "Grid paper", "dots" to "Dot paper")) {
                        DropdownMenuItem({ Text((if (b.background == key) "✓  " else "    ") + label) }, { menu = false; b.setBg(key) })
                    }
                    HorizontalDivider()
                    DropdownMenuItem({ Text("Clear board") }, { menu = false; confirmClear = true },
                        leadingIcon = { Icon(Icons.Outlined.DeleteSweep, null) }, enabled = b.strokes.isNotEmpty())
                }
            }
            Button(
                { model.printBoard() }, enabled = b.strokes.isNotEmpty() && model.busy == null,
                shape = RoundedCornerShape(12.dp), modifier = Modifier.padding(end = 8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = P.Accent),
            ) {
                if (model.busy != null) CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                else Text("Next")
            }
        }

        // ---------------------------------------------------------- page
        BoxWithConstraints(
            Modifier.weight(1f).fillMaxWidth().background(Color(0xFFE9E4D9)).padding(14.dp),
            contentAlignment = Alignment.Center,
        ) {
            val maxW = maxWidth
            val maxH = maxHeight
            val pageW = minOf(maxW, maxH / b.aspect)
            val pageH = pageW * b.aspect
            Canvas(
                Modifier.size(pageW, pageH).shadow(6.dp, RoundedCornerShape(2.dp)).background(Color.White)
                    .systemGestureExclusion()
                    .pointerInput(tool, ink, widthIdx, b.landscape) {
                        val w = size.width.toFloat()
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            val baseWidth = widths[widthIdx] * when (tool) { Tool.Marker -> 3f; Tool.Eraser -> 2.5f; else -> 1f }
                            b.begin(tool, ink, baseWidth, down.position.x / w, down.position.y / w)
                            var cancelled = false
                            while (true) {
                                val ev = awaitPointerEvent()
                                if (ev.changes.count { it.pressed } > 1) { cancelled = true; break } // two fingers: not a stroke
                                val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                                if (!c.pressed) break
                                if (c.positionChange() != androidx.compose.ui.geometry.Offset.Zero) {
                                    b.extend(c.position.x.coerceIn(0f, w) / w, c.position.y.coerceIn(0f, size.height.toFloat()) / w)
                                    c.consume()
                                }
                            }
                            if (cancelled) b.cancel() else b.end()
                        }
                    },
            ) {
                // Reading these makes the canvas redraw while a stroke grows and after undo.
                if (b.tick < 0 || b.strokes.size < 0) return@Canvas
                drawIntoCanvas { drawBoard(it.nativeCanvas, size.width, b) }
            }
            if (b.strokes.isEmpty() && b.live == null) {
                Hint("Draw with your finger or a stylus. Next prints it or saves it as PDF; ⋮ saves a PNG.", Modifier.align(Alignment.Center).padding(40.dp))
            }
        }

        // ---------------------------------------------------------- tools
        Column(Modifier.fillMaxWidth().background(P.Surface).padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ToolButton(Icons.Outlined.Create, "Pen", tool == Tool.Pen) { tool = Tool.Pen }
                ToolButton(Icons.Outlined.Draw, "Marker", tool == Tool.Marker) { tool = Tool.Marker }
                ToolButton(Icons.Outlined.AutoFixNormal, "Eraser", tool == Tool.Eraser) { tool = Tool.Eraser }
                ToolButton(Icons.Outlined.HorizontalRule, "Line", tool == Tool.Line) { tool = Tool.Line }
                ToolButton(Icons.Outlined.CheckBoxOutlineBlank, "Box", tool == Tool.Rect) { tool = Tool.Rect }
                ToolButton(Icons.Outlined.Circle, "Circle", tool == Tool.Ellipse) { tool = Tool.Ellipse }
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                inks.forEach { c ->
                    val sel = ink == c && tool != Tool.Eraser
                    Box(
                        Modifier.padding(end = 10.dp).size(32.dp).clip(CircleShape)
                            .border(if (sel) 3.dp else 1.dp, if (sel) P.Accent else P.Line, CircleShape)
                            .padding(if (sel) 5.dp else 3.dp).clip(CircleShape).background(Color(c))
                            .clickable { ink = c; if (tool == Tool.Eraser) tool = Tool.Pen },
                    )
                }
                Spacer(Modifier.weight(1f))
                widths.forEachIndexed { i, _ ->
                    val sel = widthIdx == i
                    Box(
                        Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(if (sel) P.Ink else Color.Transparent)
                            .clickable { widthIdx = i },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(Modifier.size((4 + i * 4).dp).clip(CircleShape).background(if (sel) P.Paper else P.Ink))
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(onDismissRequest = { confirmClear = false }, title = { Text("Clear the board?") },
            text = { Text("Everything you drew is removed. Undo can bring it back only until you draw again.") },
            confirmButton = { TextButton({ confirmClear = false; b.clear() }) { Text("Clear", color = Color(0xFFC0392B)) } },
            dismissButton = { TextButton({ confirmClear = false }) { Text("Cancel") } })
    }
}

@Composable
private fun ToolButton(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.clip(RoundedCornerShape(12.dp)).background(if (selected) P.Ink else Color(0xFFEDE8DD))
            .clickable(onClick = onClick).width(58.dp).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, label, tint = if (selected) P.Paper else P.Ink, modifier = Modifier.size(22.dp))
        Text(label, color = if (selected) P.Paper else P.Ink, fontSize = 11.sp)
    }
}

