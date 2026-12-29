package com.example.readalong.wear

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.material.*

internal fun gridRows(books: List<Pair<String, String>>) = books.chunked(2)

@Composable
internal fun Library(state: PhoneState, phone: Phone, onBook: (String) -> Unit) {
    val context = LocalContext.current
    val preferences = remember(context) { context.getSharedPreferences("library", Context.MODE_PRIVATE) }
    var grid by remember { mutableStateOf(preferences.getBoolean("grid", false)) }
    val rows = remember(state.books, grid) { if (grid) gridRows(state.books) else emptyList() }

    ScalingLazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(Modifier.selectableGroup().clip(CircleShape).background(MaterialTheme.colors.surface)) {
                for (isGrid in listOf(false, true)) {
                    val active = grid == isGrid
                    Box(
                        Modifier.size(width = 54.dp, height = 48.dp).clip(CircleShape)
                            .background(if (active) MaterialTheme.colors.primary else Color.Transparent)
                            .selectable(active, role = Role.RadioButton) {
                                grid = isGrid
                                preferences.edit().putBoolean("grid", grid).apply()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(if (isGrid) "Grid" else "List",
                            color = if (active) MaterialTheme.colors.onPrimary else Color.White)
                    }
                }
            }
        }
        if (state.books.isEmpty()) item {
            Text(
                if (state.connected) "Add an audiobook in ReadAlong on your phone."
                else "Open ReadAlong on your phone.",
                modifier = Modifier.padding(horizontal = 16.dp), textAlign = TextAlign.Center
            )
        }
        if (grid) {
            items(rows, key = { it.first().first }) { row ->
                BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    val side = maxWidth * .46f
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for ((id, title) in row) {
                            Cover(state, phone, id, title, Modifier.size(side)
                                .clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button) { onBook(id) })
                        }
                    }
                }
            }
        } else {
            items(state.books, key = { it.first }) { (id, title) ->
                Chip(
                    onClick = { onBook(id) },
                    icon = { Cover(state, phone, id, null, Modifier.size(32.dp).clip(RoundedCornerShape(5.dp))) },
                    label = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = if (id == state.bookId) ChipDefaults.primaryChipColors() else ChipDefaults.secondaryChipColors()
                )
            }
        }
    }
}

@Composable
private fun Cover(state: PhoneState, phone: Phone, id: String, description: String?, modifier: Modifier) {
    val current = state.cover.takeIf { id == state.bookId }
    val node = state.thumbnailNode
    val cover = remember(node, id, current, state.connected) { mutableStateOf<Bitmap?>(current) }
    LaunchedEffect(cover) {
        if (current == null && node != null && state.connected) cover.value = phone.thumbnail(node, id)
    }
    val bitmap = cover.value
    if (bitmap != null) {
        Image(bitmap.asImageBitmap(), description, modifier, contentScale = ContentScale.Crop)
    } else {
        Image(painterResource(R.drawable.launcher_blue_light), description, modifier.background(Color(0xFFEFF5FA)))
    }
}
