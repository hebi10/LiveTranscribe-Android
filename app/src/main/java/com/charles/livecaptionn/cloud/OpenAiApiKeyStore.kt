package com.charles.livecaptionn.cloud

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.security.KeyStore

internal enum class LegacyKind { MODELS, CREDENTIALS }

internal data class LegacyStamp(val size: Long, val modified: Long, val identity: String)
internal data class LegacyItem(
    val kind: LegacyKind,
    val files: Map<String, LegacyStamp> = emptyMap(),
    val aliasPresent: Boolean = false,
    val failed: Boolean = false
) {
    val bytes: Long get() = files.values.sumOf { it.size }
}

internal interface LegacyAlias {
    fun exists(): Boolean
    fun remove()
}

private object PreviousKey : LegacyAlias {
    private const val ALIAS = "live-transcribe-openai-key-v1"
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    override fun exists() = store().containsAlias(ALIAS)
    override fun remove() = store().deleteEntry(ALIAS)
}

/** Version 38 only. Never open old credentials, walk directories or remove a directory. */
internal class LegacyStorage(noBackupDirectory: File, private val alias: LegacyAlias = PreviousKey) {
    private val root = noBackupDirectory.toPath()

    private fun names(kind: LegacyKind): List<String> = when (kind) {
        LegacyKind.MODELS -> listOf(
            "qwen3-asr/conv_frontend.onnx",
            "qwen3-asr/decoder.int8.onnx",
            "qwen3-asr/encoder.int8.onnx",
            "qwen3-asr/tokenizer/merges.txt",
            "qwen3-asr/tokenizer/tokenizer_config.json",
            "qwen3-asr/tokenizer/vocab.json",
            "translation/Hy-MT2-1.8B-Q4_K_M.gguf"
        ).flatMap { listOf("ai-models/$it", "ai-models/$it.part") }
        LegacyKind.CREDENTIALS -> listOf("openai-caption-key.bin", "openai-caption-installation-id")
            .flatMap { listOf(it, "$it.new", "$it.bak") }
    }

    private fun attributes(path: Path): BasicFileAttributes =
        Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)

    private fun inspect(name: String): LegacyStamp? {
        check(attributes(root).isDirectory)
        val components = name.split('/')
        var path = root
        try {
            for (component in components.dropLast(1)) {
                path = path.resolve(component)
                check(attributes(path).isDirectory)
            }
            val file = attributes(path.resolve(components.last()))
            check(file.isRegularFile)
            return LegacyStamp(file.size(), file.lastModifiedTime().toMillis(), file.fileKey().toString())
        } catch (_: NoSuchFileException) {
            return null
        }
    }

    private fun inspect(kind: LegacyKind): LegacyItem {
        val files = names(kind).mapNotNull { name -> inspect(name)?.let { name to it } }.toMap()
        return LegacyItem(kind, files, kind == LegacyKind.CREDENTIALS && alias.exists())
    }

    fun scan(): List<LegacyItem> = LegacyKind.entries.mapNotNull { kind ->
        try {
            inspect(kind).takeIf { it.files.isNotEmpty() || it.aliasPresent }
        } catch (_: Exception) {
            LegacyItem(kind, failed = true)
        }
    }

    fun removeConfirmed(item: LegacyItem): Boolean = try {
        // Always derive targets from the fixed catalog. Any change invalidates confirmation.
        val current = inspect(item.kind)
        check(!item.failed && item == current)
        if (current.aliasPresent) alias.remove()
        for ((name, stamp) in current.files) {
            check(inspect(name) == stamp)
            Files.delete(root.resolve(name))
        }
        val after = inspect(item.kind)
        after.files.isEmpty() && !after.aliasPresent
    } catch (_: Exception) {
        false
    }
}
