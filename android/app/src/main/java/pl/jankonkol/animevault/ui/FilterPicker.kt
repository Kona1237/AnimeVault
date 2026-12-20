package pl.jankonkol.animevault.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import pl.jankonkol.animevault.R

internal data class FilterOption<out T>(val value: T, val label: String, val count: Int? = null)

@Composable
internal fun <T> FilterPicker(
    title: String,
    sheetTitle: String,
    options: List<FilterOption<T>>,
    selected: T,
    onSelect: (T) -> Unit,
    onClear: (() -> Unit)? = null,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val active = options.first { it.value == selected }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        FilterButton("$title · ${active.label}", active.count, { open = true }, Modifier.weight(1f))
        if (onClear != null) {
            IconButton(onClick = onClear) {
                Icon(Icons.Default.Close, contentDescription = "Resetuj · $title")
            }
        }
    }

    if (open) {
        FilterSheet(sheetTitle, { open = false }, modifier = Modifier.selectableGroup()) {
            filterChoices("filter", options, selected) { value ->
                onSelect(value)
                open = false
            }
        }
    }
}

@Composable
private fun FilterButton(label: String, count: Int?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(painterResource(R.drawable.ic_filter), contentDescription = "Filtry", modifier = Modifier.size(18.dp))
            Text(label, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Start)
            count?.let { VaultPill(it.toString(), MaterialTheme.colorScheme.onSurfaceVariant) }
            Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, modifier = Modifier.size(18.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FilterSheet(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    headerAction: @Composable () -> Unit = {},
    content: LazyListScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = VaultSidebar,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Text(title, Modifier.weight(1f).padding(top = 8.dp), style = MaterialTheme.typography.titleLarge)
            headerAction()
        }
        LazyColumn(
            modifier = modifier.fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.Top),
            content = content,
        )
    }
}

private fun <T> LazyListScope.filterChoices(
    section: String,
    options: List<FilterOption<T>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    items(options, key = { option -> option.value?.let { "$section:value:$it" } ?: "$section:all" }) { option ->
        val checked = option.value == selected
        val colors = MaterialTheme.colorScheme
        Surface(
            shape = VaultCardShape,
            color = if (checked) colors.primaryContainer else VaultSurface,
            contentColor = if (checked) colors.onPrimaryContainer else colors.onSurface,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth()
                    .selectable(selected = checked, role = Role.RadioButton, onClick = { onSelect(option.value) })
                    .padding(horizontal = 12.dp, vertical = 11.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Text(option.label, Modifier.weight(1f), textAlign = TextAlign.Start)
                option.count?.let { VaultPill(it.toString(), colors.onSurfaceVariant) }
                Box(Modifier.size(20.dp)) {
                    if (checked) Icon(Icons.Default.Check, contentDescription = null)
                }
            }
        }
    }
}
