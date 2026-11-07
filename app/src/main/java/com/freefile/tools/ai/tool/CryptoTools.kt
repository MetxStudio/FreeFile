package com.freefile.tools.ai.tool

import com.freefile.security.FileCrypto
import com.freefile.tools.ai.model.ErrorCode
import com.freefile.tools.ai.model.PreviewItem
import com.freefile.tools.ai.model.ToolPermission
import com.freefile.tools.ai.model.ToolProgress
import com.freefile.tools.ai.model.ToolResult
import com.freefile.tools.ai.model.WritePreview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import com.freefile.tools.ai.tool.ToolArgs.bool
import com.freefile.tools.ai.tool.ToolArgs.str
import com.freefile.tools.ai.tool.ToolArgs.strList
import java.io.File
import java.util.Arrays

/** 加密 / 解密工具（独立 FileCrypto 引擎）。 */

// ------------------------------------------------------------------ encrypt

class EncryptTool : AgentTool {
    override val name = "encrypt"
    override val description =
        "用 AES-256-GCM 加密单个或多个文件，生成 `.cry` 文件（文件名加 .cry 后缀）。" +
            "需要用户提供密码（从指令中提取）。可选择加密成功后删除源文件。" +
            "敏感写操作，必须确认，可撤销。"
    override val permission = ToolPermission.WRITE
    override val write = true
    override val undoable = true

    override fun parameters(): JSONObject = JSONObject()
        .put("type", "object")
        .put(
            "properties",
            JSONObject()
                .put("paths", JSONObject().put("type", "array").put("items", JSONObject().put("type", "string"))
                    .put("description", "要加密的文件绝对路径列表（仅支持本地真实文件）"))
                .put("password", JSONObject().put("type", "string").put("description", "加密密码。必须由用户明确提供，AI 不得猜测或生成"))
                .put("delete_source", JSONObject().put("type", "boolean")
                    .put("description", "加密成功后是否删除源文件；默认 false（保留源文件）"))
        )
        .put("required", JSONArray(listOf("paths", "password")))

    override suspend fun dispatch(args: JSONObject, ctx: ToolContext): ToolResult {
        val rawPaths = args.strList("paths").distinct()
        val password = args.str("password", "")
        val deleteSource = args.bool("delete_source", false)

        if (rawPaths.isEmpty()) return ToolResult.error(ErrorCode.INVALID_ARGS, "需要 paths")
        if (password.isBlank()) return ToolResult.error(ErrorCode.INVALID_ARGS, "需要 password（请从用户指令中提取密码）")

        // 仅支持本地真实文件
        val bad = rawPaths.filter { it.startsWith("remote://") || it.contains('#') }
        if (bad.isNotEmpty()) return ToolResult.error(
            ErrorCode.INVALID_ARGS,
            "远程位置/压缩包内文件不能加密：${bad.joinToString(";")}"
        )

        val existingFiles = rawPaths.map { File(it) }.filter { it.isFile }
        val items = existingFiles.map { f ->
            PreviewItem(path = f.absolutePath, name = f.name, size = f.length(), isDirectory = false)
        }
        if (items.isEmpty()) return ToolResult.error(ErrorCode.NOT_FOUND, "没有找到有效的文件")

        val firstParent = existingFiles.first().parentFile?.absolutePath ?: "/"
        val preview = WritePreview(
            token = ctx.gate.newToken(),
            toolName = name,
            title = if (deleteSource) "加密（并删除源文件）" else "加密文件",
            items = items,
            destination = firstParent,
            destinationEditable = false,
            destinationLabel = "加密输出目录",
            conflicts = emptyList(),
            destructive = deleteSource,
            undoable = deleteSource,
            bulk = items.size > 1,
            extras = mapOf("delete_source" to deleteSource.toString())
        )

        val approval = ctx.gate.request(preview) ?: return ToolResult.cancelledByUser()

        val ok = mutableListOf<String>()
        val fail = mutableListOf<String>()
        val chosenPaths = items.filter { approval.selectedPaths.contains(it.path) }.map { it.path }

        val pwdArr = password.toCharArray()
        try {
            for ((idx, rawPath) in chosenPaths.withIndex()) {
                if (ctx.isCancelled()) break
                val file = File(rawPath)
                if (!file.isFile) { fail += "$rawPath：不存在"; continue }

                val destCheck = PathGuard.checkWrite(ctx.appContext, file.parentFile?.absolutePath ?: file.absolutePath)
                if (!destCheck.allowed) { fail += "$rawPath：${destCheck.reason}"; continue }

                try {
                    val output = FileCrypto.encryptedOutputFor(file)
                    FileCrypto.encrypt(file, output, pwdArr) { p ->
                        ctx.onProgress(
                            ToolProgress(
                                toolName = name,
                                filesDone = idx,
                                totalFiles = chosenPaths.size,
                                current = "${file.name}：$p%"
                            )
                        )
                    }
                    if (deleteSource) {
                        withContext(Dispatchers.IO) { file.delete() }
                    }
                    ok += output.absolutePath
                } catch (e: FileCrypto.CryptoException) {
                    fail += "$rawPath：${e.message}"
                } catch (e: Throwable) {
                    fail += "$rawPath：${e.message}"
                }
            }
        } finally {
            Arrays.fill(pwdArr, '\u0000')
        }

        val result = JSONObject()
            .put("ok", JSONArray(ok))
            .put("failed", JSONArray(fail))
            .put("delete_source", deleteSource)
        val summary = buildString {
            append("加密完成。")
            if (ok.isNotEmpty()) append("成功：${ok.size} 个（")
                .append(ok.joinToString(", ") { File(it).name }).append("）。")
            if (fail.isNotEmpty()) append("失败：${fail.joinToString("；")}。")
        }
        return ToolResult.ok(result, summary)
    }
}

