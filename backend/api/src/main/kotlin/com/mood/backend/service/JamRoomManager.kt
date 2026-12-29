package com.mood.backend.service

import com.mood.backend.model.ApiException
import com.mood.backend.model.ApiValidation
import com.mood.backend.model.JamActionRequest
import com.mood.backend.model.JamParticipantDto
import com.mood.backend.model.JamRoomSnapshot
import com.mood.backend.model.JamTrackDto
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Thread-safe registry for MOOD Jam real-time listening rooms.
 *
 * Guarantees:
 * - 6-char uppercase alphanumeric room codes (e.g., `MD4K9P`).
 * - Bounded capacity: max 25 participants per room, max 500 active rooms, 4h idle TTL eviction.
 * - Host-only playback control (`PLAY`, `PAUSE`, `SEEK`, `SET_TRACK`, `NEXT`), while any joined
 *   participant may enqueue tracks (`ADD_QUEUE`).
 * - Monotonically increasing per-room `revision` and live [SharedFlow] fan-out for WebSocket clients.
 */
class JamRoomManager(
    private val maxParticipantsPerRoom: Int = MAX_PARTICIPANTS_PER_ROOM,
    private val maxActiveRooms: Int = MAX_ACTIVE_ROOMS,
    private val idleTtlMs: Long = IDLE_TTL_MS,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val random = SecureRandom()
    private val rooms = ConcurrentHashMap<String, ManagedJamRoom>()

    private class ManagedJamRoom(
        val roomCode: String,
        var hostUserId: String,
        var hostDisplayName: String,
        var currentTrack: JamTrackDto?,
        val queue: MutableList<JamTrackDto>,
        var isPlaying: Boolean,
        var positionMs: Long,
        var updatedAtMs: Long,
        var revision: Long,
        val participants: LinkedHashMap<String, JamParticipantDto>,
        val updates: MutableSharedFlow<JamRoomSnapshot> = MutableSharedFlow(
            replay = 1,
            extraBufferCapacity = 64,
            onBufferOverflow = BufferOverflow.DROP_OLDEST
        )
    ) {
        fun toSnapshot(): JamRoomSnapshot = JamRoomSnapshot(
            roomCode = roomCode,
            hostUserId = hostUserId,
            hostDisplayName = hostDisplayName,
            currentTrack = currentTrack,
            queue = queue.toList(),
            isPlaying = isPlaying,
            positionMs = positionMs,
            updatedAtMs = updatedAtMs,
            revision = revision,
            participants = participants.values.toList()
        )
    }

    fun createRoom(
        hostUserId: String,
        hostDisplayName: String,
        initialTrack: JamTrackDto? = null
    ): JamRoomSnapshot {
        val nowMs = clock()
        evictExpiredRooms(nowMs)
        if (rooms.size >= maxActiveRooms) {
            throw ApiException(
                statusCode = 503,
                code = "JAM_CAPACITY_REACHED",
                message = "Maximum active Jam room capacity reached. Please retry shortly."
            )
        }

        val cleanDisplayName = sanitizeDisplayName(hostDisplayName)
        initialTrack?.let { validateJamTrack(it) }

        val hostParticipant = JamParticipantDto(
            userId = hostUserId,
            displayName = cleanDisplayName,
            isHost = true,
            joinedAtMs = nowMs
        )

        repeat(16) {
            val code = generateRoomCode()
            val participants = LinkedHashMap<String, JamParticipantDto>().apply {
                put(hostUserId, hostParticipant)
            }
            val room = ManagedJamRoom(
                roomCode = code,
                hostUserId = hostUserId,
                hostDisplayName = cleanDisplayName,
                currentTrack = initialTrack,
                queue = mutableListOf(),
                isPlaying = false,
                positionMs = 0L,
                updatedAtMs = nowMs,
                revision = 1L,
                participants = participants
            )
            if (rooms.putIfAbsent(code, room) == null) {
                val snapshot = room.toSnapshot()
                room.updates.tryEmit(snapshot)
                return snapshot
            }
        }

        throw ApiException(
            statusCode = 503,
            code = "JAM_CODE_GENERATION_FAILED",
            message = "Unable to allocate a unique Jam room code"
        )
    }

    fun getRoom(roomCode: String): JamRoomSnapshot? {
        val normalized = ApiValidation.requireValidJamRoomCode(roomCode)
        val nowMs = clock()
        val room = rooms[normalized] ?: return null
        return synchronized(room) {
            if (isExpired(room, nowMs)) {
                rooms.remove(normalized, room)
                null
            } else {
                room.toSnapshot()
            }
        }
    }

    fun observeRoom(roomCode: String): SharedFlow<JamRoomSnapshot>? {
        val normalized = ApiValidation.requireValidJamRoomCode(roomCode)
        val nowMs = clock()
        val room = rooms[normalized] ?: return null
        synchronized(room) {
            if (isExpired(room, nowMs)) {
                rooms.remove(normalized, room)
                return null
            }
        }
        return room.updates.asSharedFlow()
    }

    fun joinRoom(roomCode: String, userId: String, displayName: String): JamRoomSnapshot {
        val normalized = ApiValidation.requireValidJamRoomCode(roomCode)
        val cleanDisplayName = sanitizeDisplayName(displayName)
        val nowMs = clock()
        evictExpiredRooms(nowMs)

        val room = rooms[normalized]
            ?: throw ApiException(
                statusCode = 404,
                code = "NOT_FOUND",
                message = "Jam room '$normalized' not found"
            )

        return synchronized(room) {
            if (isExpired(room, nowMs)) {
                rooms.remove(normalized, room)
                throw ApiException(
                    statusCode = 404,
                    code = "NOT_FOUND",
                    message = "Jam room '$normalized' has expired"
                )
            }

            val existing = room.participants[userId]
            if (existing != null) {
                val updatedParticipant = existing.copy(displayName = cleanDisplayName)
                val changed = updatedParticipant != existing
                room.participants[userId] = updatedParticipant
                if (userId == room.hostUserId) {
                    room.hostDisplayName = cleanDisplayName
                }
                room.updatedAtMs = nowMs
                if (changed) {
                    room.revision += 1L
                }
                val snapshot = room.toSnapshot()
                if (changed) {
                    room.updates.tryEmit(snapshot)
                }
                return@synchronized snapshot
            }

            if (room.participants.size >= maxParticipantsPerRoom) {
                throw ApiException(
                    statusCode = 409,
                    code = "JAM_ROOM_FULL",
                    message = "Jam room '$normalized' has reached the maximum of $maxParticipantsPerRoom participants"
                )
            }

            room.participants[userId] = JamParticipantDto(
                userId = userId,
                displayName = cleanDisplayName,
                isHost = userId == room.hostUserId,
                joinedAtMs = nowMs
            )
            room.updatedAtMs = nowMs
            room.revision += 1L

            val snapshot = room.toSnapshot()
            room.updates.tryEmit(snapshot)
            snapshot
        }
    }

    fun leaveRoom(roomCode: String, userId: String): JamRoomSnapshot? {
        val normalized = ApiValidation.requireValidJamRoomCode(roomCode)
        val nowMs = clock()
        val room = rooms[normalized] ?: return null

        return synchronized(room) {
            val removed = room.participants.remove(userId) ?: return@synchronized room.toSnapshot()
            if (room.participants.isEmpty()) {
                rooms.remove(normalized, room)
                return@synchronized null
            }

            if (removed.isHost || userId == room.hostUserId) {
                val nextHost = room.participants.values.first()
                val promoted = nextHost.copy(isHost = true)
                room.participants[promoted.userId] = promoted
                room.hostUserId = promoted.userId
                room.hostDisplayName = promoted.displayName
            }

            room.updatedAtMs = nowMs
            room.revision += 1L
            val snapshot = room.toSnapshot()
            room.updates.tryEmit(snapshot)
            snapshot
        }
    }

    fun applyAction(roomCode: String, userId: String, request: JamActionRequest): JamRoomSnapshot {
        val normalized = ApiValidation.requireValidJamRoomCode(roomCode)
        val action = request.action.trim().uppercase(Locale.ROOT)
        if (action !in ApiValidation.ALLOWED_JAM_ACTIONS) {
            throw ApiException(
                statusCode = 422,
                code = "VALIDATION_ERROR",
                message = "Unsupported Jam action '${request.action}'",
                details = mapOf("action" to "Allowed: PLAY, PAUSE, SEEK, SET_TRACK, ADD_QUEUE, NEXT")
            )
        }

        val nowMs = clock()
        val room = rooms[normalized]
            ?: throw ApiException(
                statusCode = 404,
                code = "NOT_FOUND",
                message = "Jam room '$normalized' not found"
            )

        return synchronized(room) {
            if (isExpired(room, nowMs)) {
                rooms.remove(normalized, room)
                throw ApiException(
                    statusCode = 404,
                    code = "NOT_FOUND",
                    message = "Jam room '$normalized' has expired"
                )
            }

            if (!room.participants.containsKey(userId)) {
                throw ApiException(
                    statusCode = 403,
                    code = "JAM_NOT_A_PARTICIPANT",
                    message = "You must join Jam room '$normalized' before sending actions"
                )
            }

            if (action in ApiValidation.HOST_ONLY_JAM_ACTIONS && userId != room.hostUserId) {
                throw ApiException(
                    statusCode = 403,
                    code = "FORBIDDEN",
                    message = "Only the Jam host can perform '$action'"
                )
            }

            when (action) {
                "PLAY" -> {
                    request.positionMs?.let { pos ->
                        requireNonNegativePosition(pos)
                        room.positionMs = pos
                    }
                    room.isPlaying = true
                }

                "PAUSE" -> {
                    request.positionMs?.let { pos ->
                        requireNonNegativePosition(pos)
                        room.positionMs = pos
                    }
                    room.isPlaying = false
                }

                "SEEK" -> {
                    val targetPos = request.positionMs
                        ?: throw ApiException(
                            statusCode = 422,
                            code = "VALIDATION_ERROR",
                            message = "SEEK action requires positionMs",
                            details = mapOf("positionMs" to "Required non-negative integer")
                        )
                    requireNonNegativePosition(targetPos)
                    room.positionMs = targetPos
                }

                "SET_TRACK" -> {
                    val track = request.track
                        ?: throw ApiException(
                            statusCode = 422,
                            code = "VALIDATION_ERROR",
                            message = "SET_TRACK action requires a track payload",
                            details = mapOf("track" to "Required object")
                        )
                    validateJamTrack(track)
                    request.positionMs?.let { requireNonNegativePosition(it) }
                    room.currentTrack = track
                    room.positionMs = request.positionMs ?: 0L
                    room.isPlaying = true
                }

                "ADD_QUEUE" -> {
                    val track = request.track
                        ?: throw ApiException(
                            statusCode = 422,
                            code = "VALIDATION_ERROR",
                            message = "ADD_QUEUE action requires a track payload",
                            details = mapOf("track" to "Required object")
                        )
                    validateJamTrack(track)
                    if (room.queue.size >= MAX_QUEUE_SIZE) {
                        throw ApiException(
                            statusCode = 422,
                            code = "JAM_QUEUE_FULL",
                            message = "Jam queue cannot exceed $MAX_QUEUE_SIZE tracks"
                        )
                    }
                    room.queue.add(track)
                }

                "NEXT" -> {
                    if (room.queue.isNotEmpty()) {
                        room.currentTrack = room.queue.removeAt(0)
                        room.positionMs = 0L
                        room.isPlaying = true
                    } else {
                        room.positionMs = 0L
                        room.isPlaying = false
                    }
                }
            }

            room.updatedAtMs = nowMs
            room.revision += 1L
            val snapshot = room.toSnapshot()
            room.updates.tryEmit(snapshot)
            snapshot
        }
    }

    fun activeRoomCount(): Int {
        evictExpiredRooms(clock())
        return rooms.size
    }

    private fun evictExpiredRooms(nowMs: Long) {
        val iterator = rooms.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val room = entry.value
            synchronized(room) {
                if (isExpired(room, nowMs)) {
                    iterator.remove()
                }
            }
        }
    }

    private fun isExpired(room: ManagedJamRoom, nowMs: Long): Boolean {
        return (nowMs - room.updatedAtMs) >= idleTtlMs
    }

    private fun generateRoomCode(): String {
        val chars = CharArray(ROOM_CODE_LENGTH)
        for (i in chars.indices) {
            chars[i] = ROOM_CODE_ALPHABET[random.nextInt(ROOM_CODE_ALPHABET.length)]
        }
        return String(chars)
    }

    private fun sanitizeDisplayName(raw: String): String {
        val cleaned = raw.trim().take(MAX_DISPLAY_NAME_CHARS)
        return cleaned.ifEmpty { "MOOD Listener" }
    }

    private fun requireNonNegativePosition(positionMs: Long) {
        if (positionMs < 0L) {
            throw ApiException(
                statusCode = 422,
                code = "VALIDATION_ERROR",
                message = "positionMs must be >= 0",
                details = mapOf("positionMs" to "Must be non-negative")
            )
        }
    }

    private fun validateJamTrack(track: JamTrackDto) {
        if (track.videoId.isBlank() || track.videoId.length > 64) {
            throw ApiException(
                statusCode = 422,
                code = "VALIDATION_ERROR",
                message = "Track videoId must be non-blank and <= 64 characters"
            )
        }
        if (track.title.isBlank() || track.title.length > 300) {
            throw ApiException(
                statusCode = 422,
                code = "VALIDATION_ERROR",
                message = "Track title must be non-blank and <= 300 characters"
            )
        }
        if (track.artistName.isBlank() || track.artistName.length > 200) {
            throw ApiException(
                statusCode = 422,
                code = "VALIDATION_ERROR",
                message = "Track artistName must be non-blank and <= 200 characters"
            )
        }
        if (track.durationSec < 0) {
            throw ApiException(
                statusCode = 422,
                code = "VALIDATION_ERROR",
                message = "Track durationSec must be >= 0"
            )
        }
    }

    companion object {
        const val ROOM_CODE_LENGTH = 6
        const val MAX_PARTICIPANTS_PER_ROOM = 25
        const val MAX_ACTIVE_ROOMS = 500
        const val MAX_QUEUE_SIZE = 200
        const val MAX_DISPLAY_NAME_CHARS = 64
        const val IDLE_TTL_MS = 4L * 60L * 60L * 1000L

        private const val ROOM_CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    }
}
