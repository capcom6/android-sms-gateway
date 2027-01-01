package me.capcom.smsgateway.modules.localserver

import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import io.ktor.http.HttpStatusCode
import io.ktor.http.toHttpDate
import io.ktor.serialization.gson.gson
import io.ktor.server.application.call
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.UserIdPrincipal
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.basic
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.jwt.jwt
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.applicationEngineEnvironment
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.NotFoundException
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.util.date.GMTDate
import me.capcom.smsgateway.R
import me.capcom.smsgateway.domain.HealthResponse
import me.capcom.smsgateway.extensions.configure
import me.capcom.smsgateway.modules.health.HealthService
import me.capcom.smsgateway.modules.health.domain.Status
import me.capcom.smsgateway.modules.localserver.auth.JwtService
import me.capcom.smsgateway.modules.localserver.routes.AuthRoutes
import me.capcom.smsgateway.modules.localserver.routes.DeviceRoutes
import me.capcom.smsgateway.modules.localserver.routes.DocsRoutes
import me.capcom.smsgateway.modules.localserver.routes.InboxRoutes
import me.capcom.smsgateway.modules.localserver.routes.LogsRoutes
import me.capcom.smsgateway.modules.localserver.routes.MessagesRoutes
import me.capcom.smsgateway.modules.localserver.routes.WebhooksRoutes
import me.capcom.smsgateway.modules.localserver.tls.CertificateStore
import me.capcom.smsgateway.modules.localserver.tls.CertificateStoreException
import me.capcom.smsgateway.modules.logs.LogsService
import me.capcom.smsgateway.modules.logs.db.LogEntry
import me.capcom.smsgateway.modules.notifications.NotificationsService
import org.koin.android.ext.android.get
import org.koin.android.ext.android.inject
import java.io.IOException
import kotlin.concurrent.thread

class WebService : Service() {

    private val settings: LocalServerSettings by inject()
    private val notificationsService: NotificationsService by inject()
    private val healthService: HealthService by inject()
    private val certificateStore: CertificateStore by inject()
    private val logsService: LogsService by inject()
    private val jwtService: JwtService by lazy { JwtService(get(), get(), get(), get()) }

