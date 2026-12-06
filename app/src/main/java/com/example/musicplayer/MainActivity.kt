package com.example.musicplayer

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture

class MainActivity : ComponentActivity() {

    private var controller by mutableStateOf<MediaController?>(null)
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private val pendingUris = mutableListOf<Uri>()

    private val requestNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    private val openFiles =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            addTracks(uris)
        }

    private val openFolder =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) {
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                val tracks = collectAudioFiles(DocumentFile.fromTreeUri(this, uri))
                    .sortedBy { trackName(this, it).lowercase() }
                addTracks(tracks)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent {
            MaterialTheme {
                PlayerScreen(
                    controller = controller,
                    onAddFiles = { openFiles.launch(arrayOf("audio/*")) },
                    onAddFolder = { openFolder.launch(null) },
                )
            }
        }
        connectController()
    }

    override fun onDestroy() {
        controllerFuture?.let(MediaController::releaseFuture)
        controllerFuture = null
        controller = null
        super.onDestroy()
    }

    private fun connectController() {
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener({
            controller = runCatching { future.get() }.getOrNull()
            flushPendingTracks()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun flushPendingTracks() {
        if (pendingUris.isEmpty()) return
        val uris = pendingUris.toList()
        pendingUris.clear()
        addTracks(uris)
    }

    private fun addTracks(uris: List<Uri>) {
        val player = controller
        if (player == null) {
            pendingUris += uris
            return
        }
        val items = uris.map { uri ->
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            MediaItem.Builder()
                .setUri(uri)
                .setMediaId(uri.toString())
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(trackName(this, uri))
                        .build()
                )
                .build()
        }
        if (items.isEmpty()) {
            Toast.makeText(this, "Аудиофайлы не найдены", Toast.LENGTH_SHORT).show()
            return
        }
        player.addMediaItems(items)
        if (player.currentMediaItem == null) {
            player.prepare()
            player.play()
        }
    }

    private fun collectAudioFiles(dir: DocumentFile?): List<Uri> {
        if (dir == null || !dir.isDirectory) return emptyList()
        val result = mutableListOf<Uri>()
        for (file in dir.listFiles()) {
            if (file.isDirectory) {
                result += collectAudioFiles(file)
            } else {
                val name = file.name ?: continue
                val extension = name.substringAfterLast('.', "").lowercase()
                val isAudio = file.type?.startsWith("audio/") == true || extension in AUDIO_EXTENSIONS
                if (isAudio) result += file.uri
            }
        }
        return result
    }

    private fun trackName(context: Context, uri: Uri): String {
        return DocumentFile.fromSingleUri(context, uri)?.name
            ?: uri.lastPathSegment
            ?: "Трек"
    }

    private companion object {
        val AUDIO_EXTENSIONS = setOf(
            "mp3", "wav", "ogg", "oga", "opus", "flac", "m4a", "aac",
            "amr", "mid", "midi", "3gp", "mkv"
        )
    }
}
