package com.mood.backend

import com.mood.backend.model.APIError
import com.mood.backend.model.ApiException
import com.mood.backend.model.ErrorDetail
import com.mood.backend.repository.InMemoryMoodPersistenceStore
import com.mood.backend.repository.PostgresMoodPersistenceStore
import com.mood.backend.routes.registerMoodV1Routes
import com.mood.backend.security.MoodRequestAuthVerifier
import com.mood.backend.security.RequestAuthVerifier
import com.mood.backend.service.MoodBackendServices
import com.mood.backend.service.PipedHttpStreamFallbackResolver
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.defaultheaders.DefaultHeaders
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import io.ktor.server.routing.routing
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import org.slf4j.event.Level

private val appLogger = LoggerFactory.getLogger("com.mood.backend.Application")

fun main() {
    val port = System.getenv("PORT")?.toIntOrNull() ?: 8080
    val firebaseProjectId = System.getenv("FIREBASE_PROJECT_ID") ?: "mood-prod-placeholder"
    val edgeSharedSecret = System.getenv("EDGE_SHARED_SECRET")

    val persistenceStore = PostgresMoodPersistenceStore.fromEnvironmentOrNull()
        ?: InMemoryMoodPersistenceStore()
    appLogger.info("Starting MOOD Cloud API v5.2.0 with persistence={}", persistenceStore.backendKind)

    val services = MoodBackendServices(
        streamFallbackResolver = PipedHttpStreamFallbackResolver.fromEnvironment(),
        persistenceStore = persistenceStore,
    )
    val authVerifier = MoodRequestAuthVerifier(
        firebaseProjectId = firebaseProjectId,
        edgeSharedSecret = edgeSharedSecret
    )

    embeddedServer(Netty, port = port, host = "0.0.0.0") {
        moodModule(services = services, authVerifier = authVerifier)
    }.start(wait = true)
}

fun Application.moodModule(
    services: MoodBackendServices = MoodBackendServices(),
    authVerifier: RequestAuthVerifier = MoodRequestAuthVerifier(
        firebaseProjectId = System.getenv("FIREBASE_PROJECT_ID") ?: "mood-prod-placeholder",
        edgeSharedSecret = System.getenv("EDGE_SHARED_SECRET")
    )
) {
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

    routing {
        registerMoodV1Routes(services = services, authVerifier = authVerifier)
    }
}