    private val wakeLock: PowerManager.WakeLock by lazy {
        (getSystemService(Context.POWER_SERVICE) as PowerManager).run {
            newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, this.javaClass.name)
        }
    }
    private val wifiLock: WifiManager.WifiLock by lazy {
        (getSystemService(Context.WIFI_SERVICE) as WifiManager).createWifiLock(
            WifiManager.WIFI_MODE_FULL_HIGH_PERF,
            this.javaClass.name
        )
    }

    private fun createServer() = embeddedServer(
        Netty,
        applicationEngineEnvironment {
            watchPaths = emptyList()
            serverConnector(port, https, certificateStore::loadOrCreate)
            module {
                install(Authentication) {
                    basic("auth-basic") {
                        realm = "Access to SMS Gateway"
                        validate { credentials ->
                            when {
                                credentials.name == username
                                        && credentials.password == password -> UserIdPrincipal(
                                    credentials.name
                                )

                                else -> null
                            }
                        }
                    }
                    jwt("auth-jwt") {
                        realm = "Access to SMS Gateway"
                        verifier { jwtService.verifier() }
                        validate { credential ->
                            val tokenId = credential.payload.id ?: return@validate null
                            if (jwtService.isTokenRevoked(tokenId)) {
                                return@validate null
                            }

                            JWTPrincipal(credential.payload)
                        }
                    }
                }
                install(ContentNegotiation) {
                    gson {
                        if (me.capcom.smsgateway.BuildConfig.DEBUG) {
                            setPrettyPrinting()
                        }
                        configure()
                    }
                }
                install(StatusPages) {
                    exception<Throwable> { call, cause ->
                        call.respond(
                            when (cause) {
                                is IllegalArgumentException -> HttpStatusCode.BadRequest
                                is BadRequestException -> HttpStatusCode.BadRequest
                                is NotFoundException -> HttpStatusCode.NotFound
                                else -> HttpStatusCode.InternalServerError
                            },
                            mapOf("message" to cause.description)
                        )
                    }
                }
                install(createApplicationPlugin(name = "DateHeader") {
                    onCall { call ->
                        call.response.header(
                            "Date",
                            GMTDate(null).toHttpDate()
                        )
                    }
                })
                routing {
                    get("/health") {
                        val healthResult = healthService.healthCheck()
                        call.respond(
                            when (healthResult.status) {
                                Status.FAIL -> HttpStatusCode.InternalServerError
                                Status.WARN -> HttpStatusCode.OK
                                Status.PASS -> HttpStatusCode.OK
                            },
                            HealthResponse(healthResult)
                        )
                    }
                    authenticate("auth-basic", "auth-jwt") {
                        get("/") {
                            call.respond(mapOf("status" to "ok", "model" to Build.MODEL))
                        }
                        DeviceRoutes(applicationContext, get(), get()).let {
                            route("/device") {
                                it.register(this)
                            }
                            route("/devices") {
                                it.register(this)
                            }
                        }
                        MessagesRoutes(applicationContext, get(), get(), get()).let {
                            route("/message") {
                                it.register(this)
                            }
                            route("/messages") {
                                it.register(this)
                            }
                        }
                        InboxRoutes(applicationContext, get(), get(), get(), get()).let {
                            route("/inbox") {
                                it.register(this)
                            }
                        }
                        WebhooksRoutes(get(), get()).let {
                            route("/webhook") {
                                it.register(this)
                            }
                            route("/webhooks") {
                                it.register(this)
                            }
                        }

                        route("/logs") {
                            LogsRoutes(get()).register(this)
                        }
                        route("/settings") {
                            me.capcom.smsgateway.modules.localserver.routes.SettingsRoutes(get())
                                .register(this)
                        }
                        route("/docs") {
                            DocsRoutes(get()).register(this)
                        }
                        route("/auth") {
                            AuthRoutes(jwtService, get()).register(this)
                        }
                    }
                }
            }
        }
    )

    private val port = settings.port
    private val username = settings.username
    private val password = settings.password
    private val https = settings.https

    /** The started server, null if it could not be started */
    private var server: ApplicationEngine? = null

    override fun onCreate() {
        super.onCreate()

        try {
            startServer()
        } catch (e: Exception) {
            // without HTTPS, keep the previous behaviour
            if (!https) throw e

            reportHttpsFailure(e)
            return
        }

        wakeLock.acquire()
        wifiLock.acquire()

        status.postValue(true)
    }

    private fun startServer() {
        val created = createServer()
        try {
            created.start()
        } catch (e: Exception) {
            created.stop(0, 0)
            throw e
        }
        server = created
    }

    private fun reportHttpsFailure(error: Exception) {
        // messages of other exceptions are not controlled and could quote key material
        val details = when (error) {
            is CertificateStoreException, is IOException -> error.message
            else -> null
        }
        logsService.insert(
            LogEntry.Priority.ERROR,
            MODULE_NAME,
            "Local server not started: HTTPS failed",
            mapOf("error" to error.javaClass.simpleName, "message" to details)
        )
        status.postValue(false)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = notificationsService.makeNotification(
            this,
            NotificationsService.NOTIFICATION_ID_LOCAL_SERVICE,
            if (server != null) {
                getString(R.string.sms_gateway_is_running_on_port, port)
            } else {
                getString(R.string.local_server_https_failed)
            }
        )

        // required after startForegroundService, even if the service stops right away
        startForeground(NotificationsService.NOTIFICATION_ID_LOCAL_SERVICE, notification)

        if (server == null) {
            // removes the foreground notification, so the error is posted after it
            stopForeground(true)
            notificationsService.notify(
                this,
                NotificationsService.NOTIFICATION_ID_LOCAL_SERVICE,
                getString(R.string.local_server_https_failed)
            )
            stopSelf()
            return START_NOT_STICKY
        }

        return super.onStartCommand(intent, flags, startId)
    }

    override fun onBind(intent: Intent): IBinder {
        TODO("Return the communication channel to the service.")
    }

    override fun onDestroy() {
        if (wifiLock.isHeld) wifiLock.release()
        if (wakeLock.isHeld) wakeLock.release()
        server?.let {
            // without a grace period, Netty can crash on an open TLS keep-alive connection
            thread { it.stop(STOP_GRACE_PERIOD_MS, STOP_TIMEOUT_MS) }
        }

        stopForeground(true)

        status.postValue(false)

        super.onDestroy()
    }

    companion object {
        private const val STOP_GRACE_PERIOD_MS = 500L
        private const val STOP_TIMEOUT_MS = 2000L

        private val status = MutableLiveData<Boolean>(false)
        val STATUS: LiveData<Boolean> = status

        fun start(context: Context) {
            val intent = Intent(context, WebService::class.java)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, WebService::class.java))
        }
    }
}

private val Throwable.description: String
    get() {
        return (localizedMessage ?: message ?: toString()) +
                (cause?.let { ": " + it.description } ?: "")
    }
