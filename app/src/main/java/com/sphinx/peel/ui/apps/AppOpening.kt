package com.sphinx.peel.ui.apps

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.sphinx.peel.engine.AppsOpenDecision
import com.sphinx.peel.engine.Boxes
import com.sphinx.peel.engine.BoxesModel
import com.sphinx.peel.engine.Stadeum
import com.sphinx.peel.engine.WorkspaceApp
import com.sphinx.peel.ui.toast.LocalToast
import com.sphinx.peel.ui.toast.ToastType
import kotlinx.coroutines.launch

/// What a tap on a listed app does, in Apps and under Chats' Apps row ([AppsOpenDecision.tap]): a workspace's page through
/// `Stadeum.openings`, as before; a linked box's app alone on its box as the member ([BoxesModel.page], docs/phases/59-box-apps.md),
/// made on the tap since its token is checked first (renewed once on a 401). One box's app opens at a time; why one did not open is
/// said as a toast, as a box's card in a tribe says it.
@Composable
fun rememberAppOpener(boxes: BoxesModel = Boxes.model): (WorkspaceApp) -> Unit {
    val openPage = LocalPageOpener.current
    val toast = LocalToast.current
    val scope = rememberCoroutineScope()
    var opening by remember { mutableStateOf(false) }
    return { app ->
        when (val tap = AppsOpenDecision.tap(app) { Stadeum.openings }) {
            is AppsOpenDecision.Tap.Page -> openPage(tap.request)
            is AppsOpenDecision.Tap.OnBox -> if (!opening) {
                opening = true
                scope.launch {
                    try {
                        val page = boxes.page(tap.app)
                        if (page != null) openPage(page) else (boxes.notice ?: boxes.problem)?.let { toast.show(it, ToastType.Error) }
                    } finally {
                        opening = false
                    }
                }
            }
            // iOS opens a page when there is one and otherwise nothing, with no word said.
            null -> {}
        }
    }
}
