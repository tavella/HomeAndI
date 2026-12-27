package es.zombielawng.nom.homeandi

import android.app.Application
import es.zombielawng.nom.homeandi.BuildConfig
import es.zombielawng.nom.homeandi.data.local.AppDatabase
import es.zombielawng.nom.homeandi.data.repository.ChatRepository
import es.zombielawng.nom.homeandi.data.repository.PresetsRepository
import es.zombielawng.nom.homeandi.data.preferences.ServerPreferencesManager
import es.zombielawng.nom.homeandi.data.remote.DynamicUrlInterceptor
import es.zombielawng.nom.homeandi.data.remote.HomeAndIApiService
import es.zombielawng.nom.homeandi.data.remote.SseChatService
import es.zombielawng.nom.homeandi.data.worker.PurgeWorker
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.net.Proxy
import java.util.concurrent.TimeUnit

class HomeAndIApplication : Application() {

    lateinit var database: AppDatabase
        private set

    lateinit var preferencesManager: ServerPreferencesManager
        private set

    lateinit var dynamicUrlInterceptor: DynamicUrlInterceptor
        private set

    lateinit var apiService: HomeAndIApiService
        private set

    lateinit var sseChatService: SseChatService
        private set

    lateinit var repository: ChatRepository
        private set

    /** Phase 5.1/5.4: host + prompt preset CRUD and built-in seeding. */
    lateinit var presetsRepository: PresetsRepository
        private set

    /** Phase 8: MCP client manager for tool server connections. */
    lateinit var mcpClientManager: es.zombielawng.nom.homeandi.data.mcp.McpClientManager
        private set

    /** Phase 8: Keystore-backed secret storage (API keys, MCP bearer tokens). */
    lateinit var secretStore: es.zombielawng.nom.homeandi.data.security.SecretStore
        private set

    /** Phase 8.5: MCP servers settings ViewModel factory. */
    val mcpServersViewModel by lazy {
        es.zombielawng.nom.homeandi.ui.settings.McpServersViewModel.factory(this)
    }

    override fun onCreate() {
        super.onCreate()

        // 1. Initialize Room Database
        database = AppDatabase.getDatabase(this)

        // 2. Initialize Preferences Manager
        preferencesManager = ServerPreferencesManager(this)

        // 2b. Phase 5.3: apply the iOS 3-rule launch policy BEFORE anything
        // reads host/port (honour last successful endpoint, else defaults).
        preferencesManager.applyConnectionSettingsPolicy()

        // 2c. Phase 5.1/5.4: presets repository + idempotent built-in seed.
        presetsRepository = PresetsRepository(
            hostPresetDao = database.hostPresetDao(),
            promptPresetDao = database.promptPresetDao(),
            secretStore = preferencesManager.secretStore
        )

        // 3. Initialize Dynamic OkHttp Interceptor
        dynamicUrlInterceptor = DynamicUrlInterceptor(preferencesManager)

        val loggingInterceptor = HttpLoggingInterceptor().apply {
            // Phase 1.3: full bodies only in debug builds; release logs basic
            // request/response metadata with auth headers redacted, so no
            // credential ever reaches logcat.
            level = if (BuildConfig.DEBUG) {
                HttpLoggingInterceptor.Level.BODY
            } else {
                HttpLoggingInterceptor.Level.BASIC
            }
            redactHeader("Authorization")
            redactHeader("x-goog-api-key")
        }

        val okHttpClient = OkHttpClient.Builder()
            .addInterceptor(dynamicUrlInterceptor)
            .addInterceptor(loggingInterceptor)
            // Phase 1.4: never route through system/user proxies (mirrors iOS
            // connectionProxyDictionary = [:]); local servers are reached directly.
            .proxy(Proxy.NO_PROXY)
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.MINUTES) // Increased for slow LLM generation
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()

        // 4. Initialize Retrofit with dummy base URL (overridden dynamically by interceptor)
        val retrofit = Retrofit.Builder()
            .baseUrl("http://localhost:8000/")
            .client(okHttpClient)
            .addConverterFactory(GsonConverterFactory.create())
            .build()

        apiService = retrofit.create(HomeAndIApiService::class.java)

        // 5. Initialize SSE streaming service (shares the authenticated,
        // URL-rewriting OkHttp client; dynamic base URL like Retrofit's)
        sseChatService = SseChatService(okHttpClient)

        // 5b. Phase 8: MCP client manager + secret store (before repository so
        // the MCP tools can be injected into the tool loop).
        secretStore = es.zombielawng.nom.homeandi.data.security.SecretManager(this)
        mcpClientManager = es.zombielawng.nom.homeandi.data.mcp.McpClientManager(
            mcpServerDao = database.mcpServerDao(),
            secretStore = secretStore
        )

        // 6. Initialize Repository
        repository = ChatRepository(
            chatSessionDao = database.chatSessionDao(),
            chatMessageDao = database.chatMessageDao(),
            apiService = apiService,
            preferencesManager = preferencesManager,
            sseChatService = sseChatService,
            presetsRepository = presetsRepository,
            context = this,
            mcpClientManager = mcpClientManager,
            mcpServerDao = database.mcpServerDao()
        )

        // 6b. Phase 5.4: seed the five built-in personas once (idempotent).
        CoroutineScope(Dispatchers.IO).launch {
            presetsRepository.seedBuiltinsIfEmpty()
        }

        // 7. Phase 4.4: purge trash older than 30 days (iOS purgeExpiredTrashedChats
        //    parity) at launch + daily via WorkManager.
        PurgeWorker.schedule(this)
    }
}
