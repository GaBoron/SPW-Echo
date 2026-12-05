package dev.gaboron.echo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.MaterialTheme
import androidx.compose.material.OutlinedTextField
import androidx.compose.material.Surface
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.gaboron.echo.previewapi.PreviewNumber
import java.math.BigDecimal
import kotlinx.coroutines.launch

@Composable
internal fun PreviewNumberPanel(
    numbers: Result<List<PreviewNumber>>?,
    onUpdate: suspend (PreviewNumber, BigDecimal) -> Result<ByteArray>,
    onResult: (ByteArray) -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    var applying by remember { mutableStateOf(false) }
    Surface(modifier.fillMaxHeight()) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("本页统计参数", style = MaterialTheme.typography.subtitle1)
            val fields = numbers?.getOrNull().orEmpty()
            when {
                numbers == null -> Text("等待统计结果…")
                numbers.isFailure -> Text("参数加载失败\n${numbers.exceptionOrNull()?.message}")
                fields.isEmpty() -> Text("本页没有可调参数")
                else -> fields.forEachIndexed { index, field ->
                    key(index) {
                        val original = field.value.stripTrailingZeros().toPlainString()
                        val draft = rememberTextFieldState(original)
                        val value = draft.text.toString()
                        var error by remember(value) { mutableStateOf<String?>(null) }
                        OutlinedTextField(
                            state = draft,
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text(listOf(field.label, field.unit).filter { it.isNotEmpty() }.joinToString(" / ")) },
                            enabled = !applying,
                            lineLimits = TextFieldLineLimits.SingleLine,
                            isError = error != null
                        )
                        val parsed = value.trim().toBigDecimalOrNull()
                        TextButton(enabled = !applying && value != original, onClick = {
                            if (parsed == null) {
                                error = "请输入有效的数值。"
                            } else {
                                applying = true
                                scope.launch {
                                    val update = onUpdate(field, parsed)
                                    applying = false
                                    update.fold(onResult) { error = it.message ?: "无法应用这个数值。" }
                                }
                            }
                        }) { Text("应用") }
                        error?.let { Text(it, color = MaterialTheme.colors.error) }
                    }
                }
            }
        }
    }
}
