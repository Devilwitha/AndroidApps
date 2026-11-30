package com.bollshii.droidagent.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.automirrored.filled.WrapText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(file: File, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var original by remember { mutableStateOf<String?>(null) }
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var wrap by remember { mutableStateOf(true) }
    var confirmClose by remember { mutableStateOf(false) }
    val dirty = original != null && text != original

    LaunchedEffect(file) {
        try {
            val content = withContext(Dispatchers.IO) { if (file.exists()) file.readText() else "" }
            original = content
            text = content
        } catch (e: Exception) {
            error = "Datei kann nicht gelesen werden: ${e.message}"
        }
    }

    fun save() {
        try {
            file.writeText(text)
            original = text
            Toast.makeText(ctx, "Gespeichert", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(ctx, "Speichern fehlgeschlagen: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    val tryClose = { if (dirty) confirmClose = true else onClose() }
    BackHandler { tryClose() }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = tryClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
                title = {
                    Column {
                        Text((if (dirty) "● " else "") + file.name)
                        Text(file.parent ?: "", style = MaterialTheme.typography.labelSmall)
                    }
                },
                actions = {
                    IconButton(onClick = { wrap = !wrap }) { Icon(Icons.AutoMirrored.Filled.WrapText, "Umbruch") }
                    IconButton(onClick = { save() }, enabled = dirty) { Icon(Icons.Default.Save, "Speichern") }
                },
            )
        },
    ) { padding ->
        val err = error
        if (err != null) {
            Text(err, Modifier.padding(padding).padding(16.dp), color = MaterialTheme.colorScheme.error)
        } else {
            val base = Modifier.padding(padding).fillMaxSize().imePadding().verticalScroll(rememberScrollState())
            BasicTextField(
                value = text,
                onValueChange = { text = it },
                modifier = (if (wrap) base else base.horizontalScroll(rememberScrollState())).padding(12.dp),
                textStyle = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                readOnly = original == null,
            )
        }
    }

    if (confirmClose) {
        AlertDialog(
            onDismissRequest = { confirmClose = false },
            title = { Text("Ungespeicherte Änderungen") },
            text = { Text("Änderungen an ${file.name} speichern?") },
            confirmButton = { TextButton(onClick = { save(); confirmClose = false; onClose() }) { Text("Speichern") } },
            dismissButton = { TextButton(onClick = { confirmClose = false; onClose() }) { Text("Verwerfen") } },
        )
    }
}
