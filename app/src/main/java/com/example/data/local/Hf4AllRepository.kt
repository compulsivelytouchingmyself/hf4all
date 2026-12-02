package com.example.data.local

import com.example.security.SecretVault
import kotlinx.coroutines.flow.Flow

class Hf4AllRepository(
    private val profileDao: ConnectionProfileDao,
    private val deploymentDao: SavedDeploymentDao,
    private val secretVault: SecretVault
) {
    val profiles: Flow<List<ConnectionProfileEntity>> = profileDao.observeAll()
    val deployments: Flow<List<SavedDeploymentEntity>> = deploymentDao.observeAll()

    suspend fun getProfile(id: Long): ConnectionProfileEntity? = profileDao.getById(id)

    suspend fun saveProfile(profile: ConnectionProfileEntity): Long {
        return if (profile.id == 0L) {
            profileDao.insert(profile.copy(updatedAtMs = System.currentTimeMillis()))
        } else {
            profileDao.update(profile.copy(updatedAtMs = System.currentTimeMillis()))
            profile.id
        }
    }

    suspend fun duplicateProfile(source: ConnectionProfileEntity): Long {
        // Clone encrypted secrets to independent vault entries so deleting one profile won't break the other
        val clonedKeyId = source.privateKeySecretId?.let { id ->
            secretVault.readSecretBytes(id)?.let { secretVault.storeSecret(it) }
        }
        val clonedPassphraseId = source.keyPassphraseSecretId?.let { id ->
            secretVault.readSecretBytes(id)?.let { secretVault.storeSecret(it) }
        }
        val clonedPasswordId = source.passwordSecretId?.let { id ->
            secretVault.readSecretBytes(id)?.let { secretVault.storeSecret(it) }
        }
        val copy = source.copy(
            id = 0,
            displayName = "${source.displayName} (Copy)",
            privateKeySecretId = clonedKeyId,
            keyPassphraseSecretId = clonedPassphraseId,
            passwordSecretId = clonedPasswordId,
            updatedAtMs = System.currentTimeMillis()
        )
        return profileDao.insert(copy)
    }

    suspend fun deleteProfile(profile: ConnectionProfileEntity) {
        profile.privateKeySecretId?.let { secretVault.deleteSecret(it) }
        profile.keyPassphraseSecretId?.let { secretVault.deleteSecret(it) }
        profile.passwordSecretId?.let { secretVault.deleteSecret(it) }
        profileDao.deleteById(profile.id)
    }

    suspend fun updateHostKey(profileId: Long, fingerprint: String?, algorithm: String?) {
        profileDao.updateHostKey(profileId, fingerprint, algorithm)
    }

    suspend fun updateLastLaunchDefaults(
        profileId: Long,
        backend: String,
        spaceId: String,
        gradioPort: Int,
        filesPort: Int,
        sharedPath: String
    ) {
        profileDao.updateLastLaunchDefaults(
            id = profileId,
            backend = backend,
            spaceId = spaceId,
            gradioPort = gradioPort,
            filesPort = filesPort,
            sharedPath = sharedPath
        )
    }

    suspend fun saveDeployment(deployment: SavedDeploymentEntity): Long {
        return if (deployment.id == 0L) {
            deploymentDao.insert(deployment)
        } else {
            deploymentDao.update(deployment)
            deployment.id
        }
    }

    suspend fun getDeployment(id: Long): SavedDeploymentEntity? = deploymentDao.getById(id)

    suspend fun updateDeploymentReady(
        id: Long,
        ready: Boolean,
        gradioLocalPort: Int?,
        filesLocalPort: Int?
    ) {
        deploymentDao.updateReadyState(id, ready, gradioLocalPort, filesLocalPort)
    }

    suspend fun deleteDeployment(id: Long) {
        deploymentDao.deleteById(id)
    }
}
