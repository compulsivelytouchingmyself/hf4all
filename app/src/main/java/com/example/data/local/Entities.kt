package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.example.model.AuthType
import com.example.model.Backend

@Entity(tableName = "connection_profiles")
data class ConnectionProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val displayName: String,
    val originalSshText: String,
    val sshUser: String,
    val host: String,
    val port: Int,
    val authType: String = AuthType.PRIVATE_KEY.name,
    val privateKeySecretId: String? = null,
    val privateKeyLabel: String? = null,
    val keyPassphraseSecretId: String? = null,
    val passwordSecretId: String? = null,
    val hostKeyFingerprint: String? = null,
    val hostKeyAlgorithm: String? = null,
    val lastBackend: String = Backend.AUTO.name,
    val lastSpaceId: String = "",
    val lastGradioPort: Int = 7860,
    val lastFilesPort: Int = 3923,
    val lastSharedPath: String = "/data",
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    fun authTypeEnum(): AuthType = runCatching { AuthType.valueOf(authType) }.getOrDefault(AuthType.PRIVATE_KEY)
    fun lastBackendEnum(): Backend = runCatching { Backend.valueOf(lastBackend) }.getOrDefault(Backend.AUTO)
}

/**
 * Non-secret persistent deployment metadata. Never stores HF or Civitai tokens.
 */
@Entity(tableName = "saved_deployments")
data class SavedDeploymentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val connectionProfileId: Long,
    val connectionNameSnapshot: String,
    val remoteHostSnapshot: String,
    val spaceId: String?, // null or blank = File Manager Only
    val slug: String,
    val backend: String, // NATIVE or DOCKER
    val imageRef: String?,
    val gradioRemotePort: Int?,
    val gradioLocalPort: Int?,
    val filesRemotePort: Int?,
    val filesLocalPort: Int?,
    val sharedPath: String?,
    val containerName: String?,
    val filesContainerName: String?,
    val remoteSourceDir: String?,
    val remoteCacheDir: String = "/opt/hf4all-cache/huggingface",
    val remoteDataDir: String?,
    val remoteStateFile: String?,
    val remoteLogFile: String?,
    val remotePidFile: String?,
    val bucketId: String? = null,
    val bucketHostPath: String? = null,
    val reachedReady: Boolean = false,
    val lastLaunchedAtMs: Long = System.currentTimeMillis()
) {
    fun backendEnum(): Backend = runCatching { Backend.valueOf(backend) }.getOrDefault(Backend.DOCKER)
    val isFileManagerOnly: Boolean get() = spaceId.isNullOrBlank()
}
