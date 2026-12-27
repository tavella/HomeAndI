package es.zombielawng.nom.homeandi.data

import com.google.gson.Gson
import com.google.gson.JsonNull
import com.google.gson.JsonParser
import es.zombielawng.nom.homeandi.data.local.ChatMessageDao
import es.zombielawng.nom.homeandi.data.local.ChatSessionDao
import es.zombielawng.nom.homeandi.data.preferences.ServerPreferencesManager
import es.zombielawng.nom.homeandi.data.remote.*
import es.zombielawng.nom.homeandi.data.repository.ChatRepository
import es.zombielawng.nom.homeandi.data.repository.PresetsRepository
import es.zombielawng.nom.homeandi.util.NetworkResult
import io.mockk.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import retrofit2.Response

/**
 * Phase 6 tests: oMLX model-management ladder parity (load/unload/delete
 * fallback variants, status pre-checks, alias retries), per-model settings
 * save/reset with dual-key local caching, and best-effort profiles.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ModelManagementTest {

    private val chatSessionDao: ChatSessionDao = mockk(relaxed = true)
    private val chatMessageDao: ChatMessageDao = mockk(relaxed = true)
    private val apiService: HomeAndIApiService = mockk()
    private val preferencesManager: ServerPreferencesManager = mockk(relaxed = true)
    private val presetsRepository: PresetsRepository = mockk(relaxed = true)

    private lateinit var repository: ChatRepository

    private val gson = Gson()

    private fun <T> errorResponse(code: Int, body: String = "{\"error\": \"nope\"}"): Response<T> =
        Response.error(code, body.toResponseBody("application/json".toMediaType()))

    @Before
    fun setUp() {
        every { preferencesManager.getModelSync() } returns "qwen"
        every { preferencesManager.getSystemPromptSync(any()) } returns "You are a helpful assistant."
        coEvery { presetsRepository.getPromptPreset(any()) } returns null

        repository = ChatRepository(
            chatSessionDao = chatSessionDao,
            chatMessageDao = chatMessageDao,
            apiService = apiService,
            preferencesManager = preferencesManager,
            presetsRepository = presetsRepository,
            sseChatService = SseChatService(OkHttpClient(), baseUrl = "http://localhost:1/"),
            context = null
        )
    }

    // ---------- Helpers ----------

    /** Drives testConnection with an oMLX-shaped payload to flip isOmlxBackend + populate the alias map. */
    private suspend fun stubOmlxBackend(statusJson: String? = null) {
        coEvery { apiService.getModels() } returns Response.success(
            ModelListResponse(models = null, data = listOf(ModelData("qwen")))
        )
        coEvery { apiService.getModelsStatus() } returns Response.success(
            statusJson?.let { JsonParser.parseString(it) } ?: JsonNull.INSTANCE
        )
        repository.testConnection()
    }

    private fun statusJson(models: String) = """{"models": [$models]}"""

    // ---------- Status parsing / alias discovery ----------

    @Test
    fun `testConnection marks omlx models loaded via status and discovers aliases`() = runTest {
        val status = statusJson(
            """{"id": "qwen", "loaded": true, "model_alias": "qw", "source_model_id": "src-id"}"""
        )
        stubOmlxBackend(status)

        // The alias map is private; verify its effect through the load pre-check:
        // "qw" is loaded (alias of qwen), so loading it must be a no-op success
        // that never hits the ladder.
        val result = repository.loadModel("qw")
        assertTrue(result is NetworkResult.Success)
        coVerify(exactly = 0) { apiService.loadModelV1Path(any(), any()) }
    }

    @Test
    fun `testConnection treats state-running and loaded_instances as loaded`() = runTest {
        val status = statusJson(
            """{"id": "m1", "state": "running"},""" +
                """{"id": "m2", "loaded_instances": [{"id": "inst"}]}"""
        )
        stubOmlxBackend(status)

        // Both m1 and m2 report loaded; loading either must skip the ladder.
        assertTrue(repository.loadModel("m1") is NetworkResult.Success)
        assertTrue(repository.loadModel("m2") is NetworkResult.Success)
        coVerify(exactly = 0) { apiService.loadModelV1Path(any(), any()) }
    }

    // ---------- Load ladder ----------

    @Test
    fun `loadModel succeeds on the primary v1 path endpoint`() = runTest {
        stubOmlxBackend()
        coEvery { apiService.loadModelV1Path("new-model", any()) } returns Response.success(Unit)

        val result = repository.loadModel("new-model")
        assertTrue(result is NetworkResult.Success)
        coVerify(exactly = 1) { apiService.loadModelV1Path("new-model", any()) }
        coVerify(exactly = 0) { apiService.loadModelV1Action(any()) }
    }

    @Test
    fun `loadModel falls back to v1 models-load on 404`() = runTest {
        stubOmlxBackend()
        coEvery { apiService.loadModelV1Path(any(), any()) } returns errorResponse(404)
        coEvery { apiService.loadModelV1Action(any()) } returns Response.success(Unit)

        val result = repository.loadModel("new-model")
        assertTrue(result is NetworkResult.Success)
        coVerify(exactly = 1) { apiService.loadModelV1Action(match { it.model == "new-model" }) }
    }

    @Test
    fun `loadModel walks all fallbacks and reports the primary failure`() = runTest {
        stubOmlxBackend()
        coEvery { apiService.loadModelV1Path(any(), any()) } returns errorResponse(404)
        coEvery { apiService.loadModelV1Action(any()) } returns errorResponse(404)
        coEvery { apiService.loadModelApiV1Action(any()) } returns errorResponse(404)
        coEvery { apiService.loadModelOmlx(any()) } returns errorResponse(404)
        coEvery { apiService.loadModelApiPath(any(), any()) } returns errorResponse(404)

        val result = repository.loadModel("new-model")
        assertTrue(result is NetworkResult.Error)
    }

    @Test
    fun `loadModel percent-encodes the path segment but keeps slashes`() = runTest {
        stubOmlxBackend()
        coEvery { apiService.loadModelV1Path(any(), any()) } returns Response.success(Unit)

        repository.loadModel("org/model name")
        coVerify { apiService.loadModelV1Path("org/model%20name", any()) }
    }

    // ---------- Unload ladder ----------

    @Test
    fun `unloadModel skips the ladder when the model is already unloaded`() = runTest {
        // Status reports nothing loaded.
        stubOmlxBackend(statusJson("""{"id": "qwen", "loaded": false}"""))

        val result = repository.unloadModel("qwen")
        assertTrue(result is NetworkResult.Success)
        coVerify(exactly = 0) { apiService.unloadModelV1Path(any(), any()) }
    }

    @Test
    fun `unloadModel treats HTTP 400 as already-unloaded success`() = runTest {
        stubOmlxBackend(statusJson("""{"id": "qwen", "loaded": true}"""))
        coEvery { apiService.unloadModelV1Path(any(), any()) } returns errorResponse(400)

        val result = repository.unloadModel("qwen")
        assertTrue(result is NetworkResult.Success)
    }

    @Test
    fun `unloadModel falls back through the ladder on 404`() = runTest {
        stubOmlxBackend(statusJson("""{"id": "qwen", "loaded": true}"""))
        coEvery { apiService.unloadModelV1Path(any(), any()) } returns errorResponse(404)
        coEvery { apiService.unloadModelV1Action(any()) } returns Response.success(Unit)

        val result = repository.unloadModel("qwen")
        assertTrue(result is NetworkResult.Success)
        coVerify(exactly = 1) { apiService.unloadModelV1Action(match { it.model == "qwen" }) }
    }

    // ---------- Delete ladder ----------

    @Test
    fun `deleteModel succeeds on the primary endpoint`() = runTest {
        stubOmlxBackend()
        coEvery { apiService.deleteModel(any()) } returns Response.success(Unit)

        val result = repository.deleteModel("qwen")
        assertTrue(result is NetworkResult.Success)
    }

    @Test
    fun `deleteModel falls back to hf delete with the short name on 404`() = runTest {
        stubOmlxBackend()
        coEvery { apiService.deleteModel(any()) } returns errorResponse(404)
        coEvery { apiService.deleteModelHf(any()) } returns Response.success(Unit)

        val result = repository.deleteModel("org/model-name")
        assertTrue(result is NetworkResult.Success)
        // iOS order: admin/api/hf/models/{shortName} first; shortName = after last "/".
        coVerify(exactly = 1) { apiService.deleteModelHf("model-name") }
    }

    @Test
    fun `deleteModel walks all seven fallbacks on 404`() = runTest {
        stubOmlxBackend()
        coEvery { apiService.deleteModel(any()) } returns errorResponse(404)
        coEvery { apiService.deleteModelHf(any()) } returns errorResponse(404)
        coEvery { apiService.deleteModelOmlx(any()) } returns errorResponse(404)
        coEvery { apiService.deleteModelV1Delete(any()) } returns errorResponse(404)
        coEvery { apiService.deleteModelV1DeleteAction() } returns errorResponse(404)
        coEvery { apiService.deleteModelApiV1(any()) } returns errorResponse(404)

        val result = repository.deleteModel("qwen")
        assertTrue(result is NetworkResult.Error)
    }

    // ---------- Settings ----------

    @Test
    fun `updateModelSettings caches under both id and alias target on success`() = runTest {
        val status = statusJson(
            """{"id": "qwen", "loaded": true, "model_alias": "qw"}"""
        )
        stubOmlxBackend(status)
        val settings = OmlxModelSettings(temperature = 0.5, maxContextWindow = 8192)
        coEvery { apiService.updateModelSettings(any(), any()) } returns Response.success(
            OmlxUpdateSettingsResponse(success = true, modelId = "qwen", settings = settings)
        )

        val result = repository.updateModelSettings("qw", settings)
        assertTrue(result.serverConfirmed)
        // Dual-key cache: requested id "qw" + alias target "qwen".
        verify(exactly = 1) { preferencesManager.saveModelSettings("qw", any()) }
        verify(exactly = 1) { preferencesManager.saveModelSettings("qwen", any()) }
    }

    @Test
    fun `updateModelSettings still caches locally when the server PUT fails`() = runTest {
        stubOmlxBackend()
        val settings = OmlxModelSettings(temperature = 0.3)
        coEvery { apiService.updateModelSettings(any(), any()) } returns errorResponse(500)

        val result = repository.updateModelSettings("qwen", settings)
        assertFalse(result.serverConfirmed)
        verify(exactly = 1) { preferencesManager.saveModelSettings("qwen", settings) }
    }

    @Test
    fun `updateModelSettings strips activeProfileName from the wire payload`() = runTest {
        stubOmlxBackend()
        val settings = OmlxModelSettings(temperature = 0.5, activeProfileName = "fast")
        coEvery { apiService.updateModelSettings(any(), any()) } returns Response.success(
            OmlxUpdateSettingsResponse(success = true, settings = OmlxModelSettings(temperature = 0.5))
        )

        val result = repository.updateModelSettings("qwen", settings)
        // The oMLX schema rejects active_profile_name (422 extra_forbidden):
        // the PUT body must not carry it, but the cached result keeps it so
        // the ACTIVE badge survives a manual save.
        val slot = slot<OmlxModelSettings>()
        coVerify { apiService.updateModelSettings(any(), capture(slot)) }
        assertNull(slot.captured.activeProfileName)
        assertEquals(0.5, slot.captured.temperature!!, 0.0)
        assertEquals("fast", result.settings.activeProfileName)
    }

    @Test
    fun `resetModelSettings caches the server defaults on success`() = runTest {
        stubOmlxBackend()
        val defaults = OmlxModelSettings(modelAlias = "qwen", temperature = 0.7, topP = 1.0)
        coEvery { apiService.resetModelSettings(any()) } returns Response.success(
            OmlxUpdateSettingsResponse(success = true, settings = defaults)
        )

        val result = repository.resetModelSettings("qwen")
        assertTrue(result is NetworkResult.Success)
        verify { preferencesManager.saveModelSettings("qwen", defaults) }
    }

    // ---------- Profiles ----------

    @Test
    fun `fetchModelProfiles returns the server list`() = runTest {
        stubOmlxBackend()
        coEvery { apiService.fetchModelProfiles(any()) } returns Response.success(
            OmlxProfilesResponse(
                profiles = listOf(
                    OmlxProfile(name = "fast", settings = OmlxModelSettings(temperature = 0.2))
                )
            )
        )

        val profiles = repository.fetchModelProfiles("qwen")
        assertEquals(1, profiles.size)
        assertEquals("fast", profiles[0].name)
    }

    @Test
    fun `fetchModelProfiles degrades to an empty list on errors`() = runTest {
        stubOmlxBackend()
        coEvery { apiService.fetchModelProfiles(any()) } returns errorResponse(500)
        assertTrue(repository.fetchModelProfiles("qwen").isEmpty())

        coEvery { apiService.fetchModelProfiles(any()) } throws RuntimeException("boom")
        assertTrue(repository.fetchModelProfiles("qwen").isEmpty())
    }

    @Test
    fun `applyModelProfile caches the returned settings`() = runTest {
        stubOmlxBackend()
        val applied = OmlxModelSettings(temperature = 0.1, activeProfileName = "fast")
        coEvery { apiService.applyModelProfile(any(), any()) } returns Response.success(
            OmlxUpdateSettingsResponse(success = true, settings = applied)
        )

        val result = repository.applyModelProfile("qwen", "fast")
        assertTrue(result is NetworkResult.Success)
        assertEquals(0.1, (result as NetworkResult.Success).data.temperature!!, 0.0)
        verify { preferencesManager.saveModelSettings("qwen", applied) }
    }

    // ---------- Gson DTO parity ----------

    @Test
    fun `settings serialize omitting nulls and use snake_case wire names`() {
        val json = gson.toJson(OmlxModelSettings(maxContextWindow = 8192, mtpEnabled = true))
        val obj = JsonParser.parseString(json).asJsonObject
        assertEquals(8192, obj.get("max_context_window").asInt)
        assertTrue(obj.get("mtp_enabled").asBoolean)
        // iOS toDictionary() nil-skip parity: unset fields never appear.
        assertFalse(obj.has("temperature"))
        assertFalse(obj.has("model_alias"))
        assertFalse(obj.has("top_p"))
    }

    @Test
    fun `settings deserialize missing fields as null`() {
        val settings = gson.fromJson(
            """{"temperature": 0.4, "qwen35_ane_prefill_enabled": true}""",
            OmlxModelSettings::class.java
        )
        assertEquals(0.4, settings.temperature!!, 0.0)
        assertTrue(settings.qwen35AnePrefillEnabled!!)
        assertNull(settings.maxTokens)
        assertNull(settings.topP)
        assertNull(settings.activeProfileName)
    }

    @Test
    fun `update settings response uses snake_case model_id and requires_reload`() {
        val response = gson.fromJson(
            """{"success": true, "model_id": "qwen", "requires_reload": false}""",
            OmlxUpdateSettingsResponse::class.java
        )
        assertEquals("qwen", response.modelId)
        assertEquals(false, response.requiresReload)
    }
}