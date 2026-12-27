package es.zombielawng.nom.homeandi.data

import es.zombielawng.nom.homeandi.data.local.BuiltinPromptPresets
import es.zombielawng.nom.homeandi.data.local.HostPresetDao
import es.zombielawng.nom.homeandi.data.local.HostPresetEntity
import es.zombielawng.nom.homeandi.data.local.PromptPresetDao
import es.zombielawng.nom.homeandi.data.local.PromptPresetEntity
import es.zombielawng.nom.homeandi.data.repository.PresetsRepository
import es.zombielawng.nom.homeandi.data.security.SecretStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 5.1/5.4: preset CRUD, encrypted per-preset API keys and the
 * built-in persona seeding/reset semantics. DAOs are mocks; the secret store
 * is the shared in-memory fake from [ServerPreferencesManagerTest].
 */
class PresetsRepositoryTest {

    private val hostDao: HostPresetDao = mockk(relaxed = true)
    private val promptDao: PromptPresetDao = mockk(relaxed = true)
    private val secrets = FakeSecretStore()
    private val repository = PresetsRepository(hostDao, promptDao, secrets)

    // ---------- Host presets ----------

    @Test
    fun `addHostPreset stores the API key in the secret store under the preset account`() = runTest {
        val captured = slot<HostPresetEntity>()
        coEvery { hostDao.insertHostPreset(capture(captured)) } returns Unit

        val preset = repository.addHostPreset("Home Server", "10.0.0.5", 8000, "sk-secret")

        assertEquals(SecretStore.presetAccount(preset.id), preset.keyRef)
        assertEquals("preset.${preset.id}", preset.keyRef)
        assertEquals("sk-secret", secrets.get(SecretStore.presetAccount(preset.id)))
        // The DB row only records the reference, never the raw key.
        assertEquals(preset.keyRef, captured.captured.keyRef)
    }

    @Test
    fun `addHostPreset with blank key stores no secret`() = runTest {
        val preset = repository.addHostPreset("LAN", "192.168.1.5", 8000, "   ")

        assertNull(preset.keyRef)
        assertTrue(secrets.values.isEmpty())
    }

    @Test
    fun `getHostPresetApiKey reads through the keyRef and returns null without one`() = runTest {
        secrets.put("preset.p1", "sk-vpn")

        assertEquals(
            "sk-vpn",
            repository.getHostPresetApiKey(
                HostPresetEntity(id = "p1", name = "VPN", host = "vpn.example", keyRef = "preset.p1")
            )
        )
        assertNull(
            repository.getHostPresetApiKey(
                HostPresetEntity(id = "p2", name = "LAN", host = "10.0.0.5")
            )
        )
    }

    @Test
    fun `deleteHostPreset removes the stored secret and the row`() = runTest {
        secrets.put("preset.p1", "sk-vpn")

        repository.deleteHostPreset(
            HostPresetEntity(id = "p1", name = "VPN", host = "vpn.example", keyRef = "preset.p1")
        )

        assertNull(secrets.get("preset.p1"))
        coVerify { hostDao.deleteHostPreset(any()) }
    }

    // ---------- Prompt presets ----------

    @Test
    fun `seedBuiltinsIfEmpty seeds the five fixed-UUID built-ins when the table is empty`() = runTest {
        coEvery { promptDao.countPromptPresets() } returns 0
        val seeded = slot<List<PromptPresetEntity>>()
        coEvery { promptDao.seedPromptPresets(capture(seeded)) } returns Unit

        repository.seedBuiltinsIfEmpty()

        val presets = seeded.captured
        assertEquals(5, presets.size)
        assertTrue(presets.all { it.isBuiltIn })
        // Fixed UUIDs (iOS SystemPromptPreset parity) + rebranded default.
        assertEquals(BuiltinPromptPresets.DEFAULT_ID, presets.first().id)
        assertEquals("HomeAndI Default", presets.first().name)
        assertEquals(
            listOf(
                "11111111-1111-1111-1111-111111111111",
                "22222222-2222-2222-2222-222222222222",
                "33333333-3333-3333-3333-333333333333",
                "44444444-4444-4444-4444-444444444444",
                "55555555-5555-5555-5555-555555555555"
            ),
            presets.map { it.id }
        )
    }

    @Test
    fun `seedBuiltinsIfEmpty is a no-op when presets exist`() = runTest {
        coEvery { promptDao.countPromptPresets() } returns 5

        repository.seedBuiltinsIfEmpty()

        coVerify(exactly = 0) { promptDao.seedPromptPresets(any()) }
    }

    @Test
    fun `addPromptPreset creates a custom non-built-in persona`() = runTest {
        val captured = slot<PromptPresetEntity>()
        coEvery { promptDao.insertPromptPreset(capture(captured)) } returns Unit

        val preset = repository.addPromptPreset("Pirate", "ARR, talk like a pirate.")

        assertEquals("Pirate", captured.captured.name)
        assertEquals(false, captured.captured.isBuiltIn)
        assertEquals(preset.id, captured.captured.id)
    }

    @Test
    fun `resetPromptPresetsToDefaults wipes everything then reseeds the built-ins`() = runTest {
        val seeded = slot<List<PromptPresetEntity>>()
        coEvery { promptDao.seedPromptPresets(capture(seeded)) } returns Unit

        repository.resetPromptPresetsToDefaults()

        coVerifyOrder {
            promptDao.deleteAllPromptPresets()
            promptDao.seedPromptPresets(any())
        }
        assertEquals(5, seeded.captured.size)
    }
}