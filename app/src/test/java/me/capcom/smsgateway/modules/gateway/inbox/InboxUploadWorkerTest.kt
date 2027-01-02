package me.capcom.smsgateway.modules.gateway.inbox

import android.app.Notification
import android.content.Context
import androidx.work.ForegroundUpdater
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import androidx.work.impl.utils.futures.SettableFuture
import io.ktor.client.plugins.ClientRequestException
import io.ktor.client.plugins.ServerResponseException
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import me.capcom.smsgateway.modules.gateway.GatewayApi
import me.capcom.smsgateway.modules.gateway.GatewayService
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.logs.db.LogEntry
import me.capcom.smsgateway.modules.notifications.NotificationsService
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.io.IOException

/**
 * HTTP 429 must not delete queued inbox uploads. The server rate-limits
 * the mobile API per client IP (server PR #285), so a shared/NAT IP can
 * exhaust the bucket; previously any single-message failure ended in
 * `repository.complete()` (DELETE) and the message was lost forever.
 *
 * Drives the real worker via `doWork()` with Koin-provided mocks, following
 * the ReceiverServiceDedupeOrderTest pattern — no production seams added.
 */
class InboxUploadWorkerTest {

    private val logsService: LogsService = mockk(relaxed = true)
    private val notificationsService: NotificationsService = mockk(relaxed = true)
    private val repository: InboxUploadRepository = mockk(relaxed = true)
    private val gatewayService: GatewayService = mockk(relaxed = true)
    private val context: Context = mockk(relaxed = true)

    private lateinit var worker: InboxUploadWorker

    @Before
    fun setUp() {
        startKoin {
            modules(
                module {
                    single { logsService }
                    single { notificationsService }
                    single { repository }
                    single { gatewayService }
                }
            )
        }
        every { notificationsService.makeNotification(any(), any(), any()) } returns
            mockk<Notification>(relaxed = true)
        // doWork() calls setForeground() first, which awaits the future
        // returned by WorkerParameters.foregroundUpdater. A relaxed mock
        // returns a never-completing future and the test hangs forever, so
        // stub an already-completed one (requires Guava on the test
        // classpath for the ListenableFuture supertype; see app/build.gradle).
        val foregroundUpdater = mockk<ForegroundUpdater>(relaxed = true)
        val completedForeground = SettableFuture.create<Void?>().apply { set(null) }
        every { foregroundUpdater.setForegroundAsync(any(), any(), any()) } returns
            completedForeground
        val params = mockk<WorkerParameters>(relaxed = true)
        every { params.foregroundUpdater } returns foregroundUpdater
        worker = InboxUploadWorker(context, params)
    }

    @After
    fun tearDown() {
        stopKoin()
    }

    private fun entity(id: Long) = InboxUploadEntity(
        id = id,
        messageId = "msg-$id",
        type = GatewayApi.InboxMessageType.SMS,
        senderEncrypted = "sender",
        recipientEncrypted = null,
        simNumber = null,
        messageCreatedAt = 1_700_000_000_000L,
        contentEncrypted = "content",
        attachmentsEncrypted = null,
    )

    private fun httpResponse(status: HttpStatusCode): HttpResponse {
        val response = mockk<HttpResponse>(relaxed = true)
        every { response.status } returns status
        return response
    }

    private fun stubPending(vararg batches: List<InboxUploadEntity>) {
        val queue = batches.toMutableList()
        coEvery { repository.getPending(any()) } coAnswers {
            if (queue.isEmpty()) emptyList() else queue.removeAt(0)
        }
    }

    @Test
    fun `429 on a batch retries without splitting or deleting`() = runBlocking {
        stubPending(listOf(entity(1), entity(2), entity(3)))
        coEvery { gatewayService.uploadInbox(any()) } throws
            ClientRequestException(httpResponse(HttpStatusCode.TooManyRequests), "slow down")

        val result = worker.doWork()

        assertTrue(result is ListenableWorker.Result.Retry)
        // exactly one attempt: no split-storm into the exhausted bucket
        coVerify(exactly = 1) { gatewayService.uploadInbox(any()) }
        coVerify(exactly = 0) { repository.complete(any()) }
        verify(exactly = 1) {
            logsService.insert(LogEntry.Priority.WARN, any(), any(), any())
        }
    }

    @Test
    fun `503 on a singleton keeps the row for retry`() = runBlocking {
        stubPending(listOf(entity(1)))
        coEvery { gatewayService.uploadInbox(any()) } throws
            ServerResponseException(httpResponse(HttpStatusCode.ServiceUnavailable), "down")

        val result = worker.doWork()

        assertTrue(result is ListenableWorker.Result.Retry)
        coVerify(exactly = 0) { repository.complete(any()) }
    }

    @Test
    fun `transport failure on a singleton keeps the row for retry`() = runBlocking {
        stubPending(listOf(entity(1)))
        coEvery { gatewayService.uploadInbox(any()) } throws IOException("no route to host")

        val result = worker.doWork()

        assertTrue(result is ListenableWorker.Result.Retry)
        coVerify(exactly = 0) { repository.complete(any()) }
    }

    @Test
    fun `400 on a singleton logs and deletes as before`() = runBlocking {
        stubPending(listOf(entity(1)))
        coEvery { gatewayService.uploadInbox(any()) } throws
            ClientRequestException(httpResponse(HttpStatusCode.BadRequest), "bad payload")

        val result = worker.doWork()

        assertTrue(result is ListenableWorker.Result.Success)
        coVerify(exactly = 1) { repository.complete(listOf(1L)) }
        verify(exactly = 1) {
            logsService.insert(LogEntry.Priority.ERROR, any(), any(), any())
        }
    }

    @Test
    fun `400 inside a batch isolates the poison message and uploads the rest`() = runBlocking {
        stubPending(listOf(entity(1), entity(2), entity(3)))
        coEvery { gatewayService.uploadInbox(any()) } coAnswers {
            val messages = firstArg<List<GatewayApi.InboxMessage>>()
            if (messages.any { it.id == "msg-2" }) {
                throw ClientRequestException(httpResponse(HttpStatusCode.BadRequest), "bad")
            }
        }

        val result = worker.doWork()

        assertTrue(result is ListenableWorker.Result.Success)
        coVerify { repository.complete(listOf(1L)) }
        coVerify { repository.complete(listOf(2L)) }
        coVerify { repository.complete(listOf(3L)) }
    }

    @Test
    fun `success completes the whole batch in one call`() = runBlocking {
        stubPending(listOf(entity(1), entity(2)))
        coEvery { gatewayService.uploadInbox(any()) } returns Unit

        val result = worker.doWork()

        assertTrue(result is ListenableWorker.Result.Success)
        coVerify(exactly = 1) { gatewayService.uploadInbox(any()) }
        coVerify(exactly = 1) { repository.complete(listOf(1L, 2L)) }
    }

    @Test
    fun `cancellation propagates and deletes nothing`() = runBlocking {
        stubPending(listOf(entity(1)))
        coEvery { gatewayService.uploadInbox(any()) } throws CancellationException()

        var propagated = false
        try {
            worker.doWork()
        } catch (e: CancellationException) {
            propagated = true
        }

        assertTrue(propagated)
        coVerify(exactly = 0) { repository.complete(any()) }
    }
}
