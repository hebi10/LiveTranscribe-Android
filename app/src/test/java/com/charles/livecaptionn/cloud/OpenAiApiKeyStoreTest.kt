package com.charles.livecaptionn.cloud

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OpenAiApiKeyStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val alias = object : LegacyAlias {
        var present = false
        var fail = false
        override fun exists() = present
        override fun remove() {
            check(!fail)
            present = false
        }
    }
    private val storage get() = LegacyStorage(temp.root, alias)

    private fun file(name: String) = File(temp.root, name).apply {
        parentFile?.mkdirs()
        writeBytes(byteArrayOf(1, 2, 3))
    }

    @Test fun freshInstallIsHiddenAndScanDoesNotAlterAnything() {
        assertTrue(storage.scan().isEmpty())
        val history = file("transcript_history.json")
        val unknown = file("ai-models/other.part")
        val model = file("ai-models/qwen3-asr/decoder.int8.onnx.part")
        val key = file("openai-caption-key.bin")
        alias.present = true
        val models = storage.scan().single { it.kind == LegacyKind.MODELS }
        assertEquals(3L, models.bytes)
        assertTrue(model.isFile)
        assertTrue(storage.removeConfirmed(models))
        assertFalse(model.exists())
        assertTrue(history.exists() && unknown.exists() && key.exists() && alias.present)
    }

    @Test fun keyChoiceCoversOnlyTheTwoLegacyRecordsAndTheirAtomicCopies() {
        val model = file("ai-models/translation/Hy-MT2-1.8B-Q4_K_M.gguf")
        val unknown = file("openai-caption-key.bin.copy")
        alias.present = true
        val files = listOf("openai-caption-key.bin", "openai-caption-installation-id").flatMap { name ->
            listOf("", ".new", ".bak").map { file(name + it) }
        }
        val keys = storage.scan().single { it.kind == LegacyKind.CREDENTIALS }
        assertEquals(18L, keys.bytes)
        assertTrue(storage.removeConfirmed(keys))
        assertFalse(alias.present)
        assertTrue(files.none { it.exists() })
        assertTrue(model.exists() && unknown.exists())
    }

    @Test fun staleConsentAndAliasFailureRequireReinspection() {
        alias.present = true
        val old = storage.scan().single()
        val key = file("openai-caption-key.bin.bak")
        assertFalse(storage.removeConfirmed(old))
        assertTrue(alias.present && key.exists())
        alias.fail = true
        assertFalse(storage.removeConfirmed(storage.scan().single()))
        assertTrue(alias.present && key.exists())
    }

    @Test fun rejectLinkedFilesAndIntermediateDirectories() {
        val other = temp.newFolder("other")
        val target = file("other/decoder.int8.onnx")
        val history = file("transcript_history.json")
        val modelRoot = temp.newFolder("ai-models")
        Files.createSymbolicLink(modelRoot.toPath().resolve("qwen3-asr"), other.toPath())
        Files.createSymbolicLink(temp.root.toPath().resolve("openai-caption-key.bin"), history.toPath())
        val blocked = storage.scan()
        assertEquals(2, blocked.size)
        blocked.forEach {
            assertTrue(it.failed)
            assertFalse(storage.removeConfirmed(it))
        }
        assertTrue(target.exists() && history.exists())
    }
}
