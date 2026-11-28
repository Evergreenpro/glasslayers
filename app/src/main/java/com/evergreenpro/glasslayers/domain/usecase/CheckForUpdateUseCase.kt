package com.evergreenpro.glasslayers.domain.usecase

import com.evergreenpro.glasslayers.domain.model.UpdateInfo
import com.evergreenpro.glasslayers.domain.repository.UpdateRepository

class CheckForUpdateUseCase(
    private val repository: UpdateRepository,
    private val currentVersion: String
) {

    /** The latest release if it is newer than the installed version, otherwise null. */
    suspend operator fun invoke(): UpdateInfo? =
        repository.latestRelease()?.takeIf { isNewerVersion(it.version, currentVersion) }
}

internal fun isNewerVersion(candidate: String, current: String): Boolean {
    val a = versionParts(candidate)
    val b = versionParts(current)
    for (i in 0 until maxOf(a.size, b.size)) {
        val x = a.getOrElse(i) { 0 }
        val y = b.getOrElse(i) { 0 }
        if (x != y) return x > y
    }
    return false
}

// "v1.2.1", "1.2.1-beta" and "1.2" all reduce to their numeric parts.
private fun versionParts(version: String): List<Int> =
    version.trim().removePrefix("v").removePrefix("V").split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
