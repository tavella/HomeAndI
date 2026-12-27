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

    // ---------- Phase 5.3: launch policy + connection honour flags ----------
    // These tests need write-then-read behaviour, so they use a stateful
    // in-memory SharedPreferences instead of the interaction-only mock above.

    private fun managerOver(fake: FakeSharedPreferences): ServerPreferencesManager {
        val ctx: Context = mockk()
        every { ctx.getSharedPreferences("home_and_i_prefs", Context.MODE_PRIVATE) } returns fake
        return ServerPreferencesManager(ctx, FakeSecretStore())
    }

    @Test
    fun `policy rule 1 - no previous connection resets to defaults and leaves the gate disarmed`() {
        val fake = FakeSharedPreferences()
        val manager = managerOver(fake)

        manager.applyConnectionSettingsPolicy()

        assertEquals(ServerPreferencesManager.DEFAULT_HOST, fake.values[ServerPreferencesManager.KEY_HOST])
        assertEquals(ServerPreferencesManager.DEFAULT_PORT, fake.values[ServerPreferencesManager.KEY_PORT])
        // The key is never written in this branch — the accessor default keeps it disarmed.
        assertEquals(false, manager.hasConfiguredConnectionSync())
    }

    @Test
    fun `policy rule 2 - a successful previous session is honoured, sanitized, and arms the gate`() {
        val fake = FakeSharedPreferences().apply {
            values[ServerPreferencesManager.KEY_LAST_SUCCESSFUL_HOST] = "https://100.79.56.51:8000/v1"
            values[ServerPreferencesManager.KEY_LAST_SUCCESSFUL_PORT] = 8000
            values[ServerPreferencesManager.KEY_WAS_LAST_CONNECTION_SUCCESSFUL] = true
        }

        managerOver(fake).applyConnectionSettingsPolicy()

        // Host is sanitized (scheme/port/path stripped) even though it was stored raw here.
        assertEquals("100.79.56.51", fake.values[ServerPreferencesManager.KEY_HOST])
        assertEquals(8000, fake.values[ServerPreferencesManager.KEY_PORT])
        assertEquals(true, fake.values[ServerPreferencesManager.KEY_HAS_CONFIGURED_CONNECTION])
    }

    @Test
    fun `policy rule 2 - an out-of-range stored port falls back to the default`() {
        val fake = FakeSharedPreferences().apply {
            values[ServerPreferencesManager.KEY_LAST_SUCCESSFUL_HOST] = "10.0.0.5"
            values[ServerPreferencesManager.KEY_LAST_SUCCESSFUL_PORT] = 99999
            values[ServerPreferencesManager.KEY_WAS_LAST_CONNECTION_SUCCESSFUL] = true
        }

        managerOver(fake).applyConnectionSettingsPolicy()

        assertEquals(ServerPreferencesManager.DEFAULT_PORT, fake.values[ServerPreferencesManager.KEY_PORT])
    }

    @Test
    fun `policy rule 3 - an unsuccessful previous attempt resets to defaults`() {
        val fake = FakeSharedPreferences().apply {
            values[ServerPreferencesManager.KEY_LAST_SUCCESSFUL_HOST] = "10.0.0.5"
            values[ServerPreferencesManager.KEY_LAST_SUCCESSFUL_PORT] = 8000
            // was_last_connection_successful stays false.
        }

        managerOver(fake).applyConnectionSettingsPolicy()

        assertEquals(ServerPreferencesManager.DEFAULT_HOST, fake.values[ServerPreferencesManager.KEY_HOST])
        assertEquals(ServerPreferencesManager.DEFAULT_PORT, fake.values[ServerPreferencesManager.KEY_PORT])
    }

    @Test
    fun `recordSuccessfulConnection arms the flag and stores the endpoint`() {
        val fake = FakeSharedPreferences()
        val manager = managerOver(fake)

        manager.recordSuccessfulConnection("10.0.0.5", 8000)

        assertEquals(true, fake.values[ServerPreferencesManager.KEY_WAS_LAST_CONNECTION_SUCCESSFUL])
        assertEquals("10.0.0.5", fake.values[ServerPreferencesManager.KEY_LAST_SUCCESSFUL_HOST])
        assertEquals(8000, fake.values[ServerPreferencesManager.KEY_LAST_SUCCESSFUL_PORT])

        manager.clearLastConnectionSuccess()
        assertEquals(false, fake.values[ServerPreferencesManager.KEY_WAS_LAST_CONNECTION_SUCCESSFUL])
    }

    @Test
    fun `syncConnectionSuccessFlag re-arms when saving the endpoint that succeeded`() {
        val fake = FakeSharedPreferences().apply {
            values[ServerPreferencesManager.KEY_LAST_SUCCESSFUL_HOST] = "10.0.0.5"
            values[ServerPreferencesManager.KEY_LAST_SUCCESSFUL_PORT] = 8000
            values[ServerPreferencesManager.KEY_HOST] = "10.0.0.5"
            values[ServerPreferencesManager.KEY_PORT] = 8000
        }
        val manager = managerOver(fake)

        manager.syncConnectionSuccessFlag("10.0.0.5", 8000)

        assertEquals(true, fake.values[ServerPreferencesManager.KEY_WAS_LAST_CONNECTION_SUCCESSFUL])
    }

    @Test
    fun `syncConnectionSuccessFlag disarms when the endpoint is edited`() {
        val fake = FakeSharedPreferences().apply {
            values[ServerPreferencesManager.KEY_LAST_SUCCESSFUL_HOST] = "10.0.0.5"
            values[ServerPreferencesManager.KEY_LAST_SUCCESSFUL_PORT] = 8000
            values[ServerPreferencesManager.KEY_HOST] = "10.0.0.5"
            values[ServerPreferencesManager.KEY_PORT] = 8000
            values[ServerPreferencesManager.KEY_WAS_LAST_CONNECTION_SUCCESSFUL] = true
        }
        val manager = managerOver(fake)

        manager.syncConnectionSuccessFlag("192.168.1.50", 9000)

        assertEquals(false, fake.values[ServerPreferencesManager.KEY_WAS_LAST_CONNECTION_SUCCESSFUL])
    }

    @Test
    fun `setup gate is disarmed by default and armed by markConnectionConfigured`() {
        val fake = FakeSharedPreferences()
        val manager = managerOver(fake)

        assertEquals(false, manager.hasConfiguredConnectionSync())

        manager.markConnectionConfigured()

        assertEquals(true, manager.hasConfiguredConnectionSync())
    }
}

