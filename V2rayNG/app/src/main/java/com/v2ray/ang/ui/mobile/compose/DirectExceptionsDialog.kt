package com.v2ray.ang.ui.mobile.compose

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.v2ray.ang.R
import com.v2ray.ang.handler.DirectExceptions

/**
 * SaeidNG: editor for the direct exceptions («استثناهای مستقیم»), see
 * [DirectExceptions]. Add, edit, and delete take effect at once through
 * [onEntriesChange]; the caller persists and asks the service to restart.
 */
@Composable
fun DirectExceptionsDialog(
    entries: List<String>,
    onEntriesChange: (List<String>) -> Unit,
    onDismiss: () -> Unit
) {
    var input by remember { mutableStateOf("") }
    // The entry being edited, or null while adding a new one.
    var editing by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val invalidText = stringResource(R.string.direct_exceptions_invalid)
    val duplicateText = stringResource(R.string.direct_exceptions_duplicate)

    fun submit() {
        val normalized = DirectExceptions.normalize(input)
        when {
            normalized == null -> error = invalidText
            normalized in entries && normalized != editing -> error = duplicateText
            else -> {
                val updated = if (editing == null) {
                    entries + normalized
                } else {
                    entries.map { if (it == editing) normalized else it }
                }
                onEntriesChange(updated)
                input = ""
                editing = null
                error = null
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.title_pref_direct_exceptions)) },
        text = {
            Column {
                Text(
                    text = stringResource(R.string.direct_exceptions_hint),
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.height(12.dp))
                if (entries.isEmpty()) {
                    Text(
                        text = stringResource(R.string.direct_exceptions_empty),
                        style = MaterialTheme.typography.bodyMedium
                    )
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 280.dp)) {
                        items(entries, key = { it }) { entry ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = entry,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(onClick = {
                                    editing = entry
                                    input = entry
                                    error = null
                                }) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_edit_24dp),
                                        contentDescription = stringResource(R.string.direct_exceptions_edit),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                IconButton(onClick = {
                                    if (editing == entry) {
                                        editing = null
                                        input = ""
                                    }
                                    onEntriesChange(entries - entry)
                                }) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_delete_24dp),
                                        contentDescription = stringResource(R.string.direct_exceptions_delete),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = input,
                    onValueChange = {
                        input = it
                        error = null
                    },
                    label = { Text(stringResource(R.string.direct_exceptions_add_hint)) },
                    singleLine = true,
                    isError = error != null,
                    supportingText = error?.let { { Text(it) } },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { submit() }) {
                Text(
                    stringResource(
                        if (editing == null) R.string.direct_exceptions_add
                        else R.string.direct_exceptions_edit
                    )
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_ok))
            }
        },
        containerColor = MaterialTheme.colorScheme.surface
    )
}
