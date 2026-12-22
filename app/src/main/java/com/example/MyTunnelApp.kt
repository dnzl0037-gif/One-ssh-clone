package com.example

import android.app.Application
import com.example.cloud.CloudConfigRepository
import com.example.cloud.CloudService
import com.example.data.ProfileRepository
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.Security

class MyTunnelApp : Application() {
    lateinit var repository: ProfileRepository
        private set

    lateinit var cloudService: CloudService
        private set

    override fun onCreate() {
        super.onCreate()
        registerBouncyCastle()
        repository = ProfileRepository(this)
        val cloudRepo = CloudConfigRepository(this)
        cloudService = CloudService(cloudRepo)
    }

    private fun registerBouncyCastle() {
        try {
            Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
            Security.insertProviderAt(BouncyCastleProvider(), 1)
        } catch (_: Exception) {
            // Keep default JCE provider if restricted
        }
    }
}