/** Stateful in-memory SharedPreferences for write-then-read policy tests. */
private class FakeSharedPreferences : SharedPreferences {
    val values = mutableMapOf<String, Any?>()

    override fun getString(key: String, defValue: String?): String? =
        (values[key] as String?) ?: defValue

    override fun getInt(key: String, defValue: Int): Int =
        (values[key] as Int?) ?: defValue

    override fun getLong(key: String, defValue: Long): Long =
        (values[key] as Long?) ?: defValue

    override fun getFloat(key: String, defValue: Float): Float =
        (values[key] as Float?) ?: defValue

    override fun getBoolean(key: String, defValue: Boolean): Boolean =
        (values[key] as Boolean?) ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, defValue: Set<String>?): Set<String>? =
        (values[key] as Set<String>?) ?: defValue

    override fun contains(key: String): Boolean = values.containsKey(key)

    override fun getAll(): MutableMap<String, *> = values.toMutableMap()

    override fun edit(): SharedPreferences.Editor = FakeEditor()

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?
    ) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?
    ) = Unit

    private inner class FakeEditor : SharedPreferences.Editor {
        private val pending = mutableMapOf<String, Any?>()
        private val removals = mutableSetOf<String>()

        override fun putString(key: String, value: String?) = apply { pending[key] = value }
        override fun putInt(key: String, value: Int) = apply { pending[key] = value }
        override fun putLong(key: String, value: Long) = apply { pending[key] = value }
        override fun putFloat(key: String, value: Float) = apply { pending[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { pending[key] = value }
        override fun putStringSet(key: String, values: Set<String>?) = apply { pending[key] = values }
        override fun remove(key: String) = apply { removals.add(key) }
        override fun clear() = apply { removals.add(CLEAR_MARKER) }
        override fun apply() = commitInternal()
        override fun commit(): Boolean { commitInternal(); return true }

        private fun commitInternal() {
            if (removals.remove(CLEAR_MARKER)) values.clear()
            removals.forEach { values.remove(it) }
            removals.clear()
            values.putAll(pending)
            pending.clear()
        }
    }
}

/** Sentinel key for [SharedPreferences.Editor.clear] inside [FakeSharedPreferences]. */
private const val CLEAR_MARKER = "__clear_all__"