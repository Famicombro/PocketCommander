package com.famicombro.pocketcommander

import com.famicombro.pocketcommander.R.string as Msg

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.ui.Modifier
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.DisposableEffect
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import com.famicombro.pocketcommander.filesystem.FileSystemService
import com.famicombro.pocketcommander.filesystem.OperationStorage
import com.famicombro.pocketcommander.filesystem.SharedStorageAccess
import com.famicombro.pocketcommander.input.AndroidInputAdapter
import com.famicombro.pocketcommander.input.InputMode
import com.famicombro.pocketcommander.ui.InputSettingsScreen
import com.famicombro.pocketcommander.ui.BrowserLocation
import com.famicombro.pocketcommander.ui.BrowserStartupPreferences
import com.famicombro.pocketcommander.ui.BrowserViewModel
import com.famicombro.pocketcommander.ui.FileManagerScreen
import com.famicombro.pocketcommander.ui.LocalPocketPageRepeatDirection
import com.famicombro.pocketcommander.ui.LocalPocketRepeatDirection
import com.famicombro.pocketcommander.ui.LocalPocketCursorAction
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.SideEffect
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.core.view.WindowCompat
import com.famicombro.pocketcommander.ui.LocalFontSize
import com.famicombro.pocketcommander.ui.LocalPanelAppearance
import com.famicombro.pocketcommander.ui.PanelSortPreferences
import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.filesystem.AdbNode
import com.famicombro.pocketcommander.filesystem.AdbSession
import com.famicombro.pocketcommander.ui.ForegroundFileOperations
import com.famicombro.pocketcommander.ui.theme.PocketCommanderTheme

class MainActivity : ComponentActivity() {
    private companion object {
        val browserOwner = object : ViewModelStoreOwner {
            override val viewModelStore = ViewModelStore()
        }
    }

