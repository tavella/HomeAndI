# HomeAndI

Private, local-first Android intelligence client, built for oMLX and OpenAI-compatible inference servers.

HomeAndI is a native Android client written in Kotlin using Jetpack Compose and Room. It connects directly to local or private-network inference backends, such as oMLX instances running on Apple Silicon Macs or Linux workstations accessible over local subnets or Tailscale mesh VPNs. The application provides streaming inference, multimodal context attachment, MCP tool-server integration, and local-first persistence without third-party analytics or external cloud dependencies. It is the Android counterpart to the iOS HomeAI app, with conversation export/import in a shared JSON format so chats can move between the two.

## Key Capabilities

### Inference and Server Integration
- Direct integration with oMLX and OpenAI-compatible server APIs.
- Real-time token streaming using Server-Sent Events (SSE) with structured cancellation handling.
- In-app model management for inspecting, loading, unloading, and switching active models.
- Per-conversation model selection and persona (system prompt) presets.
- Multimodal attachment support for images and documents (PDF text extraction via pdfbox-android, plain text, Markdown) with context parsing.
- Per-message server-reported token usage (prompt and completion) shown in the chat footer.

### MCP Tool Servers
- Connect to remote and local Streamable HTTP MCP servers.
- Tool discovery, execution, and inline tool-call status pills in the conversation.
- Bearer tokens stored in the Android Keystore-backed secret store, never in plain preferences.

### Real-Time Search and Grounding
- Client-side web search tool for local models, with grounding metadata and citation links.
- Search intent handling that differentiates conversational queries from live informational requests.

### User Interface and Interaction
- Adaptive Jetpack Compose interface designed for phones and foldables, including a session drawer, search, and jump-to-message navigation.
- Full Markdown rendering via Markwon: tables, code blocks, strikethrough, task lists, and blockquotes.
- Session inspector with per-conversation metrics (message counts, token totals, loaded/unloaded models) and rename.
- Starter prompt cards on fresh chats, message sharing, and collapse for long messages.
- Appearance theming and conversation preview controls.

### Persistence and Data Protection
- Local persistence backed by Room (schema v8) with explicit migrations and no destructive fallback.
- Secure API key and credential management via the Android Keystore.
- Soft-delete trash with 30-day recovery for deleted chats.
- JSON export/import of all conversations (including trashed ones), interoperable with HomeAI on iOS.
- Offline-first architecture: LAN networking only, user-configured endpoints, no data collection or sharing.

## Architecture

- Frameworks: Kotlin, Jetpack Compose (Material 3), Room, Retrofit/OkHttp, WorkManager, Coil, Markwon
- Target Platforms: Android 7.0 (API 24) and later; compileSdk/targetSdk 37
- Concurrency: Kotlin Coroutines and Flow
- Storage: Room SQLite database with exported schema JSONs and migration tests

```
HomeAndI/
  app/src/main/java/es/zombielawng/nom/homeandi/
    data/
      local/        Room entities, DAOs, AppDatabase with migrations 1-8
      remote/       Retrofit API, SSE parsing, MCP client, web search
      repository/   ChatRepository streaming and persistence orchestration
      export/       Cross-platform JSON export/import
    ui/
      chat/         ChatScreen, ChatViewModel, starter prompts, model dialogs
      components/   ChatBubble, markdown rendering, session inspector sheet
      settings/     Host connection, appearance, data management
  app/schemas/      Exported Room schema JSONs for migration tests
  gradle/           Version catalog (libs.versions.toml)
```

## Getting Started

### Requirements
- Android Studio with the Android SDK platform 37 and build-tools 37 installed
- JDK 17
- A running oMLX server or OpenAI-compatible endpoint accessible via local LAN or Tailscale

### Build and Run
1. Clone the repository:
   ```bash
   git clone https://github.com/tavella/HomeAndI.git
   cd HomeAndI
   ```
2. Open the project in Android Studio, or build from the command line:
   ```bash
   ./gradlew assembleDebug
   ```
3. Install the debug build on a connected device:
   ```bash
   ./gradlew installDebug
   ```

### Connecting to an Inference Host
1. Open Settings within the app.
2. Enter the host IP address or hostname (for example, a Tailscale IP such as `100.x.y.z`) and the listening port (default `8000`).
3. If your server requires authentication, enter the API key (stored in the Keystore-backed secret store).
4. Test the connection and select a model from the discovered list.

## Testing

HomeAndI includes unit tests covering SSE parsing, repository streaming behavior, and token-usage persistence, plus instrumentation tests for Room database migrations.

```bash
./gradlew testDebugUnitTest          # unit tests
./gradlew assembleDebug assembleRelease
./gradlew connectedAndroidTest       # migration tests, requires a device
```

## License

This project is licensed under the MIT License.
