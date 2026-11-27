package com.zkryn.reader.ui.reader

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.zkryn.reader.reader.Chapter
import com.zkryn.reader.reader.ChapterRecognizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ChapterRulesDialog(model: ReaderModel, close: () -> Unit) {
    var pattern by remember { mutableStateOf(model.rule) }
    var samples by remember { mutableStateOf("") }
    var previews by remember { mutableStateOf<List<Chapter>?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val valid = pattern.length <= 256 && runCatching { Regex(pattern) }.isSuccess
    fun edit(value: String) {
        pattern = value
        previews = null
        error = null
    }
    AlertDialog(onDismissRequest = close, title = { Text("章节识别") }, text = {
        Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
            Text("留空时自动识别。可用章节样本生成规则，或输入自己的正则。")
            OutlinedTextField(samples, { samples = it.take(1200) }, enabled = !loading,
                label = { Text("章节样本，每行一条") }, minLines = 2, maxLines = 4)
            TextButton(enabled = !loading && samples.isNotBlank(), onClick = {
                val inferred = ChapterRecognizer.infer(samples.lines())
                if (inferred == null) error = "需要至少两个编号不同、格式相近的标题样本"
                else edit(inferred)
            }) { Text("从样本生成规则") }
            OutlinedTextField(pattern, ::edit, enabled = !loading, isError = !valid,
                label = { Text("自定义规则") }, maxLines = 3)
            if (!valid) Text("请检查正则语法，长度上限为 256 字符。")
            TextButton(enabled = valid && !loading, onClick = {
                val requested = pattern.trim()
                loading = true
                previews = null
                error = null
                scope.launch {
                    try {
                        previews = model.previewChapters(requested)
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (failure: Exception) {
                        error = failure.localizedMessage ?: "无法生成预览"
                    } finally {
                        loading = false
                    }
                }
            }) { Text("预览匹配结果") }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            previews?.let { chapters ->
                if (chapters.isEmpty()) Text("未找到章节")
                else {
                    Text(if (chapters.all { it.headingLength == 0 }) "已使用自动分段。"
                        else "预览至多显示 30 条标题。")
                    chapters.forEach { Text(it.title, Modifier.padding(vertical = 3.dp)) }
                }
            }
            TextButton(enabled = valid && !loading && pattern.isNotBlank() &&
                previews?.any { it.headingLength > 0 } == true, onClick = {
                model.applyChapterRule(pattern.trim(), global = true)
                close()
            }) { Text("加入全局自动规则库") }
        }
    }, confirmButton = {
        TextButton(enabled = valid && !loading, onClick = {
            model.applyChapterRule(pattern.trim(), global = false)
            close()
        }) { Text("仅对本书应用") }
    }, dismissButton = { TextButton(onClick = close) { Text("返回目录") } })
}
