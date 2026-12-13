package com.freefile.ui.editor

import android.content.Context
import io.github.rosemoe.sora.lang.Language
import io.github.rosemoe.sora.langs.textmate.TextMateLanguage
import io.github.rosemoe.sora.langs.textmate.registry.FileProviderRegistry
import io.github.rosemoe.sora.langs.textmate.registry.GrammarRegistry
import io.github.rosemoe.sora.langs.textmate.registry.ThemeRegistry
import io.github.rosemoe.sora.langs.textmate.registry.model.DefaultGrammarDefinition
import io.github.rosemoe.sora.langs.textmate.registry.provider.AssetsFileResolver
import org.eclipse.tm4e.core.registry.IGrammarSource
import org.eclipse.tm4e.core.registry.IThemeSource
import java.nio.charset.StandardCharsets

/**
 * sora-editor 的 TextMate 语法/主题注册表管理。
 *
 * 语法文件位于 assets/textmate/<name>.json，主题位于 assets/textmate/theme/。
 * 初始化与语法创建都较重，必须在 IO 线程调用。
 */
object TextMateSupport {

    /** 语法文件名 → scopeName。markdown 依赖外部语法，加载失败时自动跳过。 */
    private val GRAMMARS = listOf(
        Triple("java", "source.java", "textmate/java.json"),
        Triple("xml", "text.xml", "textmate/xml.json"),
        Triple("json", "source.json", "textmate/json.json"),
        Triple("smali", "source.smali", "textmate/smali.json"),
        Triple("markdown", "text.html.markdown", "textmate/markdown.json")
    )

    private val THEMES = listOf("textmate/theme/dark.json", "textmate/theme/light.json")

    @Volatile
    private var initialized = false

    /** 初始化注册表（幂等）。 */
    @Synchronized
    fun ensureInitialized(context: Context) {
        if (initialized) return
        val assets = context.applicationContext.assets
        FileProviderRegistry.getInstance().addFileProvider(AssetsFileResolver(assets))
        val grammarRegistry = GrammarRegistry.getInstance()
        for ((name, scope, path) in GRAMMARS) {
            runCatching {
                val source = IGrammarSource.fromInputStream(
                    assets.open(path), path, StandardCharsets.UTF_8
                )
                val definition = DefaultGrammarDefinition.withLanguageConfiguration(
                    source, null, name, scope
                )
                grammarRegistry.loadGrammar(definition)
            }
        }
        for (path in THEMES) {
            runCatching {
                val source = IThemeSource.fromInputStream(
                    assets.open(path), path.substringAfterLast('/'), StandardCharsets.UTF_8
                )
                ThemeRegistry.getInstance().loadTheme(source, false)
            }
        }
        initialized = true
    }

    /** 切换编辑器配色（dark/light）。未初始化时忽略。 */
    @Synchronized
    fun applyTheme(dark: Boolean) {
        if (!initialized) return
        runCatching {
            ThemeRegistry.getInstance().setTheme(if (dark) "dark" else "light")
        }
    }

    /** 按文件后缀创建 TextMate 语言；无匹配语法或加载失败时返回 null（退化为纯文本）。 */
    @Synchronized
    fun languageFor(context: Context, fileName: String, dark: Boolean): Language? {
        ensureInitialized(context)
        applyTheme(dark)
        val scope = scopeNameFor(fileName) ?: return null
        return runCatching { TextMateLanguage.create(scope, false) as Language }.getOrNull()
    }

    /** 按 scopeName 创建语言，用于手动指定文件类型。 */
    @Synchronized
    fun languageForScope(context: Context, scope: String, dark: Boolean): Language? {
        ensureInitialized(context)
        applyTheme(dark)
        return runCatching { TextMateLanguage.create(scope, false) as Language }.getOrNull()
    }

    /** 文件后缀 → TextMate scopeName。 */
    fun scopeNameFor(fileName: String): String? {
        return when (fileName.substringAfterLast('.', "").lowercase()) {
            "java" -> "source.java"
            "kt", "kts" -> "source.java"
            "xml" -> "text.xml"
            "json" -> "source.json"
            "smali" -> "source.smali"
            "md", "markdown" -> "text.html.markdown"
            else -> null
        }
    }
}
