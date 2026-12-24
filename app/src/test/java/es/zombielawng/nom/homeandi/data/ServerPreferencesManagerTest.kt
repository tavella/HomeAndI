package es.zombielawng.nom.homeandi.data

import android.content.Context
import android.content.SharedPreferences
import es.zombielawng.nom.homeandi.data.preferences.ServerPreferencesManager
import es.zombielawng.nom.homeandi.data.security.SecretStore
import io.mockk.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** In-memory [SecretStore] standing in for the Keystore-backed implementation. */
class FakeSecretStore : SecretStore {
    val values = mutableMapOf<String, String>()
    override fun put(account: String, value: String) { values[account] = value }
    override fun get(account: String): String? = values[account]
    override fun delete(account: String) { values.remove(account) }
}

class ServerPreferencesManagerTest {

    private val context: Context = mockk()
    private val sharedPreferences: SharedPreferences = mockk(relaxed = true)
    private val editor: SharedPreferences.Editor = mockk(relaxed = true)
    private val secretStore: FakeSecretStore = FakeSecretStore()

    private lateinit var preferencesManager: ServerPreferencesManager

    @Before
    fun setUp() {
        every { context.getSharedPreferences("home_and_i_prefs", Context.MODE_PRIVATE) } returns sharedPreferences
        every { sharedPreferences.edit() } returns editor
        every { editor.putString(any(), any()) } returns editor
        every { editor.putInt(any(), any()) } returns editor
        every { editor.remove(any()) } returns editor

        preferencesManager = ServerPreferencesManager(context, secretStore)
    }

    @Test
    fun `getSystemPromptSync returns default prompt when no custom prompt is stored`() {
        every { sharedPreferences.getString("system_prompt_my-model", any()) } returns null
        val prompt = preferencesManager.getSystemPromptSync("my-model")
        assertEquals(ServerPreferencesManager.DEFAULT_SYSTEM_PROMPT, prompt)
    }

    @Test
    fun `getSystemPromptSync returns specific prompt when stored for model`() {
        val customPrompt = "You are a specialized math AI helper."
        every { sharedPreferences.getString("system_prompt_math-model", any()) } returns customPrompt
        val prompt = preferencesManager.getSystemPromptSync("math-model")
        assertEquals(customPrompt, prompt)
    }

    @Test
    fun `getApiKeySync returns empty string when no key is stored`() {
        every { sharedPreferences.getString("server_api_key", any()) } returns null
        assertEquals("", preferencesManager.getApiKeySync())
    }

    @Test
    fun `getApiKeySync returns stored key`() {
        every { sharedPreferences.getString("server_api_key", any()) } returns "sk-abc123"
        assertEquals("sk-abc123", preferencesManager.getApiKeySync())
    }

    @Test
    fun `legacy plaintext api key is migrated into the secret store and wiped`() {
        val ctx: Context = mockk()
        val sp: SharedPreferences = mockk(relaxed = true)
        val ed: SharedPreferences.Editor = mockk(relaxed = true)
        every { ctx.getSharedPreferences("home_and_i_prefs", Context.MODE_PRIVATE) } returns sp
        every { sp.edit() } returns ed
        every { ed.remove(any()) } returns ed
        every { sp.getString("server_api_key", null) } returns "sk-legacy"

        val store = FakeSecretStore()
        ServerPreferencesManager(ctx, store)

        assertEquals("sk-legacy", store.get(SecretStore.ACCOUNT_GLOBAL_API_KEY))
        verify { ed.remove("server_api_key") }
    }

    @Test
    fun `updateServerConfig stores api key in the secret store, not prefs`() {
        preferencesManager.updateServerConfig("127.0.0.1", 5001, "code-llama", "prompt", "  sk-abc123  ")

        assertEquals("sk-abc123", secretStore.get(SecretStore.ACCOUNT_GLOBAL_API_KEY))
        verify { editor.putString("server_api_key", any()) wasNot Called }
    }

    @Test
    fun `updateServerConfig with empty key deletes the stored secret`() {
        preferencesManager.updateServerConfig("127.0.0.1", 5001, "code-llama", "prompt", "sk-abc123")
        assertEquals("sk-abc123", secretStore.get(SecretStore.ACCOUNT_GLOBAL_API_KEY))

        preferencesManager.updateServerConfig("127.0.0.1", 5001, "code-llama", "prompt", "")

        assertNull(secretStore.get(SecretStore.ACCOUNT_GLOBAL_API_KEY))
    }

    @Test
    fun `updateServerConfig saves system prompt keyed by model name`() {
        val host = "127.0.0.1"
        val port = 5001
        val model = "code-llama"
        val customPrompt = "You are a code completion agent."

        preferencesManager.updateServerConfig(host, port, model, customPrompt)

        verify {
            editor.putString("server_host", "127.0.0.1")
            editor.putInt("server_port", 5001)
            editor.putString("server_model", "code-llama")
            editor.putString("system_prompt_code-llama", customPrompt)
            editor.putString("system_prompt", customPrompt)
            editor.apply()
        }
    }
}