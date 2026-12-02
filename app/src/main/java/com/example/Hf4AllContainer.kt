package com.example

import android.content.Context
import com.example.data.local.AppDatabase
import com.example.data.local.Hf4AllRepository
import com.example.security.KeystoreSecretStore
import com.example.security.SecretVault
import com.example.service.SessionCoordinator
import com.example.service.SshSessionForegroundService
import com.example.ssh.JschSshTransport
import com.example.ssh.ScriptProvider

/**
 * Simple manual constructor-injection container scoped to the application process
 * so UI activity recreation rebinds seamlessly to live SSH sessions and tunnels.
 */
class Hf4AllContainer(context: Context) {
    private val appContext = context.applicationContext

    val secretVault: SecretVault = KeystoreSecretStore(appContext)
    val database: AppDatabase = AppDatabase.getInstance(appContext)
    val repository: Hf4AllRepository = Hf4AllRepository(
        profileDao = database.connectionProfileDao(),
        deploymentDao = database.savedDeploymentDao(),
        secretVault = secretVault
    )

    val scriptProvider: ScriptProvider = object : ScriptProvider {
        override fun loadBootstrapScript(): String {
            return appContext.resources.openRawResource(R.raw.remote_bootstrap)
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
        }

        override fun loadManageScript(): String {
            return appContext.resources.openRawResource(R.raw.remote_manage)
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
        }
    }

    val sessionCoordinator: SessionCoordinator = SessionCoordinator(
        repository = repository,
        secretVault = secretVault,
        scriptProvider = scriptProvider,
        transportFactory = { JschSshTransport() },
        onForegroundServiceToggle = { active ->
            runCatching {
                if (active) {
                    SshSessionForegroundService.start(appContext)
                } else {
                    SshSessionForegroundService.stop(appContext)
                }
            }
        }
    )

    companion object {
        @Volatile
        private var INSTANCE: Hf4AllContainer? = null

        fun getInstance(context: Context): Hf4AllContainer {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Hf4AllContainer(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}
