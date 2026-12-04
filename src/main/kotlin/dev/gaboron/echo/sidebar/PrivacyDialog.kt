@file:OptIn(com.moriafly.salt.ui.UnstableSaltUiApi::class)

package dev.gaboron.echo.sidebar

import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.moriafly.salt.ui.Button
import com.moriafly.salt.ui.ButtonAppearance
import com.moriafly.salt.ui.ItemDivider
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import com.moriafly.salt.ui.dialog.AdaptiveDialogSize
import com.moriafly.salt.ui.dialog.BasicAdaptiveDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

@Composable
internal fun PrivacyDialog(notice: PrivacyNotice, dismiss: () -> Unit, proceed: () -> Unit) {
    var policy by remember { mutableStateOf<PrivacyNotice.Policy?>(null) }
    var loadFailed by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(notice) {
        val document = withContext(Dispatchers.IO) {
            try {
                PrivacyNotice.policy()
            } catch (failure: IOException) {
                null
            }
        }
        if (document == null) {
            loadFailed = true
        } else if (withContext(Dispatchers.IO) { notice.isAlreadyRead(document) }) {
            proceed()
        } else {
            policy = document
        }
    }

    val document = policy
    if (document == null && !loadFailed) return
    val close = { if (!saving) dismiss() }
    BasicAdaptiveDialog(close, AdaptiveDialogSize.Max) {
        PrivacyPanel(document?.text(), saving, saveFailed, close) {
            if (document != null && !saving) {
                saving = true
                saveFailed = false
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { notice.acknowledge(document) }
                        proceed()
                    } catch (failure: IOException) {
                        saveFailed = true
                    } finally {
                        saving = false
                    }
                }
            }
        }
    }
}

@Composable
internal fun PrivacyPanel(
    markdown: String?,
    saving: Boolean,
    saveFailed: Boolean,
    dismiss: () -> Unit,
    acknowledge: () -> Unit
) {
    Column(
        Modifier.widthIn(max = 540.dp).fillMaxWidth().heightIn(max = 620.dp)
            .clip(SaltTheme.shapes.large).background(SaltTheme.colors.popup)
    ) {
        Text(
            "Echo 隐私条款",
            Modifier.padding(horizontal = 24.dp, vertical = 18.dp).semantics { heading() },
            style = SaltTheme.textStyles.largeTitle
        )
        ItemDivider()
        if (markdown == null) {
            Text(
                "无法加载隐私条款。请重新安装 Echo 后重试。",
                Modifier.padding(24.dp),
                style = SaltTheme.textStyles.main
            )
        } else {
            PrivacyText(markdown, Modifier.weight(1f, fill = false))
        }
        ItemDivider()
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (saveFailed) {
                Text("无法保存阅读确认。请检查 Echo 数据目录的写入权限后重试。", style = SaltTheme.textStyles.main)
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End)
            ) {
                Button(
                    onClick = dismiss,
                    text = if (markdown == null) "关闭" else "稍后阅读",
                    enabled = !saving,
                    appearance = ButtonAppearance.Plain
                )
                if (markdown != null) {
                    Button(
                        onClick = acknowledge,
                        text = if (saving) "正在保存…" else "我已阅读，继续",
                        enabled = !saving
                    )
                }
            }
        }
    }
}

@Composable
private fun PrivacyText(markdown: String, modifier: Modifier) {
    val scroll = rememberScrollState()
    Box(modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(scroll).padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            for (line in markdown.lineSequence().filter { it.isNotBlank() && !it.startsWith("# ") }) {
                when {
                    line.startsWith("## ") -> Text(
                        line.removePrefix("## "),
                        Modifier.semantics { heading() },
                        style = SaltTheme.textStyles.paragraph,
                        fontWeight = FontWeight.Bold
                    )
                    line.startsWith("### ") -> Text(
                        line.removePrefix("### "),
                        Modifier.semantics { heading() },
                        style = SaltTheme.textStyles.main,
                        fontWeight = FontWeight.SemiBold
                    )
                    else -> Text(line, style = SaltTheme.textStyles.paragraph)
                }
            }
        }
        VerticalScrollbar(
            rememberScrollbarAdapter(scroll),
            Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 5.dp, horizontal = 5.dp),
            style = LocalScrollbarStyle.current.copy(
                unhoverColor = SaltTheme.colors.text.copy(alpha = 0.24f),
                hoverColor = SaltTheme.colors.text.copy(alpha = 0.48f)
            )
        )
    }
}

private fun PrivacyNotice.isAlreadyRead(policy: PrivacyNotice.Policy): Boolean =
    try {
        wasRead(policy)
    } catch (failure: IOException) {
        false
    }
