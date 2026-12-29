package com.example.readalong.wear

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.material.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun OutputPicker(phone: Phone, node: String?, book: String, onStarted: () -> Unit) {
    var refresh by remember { mutableIntStateOf(0) }
    var outputs by remember(node, refresh) { mutableStateOf<List<Pair<String, String>>?>(null) }
    var message by remember(node, refresh) { mutableStateOf<String?>(null) }
    var starting by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(node, refresh) {
        if (node == null) return@LaunchedEffect
        try {
            val devices = phone.outputs(node)
            outputs = devices
            if (devices.isEmpty()) message = "No phone outputs available."
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            message = "Cannot reach your phone."
        }
    }

    if (starting || (node != null && outputs == null && message == null)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(if (starting) "Connecting…" else "Finding outputs…")
        }
        return
    }
    ScalingLazyColumn(Modifier.fillMaxSize()) {
        item { ListHeader { Text("Play on") } }
        if (node == null) {
            item { Text("Update ReadAlong on your phone to choose a device.", textAlign = TextAlign.Center) }
            item {
                Chip(onClick = { phone.send("book", book); onStarted() },
                    label = { Text("Phone default") }, modifier = Modifier.fillMaxWidth())
            }
        } else if (message != null) {
            item { Text(message.orEmpty(), textAlign = TextAlign.Center) }
        } else {
            items(outputs.orEmpty(), key = { it.second }) { (name, id) ->
                Chip(onClick = {
                    if (!starting) {
                        starting = true
                        scope.launch {
                            try {
                                if (phone.playOn(node, book, id)) onStarted()
                                else message = "Couldn’t play there. Check the output on your phone."
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                message = "No confirmation. Check your phone."
                            } finally {
                                starting = false
                            }
                        }
                    }
                }, label = { Text(name, maxLines = 2) }, modifier = Modifier.fillMaxWidth())
            }
        }
        item {
            Chip(onClick = { phone.send("hello"); refresh++ }, label = { Text("Refresh") },
                colors = ChipDefaults.secondaryChipColors(), modifier = Modifier.fillMaxWidth())
        }
        item { Text("Connect earbuds to your phone.", textAlign = TextAlign.Center) }
    }
}
