package es.zombielawng.nom.homeandi.ui

import es.zombielawng.nom.homeandi.data.remote.OmlxModelSettings
import es.zombielawng.nom.homeandi.ui.settings.ModelSettingsForm
import org.junit.Assert.*
import org.junit.Test

/**
 * Phase 6.2: form-state mapping parity with iOS `ModelSettingsViewModel`
 * (buildSettings clamping + populateFields defaults + reset fallbacks).
 */
class ModelSettingsFormTest {

    @Test
    fun `blank and auto values become null in toSettings`() {
        val settings = ModelSettingsForm().toSettings()
        assertNull(settings.modelAlias)
        assertNull(settings.modelTypeOverride) // "auto" → null (iOS parity)
        assertNull(settings.maxContextWindow)
        assertNull(settings.maxTokens)
        assertNull(settings.topK)
        // Field defaults survive as explicit values.
        assertEquals(0.7, settings.temperature!!, 0.0)
        assertEquals(1.0, settings.topP!!, 0.0)
    }

    @Test
    fun `temperature and topP are clamped to iOS ranges`() {
        val high = ModelSettingsForm(temperatureText = "2.5", topPText = "1.5").toSettings()
        assertEquals(2.0, high.temperature!!, 0.0)
        assertEquals(1.0, high.topP!!, 0.0)

        val low = ModelSettingsForm(temperatureText = "-1", topPText = "-0.5").toSettings()
        assertEquals(0.0, low.temperature!!, 0.0)
        assertEquals(0.0, low.topP!!, 0.0)
    }

    @Test
    fun `unparseable numbers fall back to defaults or null`() {
        val settings = ModelSettingsForm(
            temperatureText = "abc",
            topPText = "",
            maxTokensText = "not-a-number"
        ).toSettings()
        assertEquals(0.7, settings.temperature!!, 0.0)
        assertEquals(1.0, settings.topP!!, 0.0)
        assertNull(settings.maxTokens)
    }

    @Test
    fun `alias is trimmed and numeric fields parse`() {
        val settings = ModelSettingsForm(
            modelAlias = "  qw  ",
            contextWindowText = "8192",
            maxTokensText = "2048",
            topKText = "40",
            minPText = "0.05",
            repetitionPenaltyText = "1.1",
            presencePenaltyText = "0.3",
            ttlSecondsText = "600",
            modelTypeOverride = "chat"
        ).toSettings()
        assertEquals("qw", settings.modelAlias)
        assertEquals(8192, settings.maxContextWindow)
        assertEquals(2048, settings.maxTokens)
        assertEquals(40, settings.topK)
        assertEquals(0.05, settings.minP!!, 0.0)
        assertEquals(1.1, settings.repetitionPenalty!!, 0.0)
        assertEquals(0.3, settings.presencePenalty!!, 0.0)
        assertEquals(600, settings.ttlSeconds)
        assertEquals("chat", settings.modelTypeOverride)
    }

    @Test
    fun `fromSettings(null) applies iOS field defaults`() {
        val form = ModelSettingsForm.fromSettings(null)
        assertEquals("", form.modelAlias)
        assertEquals("auto", form.modelTypeOverride)
        assertEquals("0.7", form.temperatureText)
        assertEquals("1.0", form.topPText)
        assertEquals("4096", form.thinkingBudgetText)
        assertEquals("4", form.mtpAdaptiveDepthText)
        assertEquals(4.0, form.turboquantKvBits, 0.0)
        assertFalse(form.enableThinking)
        assertFalse(form.mtpEnabled)
        assertNull(form.activeProfileName)
    }

    @Test
    fun `fromSettings round-trips a fully populated settings object`() {
        val original = OmlxModelSettings(
            modelAlias = "qw",
            modelTypeOverride = "vlm",
            maxContextWindow = 16384,
            maxTokens = 4096,
            temperature = 0.35,
            topP = 0.9,
            topK = 20,
            minP = 0.02,
            repetitionPenalty = 1.05,
            presencePenalty = 0.1,
            ttlSeconds = 300,
            enableThinking = true,
            thinkingBudgetEnabled = true,
            thinkingBudgetTokens = 2048,
            mtpEnabled = true,
            mtpAdaptiveMaxDepth = 6,
            turboquantKvEnabled = true,
            turboquantKvBits = 8.0,
            dflashEnabled = true,
            qwen35AnePrefillEnabled = true,
            forceSampling = true,
            maxToolResultTokens = 512,
            isPinned = true,
            isFavorite = true,
            activeProfileName = "fast"
        )
        val restored = ModelSettingsForm.fromSettings(original).toSettings()
        assertEquals(original, restored)
    }

    @Test
    fun `resetDefaults matches iOS catch-block fallbacks`() {
        val form = ModelSettingsForm.resetDefaults("org/model-x")
        assertEquals("org/model-x", form.modelAlias)
        assertEquals("0.70", form.temperatureText)
        assertEquals("1.00", form.topPText)
        assertEquals("40", form.topKText)
    }
}