// ------------------------------------------------------------------ decrypt

class DecryptTool : AgentTool {
    override val name = "decrypt"
    override val description =
        "用密码解密 `.cry` 文件，还原出原始文件名与内容（输出到源文件同目录）。" +
            "密码错误或文件损坏时返回失败，绝不输出任何明文。" +
            "敏感写操作，必须确认，可撤销。"
    override val permission = ToolPermission.WRITE
    override val write = true
    override val undoable = true

    override fun parameters(): JSONObject = JSONObject()
        .put("type", "object")
        .put(
            "properties",
            JSONObject()
                .put("paths", JSONObject().put("type", "array").put("items", JSONObject().put("type", "string"))
                    .put("description", ".cry 加密文件的绝对路径列表（仅支持本地真实 .cry 文件）"))
                .put("password", JSONObject().put("type", "string").put("description", "解密密码。必须由用户明确提供"))
        )
        .put("required", JSONArray(listOf("paths", "password")))

    override suspend fun dispatch(args: JSONObject, ctx: ToolContext): ToolResult {
        val rawPaths = args.strList("paths").distinct()
        val password = args.str("password", "")

        if (rawPaths.isEmpty()) return ToolResult.error(ErrorCode.INVALID_ARGS, "需要 paths")
        if (password.isBlank()) return ToolResult.error(ErrorCode.INVALID_ARGS, "需要 password（请从用户指令中提取密码）")

        val bad = rawPaths.filter { it.startsWith("remote://") || it.contains('#') }
        if (bad.isNotEmpty()) return ToolResult.error(
            ErrorCode.INVALID_ARGS,
            "远程位置/压缩包内文件不能解密：${bad.joinToString(";")}"
        )

        val validFiles = rawPaths.map { File(it) }
            .filter { it.isFile && FileCrypto.isEncryptedFile(it.name) }
        if (validFiles.isEmpty()) {
            val invalid = rawPaths.mapNotNull { p ->
                val f = File(p)
                when {
                    !f.isFile -> "$p：不存在"
                    !FileCrypto.isEncryptedFile(f.name) -> "$p：不是 .cry 文件"
                    else -> null
                }
            }
            return ToolResult.error(ErrorCode.NOT_FOUND, "没有有效的 .cry 文件：${invalid.joinToString("；")}")
        }

        val items = validFiles.map { f ->
            PreviewItem(path = f.absolutePath, name = f.name, size = f.length(), isDirectory = false)
        }
        val firstParent = validFiles.first().parentFile?.absolutePath ?: "/"
        val preview = WritePreview(
            token = ctx.gate.newToken(),
            toolName = name,
            title = "解密 .cry 文件",
            items = items,
            destination = firstParent,
            destinationEditable = false,
            destinationLabel = "解密输出目录",
            conflicts = emptyList(),
            destructive = false,
            bulk = items.size > 1
        )

        val approval = ctx.gate.request(preview) ?: return ToolResult.cancelledByUser()

        val ok = mutableListOf<String>()
        val fail = mutableListOf<String>()
        val chosenPaths = items.filter { approval.selectedPaths.contains(it.path) }.map { it.path }

        val pwdArr = password.toCharArray()
        try {
            for ((idx, rawPath) in chosenPaths.withIndex()) {
                if (ctx.isCancelled()) break
                val file = File(rawPath)
                if (!file.isFile) { fail += "$rawPath：不存在"; continue }
                if (!FileCrypto.isEncryptedFile(file.name)) { fail += "$rawPath：不是 .cry 文件"; continue }

                try {
                    val outputDir = file.parentFile ?: File("/")
                    val outFile = FileCrypto.decrypt(file, outputDir, pwdArr) { p ->
                        ctx.onProgress(
                            ToolProgress(
                                toolName = name,
                                filesDone = idx,
                                totalFiles = chosenPaths.size,
                                current = "${file.name}：$p%"
                            )
                        )
                    }
                    ok += outFile.absolutePath
                } catch (e: FileCrypto.CryptoException) {
                    fail += "$rawPath：${e.message}"
                } catch (e: Throwable) {
                    fail += "$rawPath：${e.message}"
                }
            }
        } finally {
            Arrays.fill(pwdArr, '\u0000')
        }

        val result = JSONObject()
            .put("ok", JSONArray(ok))
            .put("failed", JSONArray(fail))
        val summary = buildString {
            append("解密完成。")
            if (ok.isNotEmpty()) append("成功：${ok.size} 个（")
                .append(ok.joinToString(", ") { File(it).name }).append("）。")
            if (fail.isNotEmpty()) append("失败：${fail.joinToString("；")}。")
        }
        return ToolResult.ok(result, summary)
    }
}
