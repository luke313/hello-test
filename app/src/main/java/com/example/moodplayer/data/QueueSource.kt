package com.example.moodplayer.data

/**
 * What the user (or, in Phase 2, the AI assistant) asked to listen to.
 * Phase 2 will add e.g. `ByMood(mood: String)`; implementations decide how to build the list.
 */
sealed interface QueueRequest {
    data object AllSongs : QueueRequest
}

/** Builds a playback queue for a request. Phase 2 swaps in an AI-backed implementation. */
interface QueueSource {
    suspend fun buildQueue(request: QueueRequest): List<Track>
}

class AllSongsQueueSource(private val repository: TrackRepository) : QueueSource {
    override suspend fun buildQueue(request: QueueRequest): List<Track> = when (request) {
        QueueRequest.AllSongs -> repository.tracks.value.ifEmpty { repository.refresh() }
    }
}
