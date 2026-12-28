package es.zombielawng.nom.homeandi.ui

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkInfo
import androidx.work.WorkManager
import es.zombielawng.nom.homeandi.data.AttachmentRecord
import es.zombielawng.nom.homeandi.data.local.ChatMessageEntity
import es.zombielawng.nom.homeandi.data.local.ChatSessionEntity
import es.zombielawng.nom.homeandi.data.preferences.ServerPreferencesManager
import es.zombielawng.nom.homeandi.data.repository.ChatRepository
import es.zombielawng.nom.homeandi.data.repository.PresetsRepository
import es.zombielawng.nom.homeandi.ui.chat.ChatViewModel
import es.zombielawng.nom.homeandi.util.NetworkResult
import io.mockk.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelTest {

    @get:Rule
    val instantExecutorRule = InstantTaskExecutorRule()

    private val testDispatcher = StandardTestDispatcher()
    private val application: Application = mockk(relaxed = true)
    private val repository: ChatRepository = mockk(relaxed = true)
    private val preferencesManager: ServerPreferencesManager = mockk(relaxed = true)
    private val presetsRepository: PresetsRepository = mockk(relaxed = true)
    private val workManager: WorkManager = mockk(relaxed = true)
    private val sessionsFlow = MutableStateFlow<List<ChatSessionEntity>>(emptyList())
    private lateinit var viewModel: ChatViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)

        every { application.applicationContext } returns application
        every { workManager.getWorkInfosForUniqueWorkFlow(any()) } returns flowOf(emptyList())
        every { workManager.getWorkInfosByTagFlow(any()) } returns flowOf(emptyList())

        val defaultSession = ChatSessionEntity("session-1", "Default Session", "meta-llama-3-8b")
        sessionsFlow.value = listOf(defaultSession)
        every { repository.getActiveSessions() } returns sessionsFlow
        every { repository.getMessagesForSession(any()) } returns flowOf(emptyList())
        every { preferencesManager.getLastSessionIdSync() } returns "session-1"
        // Phase 5.4: the persona switcher collects the preset library eagerly.
        every { presetsRepository.observePromptPresets() } returns flowOf(emptyList())

        viewModel = ChatViewModel(application, repository, preferencesManager, presetsRepository, workManager)
        testDispatcher.scheduler.advanceUntilIdle()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `initial state loads sessions and selects active session from preferences`() = runTest {
        val state = viewModel.uiState.value
        assertEquals(1, state.sessions.size)
        assertEquals("session-1", state.activeSession?.id)
        assertFalse(state.isGenerating)
        assertNull(state.errorMessage)
    }

    @Test
    fun `sendMessage enqueues worker and updates state`() = runTest {
        viewModel.sendMessage("Hello world")

        // In the new architecture, sendMessage calls ChatWorker.enqueue
        // which internally uses WorkManager.
        verify { workManager.enqueueUniqueWork(any(), any(), any<OneTimeWorkRequest>()) }
        
        // We also check if isGenerating is set to true immediately
        assertTrue(viewModel.uiState.value.isGenerating)
        assertTrue(viewModel.uiState.value.pendingAttachments.isEmpty()) // Should be cleared after send
    }

    @Test
    fun `observeWorkStatus updates isGenerating and errorMessage based on WorkInfo`() = runTest {
        val workInfoFlow = MutableStateFlow<List<WorkInfo>>(emptyList())
        every { workManager.getWorkInfosForUniqueWorkFlow("send_message_session-1") } returns workInfoFlow
        
        // Trigger re-subscription in VM if needed or just re-init
        viewModel.selectSession("session-1")
        testDispatcher.scheduler.advanceUntilIdle()

        // Simulate Running state
        val runningWorkInfo = mockk<WorkInfo>()
        every { runningWorkInfo.state } returns WorkInfo.State.RUNNING
        workInfoFlow.value = listOf(runningWorkInfo)
        
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value.isGenerating)

        // Simulate Success state
        val successWorkInfo = mockk<WorkInfo>()
        every { successWorkInfo.state } returns WorkInfo.State.SUCCEEDED
        workInfoFlow.value = listOf(successWorkInfo)
        
        testDispatcher.scheduler.advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isGenerating)
    }

    @Test
    fun `addAttachment and removeAttachment update pendingAttachments list`() {
        val record = AttachmentRecord(
            path = "/path/to/image.png",
            type = AttachmentRecord.TYPE_IMAGE,
            fileName = "image.png"
        )
        viewModel.addAttachment(record)
        assertEquals(listOf(record), viewModel.uiState.value.pendingAttachments)

        viewModel.removeAttachment(record)
        assertTrue(viewModel.uiState.value.pendingAttachments.isEmpty())
    }

    @Test
    fun `image attachments are capped at MAX_IMAGE_ATTACHMENTS with an error message`() {
        repeat(ChatViewModel.MAX_IMAGE_ATTACHMENTS) { index ->
            viewModel.addAttachment(
                AttachmentRecord(
                    path = "/path/photo_$index.jpg",
                    type = AttachmentRecord.TYPE_IMAGE,
                    fileName = "photo_$index.jpg"
                )
            )
        }
        assertEquals(ChatViewModel.MAX_IMAGE_ATTACHMENTS, viewModel.uiState.value.pendingAttachments.size)
        assertNull(viewModel.uiState.value.errorMessage)

        // The 6th photo is rejected with a user-facing error (Phase 3.2, iOS parity).
        viewModel.addAttachment(
            AttachmentRecord(
                path = "/path/photo_overflow.jpg",
                type = AttachmentRecord.TYPE_IMAGE,
                fileName = "photo_overflow.jpg"
            )
        )
        assertEquals(ChatViewModel.MAX_IMAGE_ATTACHMENTS, viewModel.uiState.value.pendingAttachments.size)
        assertNotNull(viewModel.uiState.value.errorMessage)
    }

    @Test
    fun `addPastedTextAttachment cleans CSV and stores it as a document record`() {
        val pasted = "\"\",\"\",\"\"\n\"time\",\"temp\"\n2024-01-01T00:00,21.5\n" +
            "2024-01-01T00:05,21.6\n2024-01-01T00:10,21.7"
        viewModel.addPastedTextAttachment(pasted)

        val pending = viewModel.uiState.value.pendingAttachments
        assertEquals(1, pending.size)
        val record = pending.first()
        assertEquals(AttachmentRecord.TYPE_DOCUMENT, record.type)
        assertEquals("", record.path) // pasted text has no file on disk
        assertFalse(record.extractedText.isNullOrBlank())
        // Empty delimiter rows are stripped by cleanCSV.
        assertFalse(record.extractedText!!.contains("\"\",\"\",\"\""))
    }

    @Test
    fun `openAttachment and closeAttachment update viewingAttachment state`() {
        val record = AttachmentRecord(
            path = "/path/to/view.jpg",
            type = AttachmentRecord.TYPE_IMAGE,
            fileName = "view.jpg"
        )
        viewModel.openAttachment(record)
        assertEquals(record, viewModel.uiState.value.viewingAttachment)

        viewModel.closeAttachment()
        assertNull(viewModel.uiState.value.viewingAttachment)
    }

    @Test
    fun `observeGlobalWorkStatus updates isAnySessionGenerating and generatingSessionId`() = runTest {
        val globalWorkInfoFlow = MutableStateFlow<List<WorkInfo>>(emptyList())
        every { workManager.getWorkInfosByTagFlow(ChatViewModel.TAG_CHAT_WORK) } returns globalWorkInfoFlow
        
        // Re-init VM to pick up the new flow (or mock it before init)
        // Since it's init-time observation, we'll recreate it for this specific test
        val vm = ChatViewModel(application, repository, preferencesManager, presetsRepository, workManager)
        testDispatcher.scheduler.advanceUntilIdle()

        // Simulate Running state for session-2
        val runningWorkInfo = mockk<WorkInfo>()
        every { runningWorkInfo.state } returns WorkInfo.State.RUNNING
        every { runningWorkInfo.tags } returns setOf(ChatViewModel.TAG_CHAT_WORK, "${ChatViewModel.TAG_PREFIX_SESSION}session-2")
        globalWorkInfoFlow.value = listOf(runningWorkInfo)
        
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value.isAnySessionGenerating)
        assertEquals("session-2", vm.uiState.value.generatingSessionId)

        // Simulate Success state
        globalWorkInfoFlow.value = emptyList()
        testDispatcher.scheduler.advanceUntilIdle()
        assertFalse(vm.uiState.value.isAnySessionGenerating)
        assertNull(vm.uiState.value.generatingSessionId)
    }

    @Test
    fun `sendMessage adds required tags to work request`() = runTest {
        viewModel.sendMessage("Hello global")

        verify { 
            workManager.enqueueUniqueWork(
                any(), 
                any(), 
                match<OneTimeWorkRequest> { 
                    it.tags.contains(ChatViewModel.TAG_CHAT_WORK) && 
                    it.tags.contains("${ChatViewModel.TAG_PREFIX_SESSION}session-1")
                }
            ) 
        }
    }

    @Test
    fun `setSessionPersona persists the persona id on the session`() = runTest {
        viewModel.setSessionPersona("session-1", "persona-2")
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify {
            repository.updateSession(
                match { it.id == "session-1" && it.systemPromptPresetId == "persona-2" }
            )
        }
        assertEquals(
            "persona-2",
            viewModel.uiState.value.sessions.first { it.id == "session-1" }.systemPromptPresetId
        )
    }

    @Test
    fun `setSessionPersona with null clears back to the legacy prompt path`() = runTest {
        viewModel.setSessionPersona("session-1", null)
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify {
            repository.updateSession(match { it.id == "session-1" && it.systemPromptPresetId == null })
        }
    }
}
