package dev.aicore.app.phone

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.core.content.FileProvider
import app.smallthingz.injector.NativePluginSource
import app.smallthingz.injector.PluginDetailActivity
import java.io.File
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE

class PersonalAppsReviewFileProvider : FileProvider()

internal data class PersonalAppsNativeSource(
    val slug: String,
    val generation: String,
    val metadata: NativePluginSource.Metadata,
)

/** Explicit manual import of an immutable, already-published source generation. */
internal object PersonalAppsNative {
    fun list(context: Context): List<PersonalAppsNativeSource> {
        val root = PersonalAppsRepository(context).previewDirectory() ?: return emptyList()
        return root.listFiles().orEmpty().asSequence().filter { folder ->
            folder.name.length <= 64 && folder.name.matches(Regex("[a-z0-9]+(?:-[a-z0-9]+)*")) &&
                Files.isDirectory(folder.toPath(), NOFOLLOW_LINKS) &&
                Files.isRegularFile(File(folder, "plugin.json").toPath(), NOFOLLOW_LINKS) &&
                Files.notExists(File(context.filesDir, "apps/${folder.name}").toPath(), NOFOLLOW_LINKS) &&
                Files.notExists(File(context.noBackupFilesDir, "browser-apps/${folder.name}.site").toPath(), NOFOLLOW_LINKS)
        }.take(64).map { folder ->
            PersonalAppsNativeSource(folder.name, root.name, NativePluginSource.inspect(folder))
        }.sortedBy { it.slug }.toList()
    }

    fun prepareImport(context: Context, source: PersonalAppsNativeSource, lease: String): Intent {
        val repository = PersonalAppsRepository(context)
        require(source.slug.length <= 64 && source.slug.matches(Regex("[a-z0-9]+(?:-[a-z0-9]+)*")))
        val folder = File(repository.generationDirectory(source.generation), source.slug)
        val stage = repository.reviewStage(lease, source.generation)
        try {
            FileChannel.open(stage.toPath(), CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { channel ->
                val metadata = NativePluginSource.writePackage(folder, Channels.newOutputStream(channel))
                require(metadata == source.metadata) { "Native source identity changed" }
                channel.force(true)
            }
            val archive = repository.publishReview(lease)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.apps.review", archive)
            return PluginDetailActivity.zipIntent(context, uri)
        } catch (error: Exception) {
            repository.release(lease)
            throw error
        }
    }

    /** The actual child finishing is positive completion even if its caller was destroyed. */
    fun installReviewLifetime(application: Application) {
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityDestroyed(activity: Activity) {
                if (activity !is PluginDetailActivity || !activity.isFinishing) return
                val uri = activity.intent?.data ?: return
                if (uri.scheme != "content" || uri.authority != "${application.packageName}.apps.review" ||
                    uri.pathSegments.size != 2 || uri.pathSegments[0] != "review") return
                val name = uri.lastPathSegment ?: return
                if (!name.endsWith(".zip")) return
                runCatching { PersonalAppsRepository(application).release(name.removeSuffix(".zip")) }
            }
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        })
    }
}
