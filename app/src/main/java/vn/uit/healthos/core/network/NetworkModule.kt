package vn.uit.healthos.core.network

import android.content.Context
import coil3.ImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import okio.Path.Companion.toOkioPath
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import vn.uit.healthos.BuildConfig
import vn.uit.healthos.core.data.session.SessionEvents
import vn.uit.healthos.core.data.session.TokenStore
import vn.uit.healthos.core.data.session.UserDataCleanup
import java.util.concurrent.TimeUnit
import javax.inject.Qualifier
import javax.inject.Singleton

/** OkHttp client without auth handling, used for the refresh call itself. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class BareClient

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        coerceInputValues = true
    }

    @Provides
    @Singleton
    @BareClient
    fun provideBareClient(): OkHttpClient = baseClientBuilder().build()

    /** One authenticator for every signed-in client, so concurrent 401s share a single refresh. */
    @Provides
    @Singleton
    fun provideTokenAuthenticator(
        tokenStore: TokenStore,
        refreshApi: TokenRefreshApi,
        sessionEvents: SessionEvents,
    ): TokenAuthenticator = TokenAuthenticator(tokenStore, refreshApi, sessionEvents)

    @Provides
    @Singleton
    fun provideAuthClient(
        @BareClient bare: OkHttpClient,
        tokenStore: TokenStore,
        authenticator: TokenAuthenticator,
    ): OkHttpClient = bare.newBuilder()
        .addInterceptor(AuthInterceptor(tokenStore))
        .authenticator(authenticator)
        .build()

    @Provides
    @Singleton
    fun provideRetrofit(client: OkHttpClient, json: Json): Retrofit = retrofit(client, json)

    @Provides
    @Singleton
    fun provideTokenRefreshApi(@BareClient bare: OkHttpClient, json: Json): TokenRefreshApi =
        retrofit(bare, json).create(TokenRefreshApi::class.java)

    @Provides
    @Singleton
    fun provideHealthCheckApi(retrofit: Retrofit): HealthCheckApi = retrofit.create(HealthCheckApi::class.java)

    @Provides
    @Singleton
    fun provideSseClient(client: OkHttpClient): SseClient =
        SseClient(client.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).build())

    @Provides
    @Singleton
    fun provideApiImageLoader(
        @ApplicationContext context: Context,
        @BareClient bare: OkHttpClient,
        tokenStore: TokenStore,
        authenticator: TokenAuthenticator,
    ): ApiImageLoader {
        val imageClient = bare.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor(ApiHostOnlyInterceptor(BuildConfig.HEALTHOS_BASE_URL))
            .addInterceptor(AuthInterceptor(tokenStore))
            .authenticator(authenticator)
            .build()
        val loader = ImageLoader.Builder(context)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { imageClient }))
            }
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, 0.15)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(context.cacheDir.resolve("api_image_cache").toOkioPath())
                    .maxSizeBytes(32L * 1024L * 1024L)
                    .build()
            }
            .build()
        return ApiImageLoader(loader)
    }

    @Provides
    @IntoSet
    fun provideApiImageCleanup(apiImageLoader: ApiImageLoader): UserDataCleanup =
        UserDataCleanup { apiImageLoader.clearCaches() }

    private fun retrofit(client: OkHttpClient, json: Json): Retrofit = Retrofit.Builder()
        .baseUrl(BuildConfig.HEALTHOS_BASE_URL)
        .client(client)
        .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
        .build()

    private fun baseClientBuilder(): OkHttpClient.Builder = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .apply {
            if (BuildConfig.DEBUG) {
                addInterceptor(
                    HttpLoggingInterceptor().apply {
                        level = HttpLoggingInterceptor.Level.BASIC
                        redactHeader("Authorization")
                    },
                )
            }
        }
}
