package com.freedishtv.android

import android.app.Application
import android.content.Context
import androidx.annotation.VisibleForTesting
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import java.io.File
import com.freedishtv.android.data.catalog.AndroidAssetProvider
import com.freedishtv.android.data.catalog.CatalogRepository
import com.freedishtv.android.data.health.StreamHealthChecker
import com.freedishtv.android.data.storage.AppPreferencesStorage
import com.freedishtv.android.domain.model.CodecSupport
import com.freedishtv.android.domain.model.SsrfPolicy
import com.freedishtv.android.player.AndroidCodecSupport
import com.freedishtv.android.player.HlsPlayerController
import com.freedishtv.android.player.PlayerController
import com.freedishtv.android.security.SafeNetworkClient

class AppContainer(
    val safeNetworkClient: SafeNetworkClient,
    val codecSupport: CodecSupport,
    val catalogRepository: CatalogRepository,
    val streamHealthChecker: StreamHealthChecker,
    val preferencesStorage: AppPreferencesStorage,
    val imageLoader: ImageLoader,
    val playerControllerFactory: () -> PlayerController,
) {
    companion object {
        fun createDefault(context: Context): AppContainer {
            val appContext = context.applicationContext
            val safeNetworkClient = SafeNetworkClient(policy = SsrfPolicy.Strict)
            val codecSupport = AndroidCodecSupport()
            val catalogRepository = CatalogRepository(
                networkClient = safeNetworkClient,
                assetProvider = AndroidAssetProvider(appContext),
            )
            val streamHealthChecker = StreamHealthChecker(
                networkClient = safeNetworkClient,
                codecSupport = codecSupport,
            )
            val preferencesStorage = AppPreferencesStorage(appContext)
            val imageLoader = ImageLoader.Builder(appContext)
                .okHttpClient { safeNetworkClient.imageOkHttpClient }
                .allowRgb565(true)
                .crossfade(false)
                .memoryCache {
                    MemoryCache.Builder(appContext)
                        .maxSizePercent(0.20)
                        .build()
                }
                .diskCache {
                    DiskCache.Builder()
                        .directory(File(appContext.cacheDir, "image_cache"))
                        .maxSizeBytes(32L * 1024L * 1024L)
                        .build()
                }
                .build()

            return AppContainer(
                safeNetworkClient = safeNetworkClient,
                codecSupport = codecSupport,
                catalogRepository = catalogRepository,
                streamHealthChecker = streamHealthChecker,
                preferencesStorage = preferencesStorage,
                imageLoader = imageLoader,
                playerControllerFactory = {
                    HlsPlayerController(
                        context = appContext,
                        safeNetworkClient = safeNetworkClient,
                        codecSupport = codecSupport,
                        ssrfPolicy = SsrfPolicy.Strict,
                    )
                },
            )
        }
    }
}

open class FreeDishApp : Application(), ImageLoaderFactory {

    @Volatile
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        if (!::container.isInitialized) {
            container = createAppContainer()
        }
    }

    protected open fun createAppContainer(): AppContainer {
        return AppContainer.createDefault(this)
    }

    @VisibleForTesting
    fun setTestAppContainer(testContainer: AppContainer) {
        container = testContainer
    }

    override fun newImageLoader(): ImageLoader {
        if (!::container.isInitialized) {
            container = createAppContainer()
        }
        return container.imageLoader
    }
}
