package com.mood.backend

import com.mood.backend.model.APIError
import com.mood.backend.model.ApiException
import com.mood.backend.model.ErrorDetail
import com.mood.backend.repository.InMemoryMoodPersistenceStore
import com.mood.backend.repository.PostgresMoodPersistenceStore
import com.mood.backend.routes.registerMoodV1Routes
import com.mood.backend.security.MoodRequestAuthVerifier
import com.mood.backend.security.RequestAuthVerifier
import com.mood.backend.security.verifyEdgeSecret
import com.mood.backend.service.JamRoomManager
import com.mood.backend.service.MoodBackendServices
import com.mood.backend.service.PipedHttpStreamFallbackResolver
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.ApplicationStopping
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.defaultheaders.DefaultHeaders
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.header
import io.ktor.server.request.path
import io.ktor.server.response.respond
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import org.slf4j.event.Level
import kotlin.time.Duration.Companion.seconds

private val appLogger = LoggerFactory.getLogger("com.mood.backend.Application")

const val MAX_REQUEST_BODY_BYTES: Long = 262_144L

fun main() {
    val port = System.getenv("PORT")?.toIntOrNull() ?: 8080
    val firebaseProjectId = System.getenv("FIREBASE_PROJECT_ID") ?: "mood-prod-placeholder"
    val edgeSharedSecret = System.getenv("EDGE_SHARED_SECRET")
    val requireEdgeSecret = System.getenv("REQUIRE_EDGE_SECRET").equals("true", ignoreCase = true)
    if (requireEdgeSecret && edgeSharedSecret.isNullOrBlank()) {
        throw IllegalStateException("REQUIRE_EDGE_SECRET=true requires a non-blank EDGE_SHARED_SECRET")
    }

    val streamFallbackEnabled = System.getenv("STREAM_FALLBACK_ENABLED")
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.equals("true", ignoreCase = true)
        ?: true

    val persistenceStore = PostgresMoodPersistenceStore.fromEnvironmentOrNull()
        ?: InMemoryMoodPersistenceStore()
    appLogger.info(
        "Starting MOOD Cloud API v5.4.0 with persistence={} requireEdgeSecret={} streamFallbackEnabled={}",
        persistenceStore.backendKind,
        requireEdgeSecret,
        streamFallbackEnabled
    )

    val services = MoodBackendServices(
        clientConfig = MoodBackendServices.defaultClientConfig().copy(
            streamFallbackEnabled = streamFallbackEnabled
        ),
        streamFallbackResolver = PipedHttpStreamFallbackResolver.fromEnvironment(),
        persistenceStore = persistenceStore,
    )
    val authVerifier = MoodRequestAuthVerifier(
        firebaseProjectId = firebaseProjectId,
        edgeSharedSecret = edgeSharedSecret,
        requireEdgeSecret = requireEdgeSecret,
    )
    val jamRoomManager = JamRoomManager()

    embeddedServer(Netty, port = port, host = "0.0.0.0") {
        moodModule(
            services = services,
            authVerifier = authVerifier,
            jamRoomManager = jamRoomManager,
            requireEdgeSecret = requireEdgeSecret,
            edgeSharedSecret = edgeSharedSecret,
        )
    }.start(wait = true)
}

fun Application.moodModule(
    services: MoodBackendServices = MoodBackendServices(),
    authVerifier: RequestAuthVerifier = MoodRequestAuthVerifier(
        firebaseProjectId = System.getenv("FIREBASE_PROJECT_ID") ?: "mood-prod-placeholder",
        edgeSharedSecret = System.getenv("EDGE_SHARED_SECRET")
    ),
    jamRoomManager: JamRoomManager = JamRoomManager(),
    requireEdgeSecret: Boolean = false,
    edgeSharedSecret: String? = null,
) {
    monitor.subscribe(ApplicationStopping) {
        runCatching { services.close() }
            .onFailure { err -> appLogger.warn("Error closing persistence store on shutdown: {}", err.message) }
    }

    install(DefaultHeaders) {
        header("X-Content-Type-Options", "nosniff")
        header("X-Frame-Options", "DENY")
        header("Referrer-Policy", "no-referrer")
        header("Strict-Transport-Security", "max-age=31536000; includeSubDomains")
        header("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'")
    }

    install(CallLogging) {
        level = Level.INFO
    }

    install(ContentNegotiation) {
        json(
            Json {
                encodeDefaults = true
                ignoreUnknownKeys = true
            }
        )
    }

    install(WebSockets) {
        pingPeriod = 15.seconds
        timeout = 30.seconds
        maxFrameSize = 64_000L
        masking = false
    }

    install(StatusPages) {
        exception<ApiException> { call, cause ->
            call.respond(
                HttpStatusCode.fromValue(cause.statusCode),
                APIError(
                    error = ErrorDetail(
                        code = cause.code,
                        message = cause.message,
                        details = cause.details
                    )
                )
            )
        }
        exception<BadRequestException> { call, _ ->
            call.respond(
                HttpStatusCode.BadRequest,
                APIError(
                    error = ErrorDetail(
                        code = "BAD_REQUEST",
                        message = "Malformed request payload"
                    )
                )
            )
        }
        exception<Throwable> { call, cause ->
            appLogger.error("Unhandled exception in MOOD API", cause)
            call.respond(
                HttpStatusCode.InternalServerError,
                APIError(
                    error = ErrorDetail(
                        code = "INTERNAL_ERROR",
                        message = "An unexpected server error occurred"
                    )
                )
            )
        }
    }

    intercept(ApplicationCallPipeline.Plugins) {
        val rawContentLength = call.request.header(HttpHeaders.ContentLength)?.trim()
        if (rawContentLength != null) {
            val parsedLength = rawContentLength.toLongOrNull()
            if (parsedLength == null || parsedLength < 0L) {
                call.respond(
                    HttpStatusCode.BadRequest,
                    APIError(
                        error = ErrorDetail(
                            code = "BAD_REQUEST",
                            message = "Invalid Content-Length header"
                        )
                    )
                )
                finish()
                return@intercept
            }
            if (parsedLength > MAX_REQUEST_BODY_BYTES) {
                call.respond(
                    HttpStatusCode.PayloadTooLarge,
                    APIError(
                        error = ErrorDetail(
                            code = "PAYLOAD_TOO_LARGE",
                            message = "Request payload exceeds maximum allowed size of $MAX_REQUEST_BODY_BYTES bytes"
                        )
                    )
                )
                finish()
                return@intercept
            }
        }

        if (requireEdgeSecret && call.request.path() != "/v1/health") {
            val providedSecret = call.request.header("X-Mood-Edge-Secret")
            if (!verifyEdgeSecret(edgeSharedSecret, providedSecret)) {
                call.respond(
                    HttpStatusCode.Forbidden,
                    APIError(
                        error = ErrorDetail(
                            code = "EDGE_SECRET_REQUIRED",
                            message = "Direct origin access requires a valid edge secret"
                        )
                    )
                )
                finish()
                return@intercept
            }
        }
    }

    routing {
        registerMoodV1Routes(
            services = services,
            authVerifier = authVerifier,
            jamRoomManager = jamRoomManager
        )
    }
}
