@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.bluedotoff

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Selection is deliberately scoped to a completed review, never to an older screen snapshot. */
@Composable
fun HomeReapplySheet(state: ReapplyReviewState, dismiss: () -> Unit, refresh: () -> Unit, apply: (Set<String>) -> Unit,
                     openWifi: () -> Unit = {}) {
    val context = LocalContext.current
    fun t(value: String) = UiText.text(context, value)
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(horizontal = 24.dp)) {
            val hiddenOnly = !state.loading && !state.waitingForWifi && state.error.isBlank() &&
                state.rows.isNotEmpty() && state.rows.all { it.hidden }
            Text(t(if(hiddenOnly)"앱 확인 결과" else "다시 적용할 앱"), style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(12.dp))
            if (state.loading || state.waitingForWifi || state.error.isNotBlank()) {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).semantics { liveRegion = LiveRegionMode.Polite }) {
                    when {
                        state.waitingForWifi -> {
                            Text(t("Wi-Fi에 연결하면 자동으로 확인할게요."))
                            if (state.error.isNotBlank()) Text(t(state.error), style = MaterialTheme.typography.bodySmall)
                            Spacer(Modifier.height(16.dp))
                            Button(onClick = openWifi, modifier = Modifier.fillMaxWidth()) { Text(t("Wi-Fi 설정 열기")) }
                            Spacer(Modifier.height(24.dp))
                        }
                        state.loading -> {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                                Text(t("앱 상태를 확인하고 있어요"))
                            }
                            Spacer(Modifier.height(32.dp))
                        }
                        else -> {
                            Text(t("앱 상태를 확인하지 못했어요."))
                            Text(t(state.error), style = MaterialTheme.typography.bodySmall)
                            Spacer(Modifier.height(16.dp))
                            Button(onClick = refresh, modifier = Modifier.fillMaxWidth()) { Text(t("다시 확인")) }
                            Spacer(Modifier.height(24.dp))
                        }
                    }
                }
            } else key(state.generation, state.rows) {
                HomeReapplySelection(state.rows, refresh, apply, dismiss)
            }
        }
    }
}

@Composable
private fun HomeReapplySelection(rows: List<ReapplyReviewRow>, refresh: () -> Unit, apply: (Set<String>) -> Unit, dismiss: () -> Unit) {
    val context = LocalContext.current
    fun t(value: String) = UiText.text(context, value)
    val eligible = rows.indices.filter { rows[it].selectable }.toSet()
    val allHidden = rows.isNotEmpty() && rows.all { it.hidden }
    val ordinary = eligible.filterNot { rows[it].restoreRequested }.toSet()
    var selected by remember { mutableStateOf(ordinary) }
    var confirming by remember { mutableStateOf(false) }
    var acknowledged by remember { mutableStateOf(false) }
    val chosen = selected.sorted().map { rows[it] }
    val hasRestore = chosen.any { it.restoreRequested }
    val packages = chosen.flatMap { it.packages }.toSet()

    Column(Modifier.fillMaxWidth().heightIn(max = (context.resources.configuration.screenHeightDp * .72f).dp)) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            if (!confirming) {
                if (eligible.isNotEmpty()) Text(t("확인된 앱을 골라 한 번에 다시 숨겨요."), style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(12.dp))
                if (allHidden) Text(t("이미 숨겨져 있어요. 다시 적용할 필요가 없어요."), Modifier.padding(bottom=12.dp))
                else if (eligible.isEmpty()) Text(t("지금 다시 적용할 수 있는 앱이 없어요."))
                else if(ordinary.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth().toggleable(value = ordinary.isNotEmpty() && ordinary.all { it in selected }, role = Role.Checkbox, onValueChange = { selected = if (it) selected + ordinary else selected - ordinary }).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(t(if(ordinary==eligible)"전체 선택" else "복원 요청 외 모두 선택"), Modifier.weight(1f))
                        Checkbox(checked = ordinary.isNotEmpty() && ordinary.all { it in selected }, onCheckedChange = null)
                    }
                }
                rows.forEachIndexed { index, row ->
                    HorizontalDivider()
                    if (index in eligible) {
                        Row(Modifier.fillMaxWidth().toggleable(value = index in selected, role = Role.Checkbox, onValueChange = { checked -> selected = if (checked) selected + index else selected - index }).padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(row.label, style = MaterialTheme.typography.titleSmall)
                                if (row.packages.size > 1) Text(t("함께 설정되는 앱 묶음"), style = MaterialTheme.typography.bodySmall)
                                if (row.restoreRequested) Text(t("복원 요청이 남아 있어요"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                            Checkbox(checked = index in selected, onCheckedChange = null)
                        }
                    } else {
                        Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                            Text(row.label, style = MaterialTheme.typography.titleSmall)
                            Text(t(if(row.hidden) "숨김 확인" else row.reason.ifBlank { "앱 상태를 확인하지 못했어요." }), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            } else {
                Text(t("선택한 앱의 위치 표시를 다시 숨겨요."), style = MaterialTheme.typography.titleMedium)
                Text(t("원래 상태 기록은 그대로 보관해요."), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(12.dp))
                chosen.forEach { row -> Text(row.label, Modifier.padding(vertical = 6.dp)) }
                val blockedCount = rows.filter { it.reason.isNotBlank() }.flatMap { it.packages }.distinct().size
                if (blockedCount > 0) {
                    var showBlocked by remember { mutableStateOf(false) }
                    TextButton(onClick = { showBlocked = !showBlocked }) {
                        Text(t("이번에 적용할 수 없는 앱 ${blockedCount}개"))
                    }
                    if (showBlocked) rows.filter { it.reason.isNotBlank() }.forEach { row ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            Text(row.label, style = MaterialTheme.typography.titleSmall)
                            Text(t(row.reason), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if (hasRestore) {
                    Text(t("이전에 요청한 원래 상태로 복원을 취소하고 다시 숨겨요."), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                    Row(Modifier.fillMaxWidth().toggleable(value = acknowledged, role = Role.Checkbox, onValueChange = { acknowledged = it }).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = acknowledged, onCheckedChange = null)
                        Text(t("복원 요청을 취소하고 다시 숨기는 데 동의해요"), Modifier.padding(start = 8.dp))
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        if (allHidden) {
            Button(onClick = dismiss, modifier = Modifier.fillMaxWidth()) { Text(t("확인")) }
        } else if (confirming) {
            Button(onClick = { apply(packages) }, enabled = packages.isNotEmpty() && (!hasRestore || acknowledged), modifier = Modifier.fillMaxWidth()) { Text(t("${packages.size}개 재적용")) }
            TextButton(onClick = { confirming = false; acknowledged = false }, modifier = Modifier.fillMaxWidth()) { Text(t("앱 다시 고르기")) }
        } else {
            Button(onClick = { confirming = true; acknowledged = false }, enabled = packages.isNotEmpty(), modifier = Modifier.fillMaxWidth()) { Text(t("${packages.size}개 선택 · 다음")) }
            TextButton(onClick = refresh, modifier = Modifier.fillMaxWidth()) { Text(t("다시 확인")) }
        }
        Spacer(Modifier.height(12.dp))
    }
}
