package com.openvibes.printify

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.openvibes.printify.ui.ComposeTextScreen
import com.openvibes.printify.ui.DrawScreen
import com.openvibes.printify.ui.EditorScreen
import com.openvibes.printify.ui.HomeScreen
import com.openvibes.printify.ui.JobsScreen
import com.openvibes.printify.ui.LibraryScreen
import com.openvibes.printify.ui.LoginScreen
import com.openvibes.printify.ui.MergeScreen
import com.openvibes.printify.ui.P
import com.openvibes.printify.ui.PrintifyTheme
import com.openvibes.printify.ui.SettingsScreen
import com.openvibes.printify.ui.SetupScreen
import kotlinx.coroutines.launch
import java.io.File

/** What the home screen's quick actions can ask the activity to open. */
class Pickers(
    val photos: () -> Unit,
    val pdf: () -> Unit,
    val camera: () -> Unit,
    val any: () -> Unit,
    /** Pick PDFs or photos from the phone to add to the merge list. */
    val forMerge: () -> Unit = {},
)

class MainActivity : ComponentActivity() {
    private val model: AppModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { model.pollLoop() } }
        if (savedInstanceState == null) handleIntent(intent)
        setContent { PrintifyTheme { Root(model) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        intent ?: return
        val uris = mutableListOf<Uri>()
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val u = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
                if (u != null) uris.add(u)
                else intent.getStringExtra(Intent.EXTRA_TEXT)?.let { text ->
                    model.pendingText = (intent.getStringExtra(Intent.EXTRA_SUBJECT) ?: "") to text
                    model.overlays.add(Overlay.Compose)
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val list = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                list?.let { uris.addAll(it) }
            }
            Intent.ACTION_VIEW -> intent.data?.let { uris.add(it) }
        }
        if (uris.isNotEmpty()) model.uploadAndEdit(uris)
    }
}

@Composable
private fun Root(model: AppModel) {
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        model.messages.collect { m ->
            scope.launch {
                snack.currentSnackbarData?.dismiss()
                val r = snack.showSnackbar(m.text, m.actionLabel,
                    duration = if (m.action != null) SnackbarDuration.Long else SnackbarDuration.Short)
                if (r == SnackbarResult.ActionPerformed) m.action?.invoke()
            }
        }
    }
    LaunchedEffect(model.ready, model.mode) { if (model.ready) model.refreshAll() }

    val ctx = androidx.compose.ui.platform.LocalContext.current
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(30)) { uris ->
        model.uploadAndEdit(uris)
    }
    val pdfPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        model.uploadAndEdit(uris, combinePhotos = false)
    }
    val mergePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        model.addToMerge(uris)
    }
    val cameraUri = remember {
        val dir = File(ctx.cacheDir, "camera").apply { mkdirs() }
        FileProvider.getUriForFile(ctx, ctx.packageName + ".files", File(dir, "scan.jpg"))
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) model.uploadAndEdit(listOf(cameraUri), scan = true)
    }
    val pickers = Pickers(
        photos = { photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
        pdf = { pdfPicker.launch(arrayOf("application/pdf")) },
        camera = { camera.launch(cameraUri) },
        any = { pdfPicker.launch(arrayOf("application/pdf", "image/*")) },
        forMerge = { mergePicker.launch(arrayOf("application/pdf", "image/*")) },
    )

    if (!model.ready) {
        Scaffold(snackbarHost = { SnackbarHost(snack) }, containerColor = P.Paper) { pad ->
            if (model.mode == null) SetupScreen(model, Modifier.padding(pad))
            else LoginScreen(model, Modifier.padding(pad))
        }
        return
    }

    val overlay = model.overlays.lastOrNull()
    BackHandler(enabled = overlay != null || model.tab != Tab.Home) {
        if (overlay != null) model.closeOverlay() else model.tab = Tab.Home
    }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = P.Paper,
            snackbarHost = { if (overlay == null) SnackbarHost(snack) },
            bottomBar = {
                NavigationBar(containerColor = P.Surface, tonalElevation = 0.dp) {
                    val items = listOfNotNull(
                        Triple(Tab.Home, "Home", Icons.Outlined.Home),
                        Triple(Tab.Library, "Library", Icons.Outlined.PhotoLibrary),
                        // Jobs are the server's queue; the phone's print dialog keeps its own.
                        if (model.isDevice) null else Triple(Tab.Jobs, "Jobs", Icons.Outlined.Print),
                        Triple(Tab.Settings, "Settings", Icons.Outlined.Settings),
                    )
                    for ((t, label, icon) in items) {
                        NavigationBarItem(
                            selected = model.tab == t, onClick = { model.tab = t },
                            icon = { Icon(icon, label) }, label = { Text(label) },
                            colors = NavigationBarItemDefaults.colors(indicatorColor = P.AccentSoft, selectedIconColor = P.Ink),
                        )
                    }
                }
            },
        ) { pad ->
            Box(Modifier.padding(pad)) {
                when (model.tab) {
                    Tab.Home -> HomeScreen(model, pickers)
                    Tab.Library -> LibraryScreen(model, pickers)
                    Tab.Jobs -> if (model.isDevice) HomeScreen(model, pickers) else JobsScreen(model)
                    Tab.Settings -> SettingsScreen(model)
                }
            }
        }
        AnimatedVisibility(overlay != null, enter = slideInVertically { it / 3 } + androidx.compose.animation.fadeIn(),
            exit = slideOutVertically { it / 3 } + androidx.compose.animation.fadeOut()) {
            val o = model.overlays.lastOrNull()
            // Lift the snackbar above the editor / merge action row so it never hides Print or Save.
            Scaffold(containerColor = P.Paper, snackbarHost = { SnackbarHost(snack, Modifier.padding(bottom = 78.dp)) }) { pad ->
                Box(Modifier.padding(pad)) {
                    when (o) {
                        is Overlay.Editor -> EditorScreen(model, o)
                        Overlay.Compose -> ComposeTextScreen(model)
                        Overlay.Draw -> DrawScreen(model)
                        Overlay.Merge -> MergeScreen(model, pickers)
                        null -> {}
                    }
                }
            }
        }
    }
}
