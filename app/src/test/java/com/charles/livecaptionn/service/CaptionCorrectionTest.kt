package com.charles.livecaptionn.service

import com.charles.livecaptionn.settings.CorrectionHighlightPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptionCorrectionTest {
    @Test fun aRewriteMayRestyleButCannotInventAmountsChangeUnitsOrRemoveProhibitions() {
        assertTrue(acceptableCaptionCorrection("회의는 열두 시입니다.", "회의는 12시입니다."))
        assertFalse(acceptableCaptionCorrection("회의가 세 시에 시작됩니다.", "회의는 9시에 시작합니다."))
        assertFalse(acceptableCaptionCorrection("배송비는 무료입니다.", "배송비는 5000원입니다."))
        assertFalse(acceptableCaptionCorrection("10분 걸려요.", "10시간 걸립니다."))
        assertFalse(acceptableCaptionCorrection("입장해도 안됩니다.", "입장해도 됩니다."))
        assertFalse(acceptableCaptionCorrection("사용하면 안돼요.", "사용하면 돼요."))
        assertFalse(acceptableCaptionCorrection("버튼을 누르지 마세요.", "버튼을 누르세요."))
        assertTrue(acceptableCaptionCorrection("안내를 확인해 주세요.", "안내를 확인하세요."))
    }

    @Test fun anOptionalRewriteCannotReplaceAmountsNamesOrReverseAnExplicitNegative() {
        assertFalse(acceptableCaptionCorrection("가격은 1,500원입니다.", "가격은 1,200원이에요."))
        assertFalse(acceptableCaptionCorrection("기온은 -3.5도입니다.", "기온은 3.5도입니다."))
        assertFalse(acceptableCaptionCorrection("비중은 10%입니다.", "비중은 10입니다."))
        assertFalse(acceptableCaptionCorrection("Pixel 8을 비교합니다.", "Galaxy 8을 비교합니다."))
        assertFalse(acceptableCaptionCorrection("수정할 수 없습니다.", "수정할 수 있습니다."))
        assertFalse(acceptableCaptionCorrection("업로드했습니다.", "업로드하지 않았습니다."))
        assertTrue(acceptableCaptionCorrection("값은 1,500원입니다.", "가격은 1500원입니다."))
        assertTrue(acceptableCaptionCorrection("Pixel 8을 볼 수 없습니다.", "Pixel 8을 확인할 수 없어요."))
    }

    @Test fun anInFlightCorrectionCannotRewritePausedOrSupersededText() {
        val line = CaptionRuntimeLine(7L, "Hello", "안녕", isFinal = true)
        val state = CaptionRuntimeState(sessionId = 3L, running = true, transcriptLines = listOf(line))
        for (changed in listOf(state.copy(paused = true), state.copy(recognizing = true),
                state.copy(translating = true), state.copy(transcriptLines = listOf(line, line.copy(id = 8L))))) {
            assertEquals(changed, applyCaptionCorrection(changed, 3L, 7L, "안녕", "안녕하세요", 0, false))
        }
    }

    @Test fun onlyRevisedWordsAreMarked() {
        val old = "오늘 회의는 오후 세 시에 시작될 것입니다."
        val revised = "오늘 회의는 오후 3시에 시작합니다."
        val ranges = correctionChangedRanges(old, revised)
        val marked = ranges.map { revised.substring(it.start, it.endExclusive) }
        assertEquals(listOf("3시에", "시작합니다."), marked)
        assertFalse(marked.any { it.contains("회의는") || it == "오후" })
    }

    @Test fun noChangesAndEmptyAreNeverHighlighted() {
        assertTrue(correctionChangedRanges("같은 문장", "같은 문장").isEmpty())
        assertTrue(correctionChangedRanges("단어", " ").isEmpty())
        assertFalse(acceptableCaptionCorrection("안녕하세요.", "안녕하세요."))
        assertFalse(acceptableCaptionCorrection("안녕하세요.", "번역: 안녕하세요."))
    }

    @Test fun finalSameSessionIsRevisedAndExpiredWithoutResettingText() {
        val original = "회의가 세 시에 시작됩니다."
        val corrected = "회의는 3시에 시작합니다."
        val line = CaptionRuntimeLine(id = 19L, originalText = "Meeting starts at three.",
            translatedText = original, isFinal = true, finalTranslationCommitted = true)
        val state = CaptionRuntimeState(running = true, sessionId = 5L,
            transcriptLines = listOf(line), translatedText = original)
        val applied = applyCaptionCorrection(state, 5L, 19L, original, corrected, 12345L, true)
        assertEquals(corrected, applied.transcriptLines.single().translatedText)
        assertEquals(corrected, applied.translatedText)
        assertTrue(applied.transcriptLines.single().correctionRanges.isNotEmpty())
        assertEquals(12345L, applied.transcriptLines.single().correctionHighlightUntilMs)
        assertEquals(state, applyCaptionCorrection(state, 4L, 19L, original, corrected, 12345L, true))
        assertEquals(state, applyCaptionCorrection(state, 5L, 20L, original, corrected, 12345L, true))
        assertEquals(applied, expireCaptionCorrection(applied, 5L, 19L, 11111L))
        val expired = expireCaptionCorrection(applied, 5L, 19L, 12345L)
        assertTrue(expired.transcriptLines.single().correctionRanges.isEmpty())
        assertEquals(corrected, expired.transcriptLines.single().translatedText)
        assertEquals(corrected, expired.translatedText)
        assertEquals(expired, applyCaptionCorrection(expired, 5L, 19L, original, "다른 문장", 2L, true))
    }

    @Test fun cancelledOrUncommittedCaptionsCannotBeRefined() {
        val line = CaptionRuntimeLine(id = 2L, originalText = "test", translatedText = "이것은 테스트입니다.",
            isFinal = false, finalTranslationCommitted = false)
        val running = CaptionRuntimeState(running = true, sessionId = 7L, transcriptLines = listOf(line))
        assertEquals(running, applyCaptionCorrection(running, 7L, 2L, line.translatedText,
            "테스트입니다.", 1000L, true))
        val committed = running.copy(transcriptLines = listOf(line.copy(isFinal = true, finalTranslationCommitted = true)))
        assertEquals(committed, applyCaptionCorrection(committed.copy(stopping = true), 7L, 2L,
            line.translatedText, "테스트입니다.", 1000L, true).copy(stopping = false))
    }

    @Test fun colorAndDurationSettingsAreSanitized() {
        assertEquals("#30C46C", CorrectionHighlightPalette.normalizeColor("not-a-color"))
        assertEquals("#3B82F6", CorrectionHighlightPalette.normalizeColor("#3b82f6"))
        assertEquals(1000, CorrectionHighlightPalette.normalizeDuration(10_000))
        assertEquals(1500, CorrectionHighlightPalette.normalizeDuration(1500))
    }
}
