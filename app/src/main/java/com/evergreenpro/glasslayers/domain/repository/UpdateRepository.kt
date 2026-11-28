package com.evergreenpro.glasslayers.domain.repository

import com.evergreenpro.glasslayers.domain.model.UpdateInfo

interface UpdateRepository {

    /** The newest published release, or null when it can't be fetched (offline, rate limited, no releases). */
    suspend fun latestRelease(): UpdateInfo?
}
