package com.evergreenpro.glasslayers.data.repository

import com.evergreenpro.glasslayers.data.source.GithubReleaseSource
import com.evergreenpro.glasslayers.domain.model.UpdateInfo
import com.evergreenpro.glasslayers.domain.repository.UpdateRepository

class UpdateRepositoryImpl(private val source: GithubReleaseSource) : UpdateRepository {

    override suspend fun latestRelease(): UpdateInfo? = source.latest()
}