    private val notificationsPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val browser by lazy {
        val context = applicationContext
        val access = SharedStorageAccess(context)
        val files = FileSystemService(context)
        val unified = com.famicombro.pocketcommander.ui.UnifiedAccess(context, files)
        val storage = OperationStorage(context)
        ViewModelProvider(browserOwner, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass == BrowserViewModel::class.java)
                suspend fun read(request: BrowserLocation, followLinks: Boolean): Result<List<FileItem>> =
                    unified.read(request) { location -> when (location) {
                        is BrowserLocation.Adb -> AdbNode.list(location.parts, location.mode)
                        is BrowserLocation.Private -> files.listPrivateDirectory(location.segments, followLinks)
                        is BrowserLocation.Archive -> storage.listArchive(location)
                        is BrowserLocation.Shared ->
                            files.listSharedDirectory(access, location.volume, location.segments, followLinks)
                        is BrowserLocation.Saf -> files.listSafDirectory(location.treeUri.toUri(), location.documentId)
                        BrowserLocation.Home, BrowserLocation.Volumes -> error(appText(Msg.virtual_directory))
                    } }
                return BrowserViewModel(
                    readDirectory = { read(it, followLinks = true) },
                    readSearchDirectory = { read(it, followLinks = false) },
                    discoverVolumes = access::volumes,
                    checkAccess = access::status,
                    hasSafAccess = { files.hasSafAccess(it.treeUri.toUri()) },
                    sortPreferences = PanelSortPreferences(context),
                    startup = BrowserStartupPreferences(context),
                    themeStore = com.famicombro.pocketcommander.ui.theme.ThemeStore {
                        java.io.File(context.noBackupFilesDir, "themes")
                    },
                    foregroundContext = context
                ) as T
            }
        })[BrowserViewModel::class.java]
    }

    private lateinit var input: AndroidInputAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLanguageSettings.initialize(applicationContext)
        com.famicombro.pocketcommander.filesystem.PublicationPrompts.initialize(applicationContext)
        AdbSession.initialize(applicationContext)
        enableEdgeToEdge()
        input = AndroidInputAdapter(applicationContext)
        setContent {
            if (browser.operations.settingsRestored) {
                androidx.compose.runtime.LaunchedEffect(browser) {
                    com.famicombro.pocketcommander.ui.FavoriteFolders.invalidate()
                    val tag = getSharedPreferences("interface", MODE_PRIVATE).getString("language", null)
                    AppLanguageSettings.select(applicationContext, AppLanguage.resolve(tag,
                        android.content.res.Resources.getSystem().configuration.locales[0].language))
                    input.stopRepeating()
                    browserOwner.viewModelStore.clear()
                    android.widget.Toast.makeText(applicationContext, appText(R.string.settings_restored),
                        android.widget.Toast.LENGTH_LONG).show()
                    recreate()
                }
                return@setContent
            }
            val keepScreenOn = browser.operations.keepScreenOn
            DisposableEffect(window, keepScreenOn) {
                if (keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                onDispose { if (keepScreenOn) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            }
            val language = AppLanguageSettings.current
            val base = LocalConfiguration.current
            val localized = remember(language, base) {
                android.view.ContextThemeWrapper(this@MainActivity, theme).apply {
                    applyOverrideConfiguration(language.configuration(base))
                }
            }
            val appearance = browser.appearance.collectAsState()
            CompositionLocalProvider(
                LocalPanelAppearance provides appearance,
                LocalFontSize provides browser.fontSizeOption.collectAsState().value,
                LocalContext provides localized,
                LocalConfiguration provides localized.resources.configuration,
                LocalPocketRepeatDirection provides input::verticalRepeatDirection,
                LocalPocketPageRepeatDirection provides input::pageRepeatDirection,
                LocalPocketCursorAction provides input::cursorActionVersion
            ) {
                val themeMode = browser.themeMode.collectAsState().value
                val imported = browser.importedTheme.collectAsState().value?.palette
                val darkTheme = imported?.dark ?: themeMode.isDark(isSystemInDarkTheme())
                SideEffect {
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = !darkTheme
                        isAppearanceLightNavigationBars = !darkTheme
                    }
                }
                PocketCommanderTheme(mode = themeMode, imported = imported) {
                    com.famicombro.pocketcommander.ui.PublicationDialogs(input)
                    Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                        val modifier = Modifier.padding(innerPadding).consumeWindowInsets(innerPadding)
                        val screenState = rememberSaveableStateHolder()
                        when (input.mode) {
                            InputMode.BROWSER -> screenState.SaveableStateProvider("browser") {
                                FileManagerScreen(browser, modifier, input, onExit = ::finish)
                            }
                            InputMode.SETTINGS, InputMode.LEARNING, InputMode.REVIEW, InputMode.PRACTICE, InputMode.DIAGNOSTICS ->
                                InputSettingsScreen(input, modifier)
                        }
                    }
                }
            }
        }
        input.install(window)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    ForegroundFileOperations.active.collect { operation ->
                        if (operation != null) requestOperationNotifications()
                    }
                }
            }
        }
        input.traceEvent { "Activity created" }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun requestOperationNotifications() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val preferences = getSharedPreferences("browser_launch", MODE_PRIVATE)
        if (preferences.getBoolean("file_operation_notifications_requested", false)) return
        preferences.edit().putBoolean("file_operation_notifications_requested", true).apply()
        notificationsPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private var stopVolumeObservation: (() -> Unit)? = null

    override fun onStart() {
        super.onStart()
        ForegroundFileOperations.activityStarted()
        input.traceEvent { "Activity started" }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val storage = getSystemService(StorageManager::class.java) ?: return
            val callback = object : StorageManager.StorageVolumeCallback() {
                override fun onStateChanged(volume: StorageVolume) {
                    if (input.mode == InputMode.BROWSER) browser.checkSources()
                }
            }
            storage.registerStorageVolumeCallback(mainExecutor, callback)
            stopVolumeObservation = { storage.unregisterStorageVolumeCallback(callback) }
        }
    }

    override fun onStop() {
        if (!isChangingConfigurations) ForegroundFileOperations.activityStopped()
        input.traceEvent { "Activity stopped" }
        input.reset()
        stopVolumeObservation?.invoke()
        stopVolumeObservation = null
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        AdbSession.refresh()
        input.traceEvent { "Activity resumed" }
        if (input.mode == InputMode.BROWSER) browser.checkSources()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (::input.isInitialized) input.traceEvent { "window focus=" }
        if (!hasFocus && ::input.isInitialized) {
            // The input dialog shares the router and may receive the release of a key pressed here.
            if (input.browserTextEntry?.invoke() == true) input.stopRepeating() else input.reset()
        }
    }

    override fun onDestroy() {
        if (isFinishing) {
            ForegroundFileOperations.activityFinished()
            if (ForegroundFileOperations.active.value == null) browserOwner.viewModelStore.clear()
        }
        input.traceEvent { "Activity destroyed" }
        input.dispose()
        super.onDestroy()
    }
}
