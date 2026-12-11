package io.github.roboflare.roboparty.android.di

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.github.roboflare.roboparty.android.HttpUpdateSource
import io.github.roboflare.roboparty.android.UpdateSource
import roboparty.client.RobotClient
import roboparty.client.RobotGateway
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides
    @Singleton
    fun provideRobotClient(@ApplicationContext context: Context): RobotClient = RobotClient(context)

    @Provides
    fun provideRobotGateway(client: RobotClient): RobotGateway = client

    @Provides
    @Singleton
    fun provideUpdateSource(): UpdateSource = HttpUpdateSource()
}
