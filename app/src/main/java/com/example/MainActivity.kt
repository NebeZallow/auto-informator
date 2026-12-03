package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BookmarkAdded
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.PresetsBackupScreen
import com.example.ui.screens.SystemLogsScreen
import com.example.ui.theme.KirovTransitTheme
import com.example.ui.theme.LedAmber
import com.example.ui.theme.StudioBackground
import com.example.ui.theme.StudioSurface
import com.example.ui.viewmodel.MainTransitViewModel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch

private enum class AppTab(val label: String) {
  DASHBOARD("Пульт"),
  PRESETS("Пресеты"),
  LOGS("Лог"),
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    setContent {
      KirovTransitTheme {
        KirovAutoinformatorRoot()
      }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KirovAutoinformatorRoot(
  viewModel: MainTransitViewModel = hiltViewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val snackbarHostState = remember { SnackbarHostState() }
  var currentTab by rememberSaveable { mutableStateOf(AppTab.DASHBOARD) }

  BackHandler(enabled = currentTab != AppTab.DASHBOARD) {
    currentTab = AppTab.DASHBOARD
  }

  LaunchedEffect(state.snackbarMessage) {
    val msg = state.snackbarMessage
    if (msg != null) {
      snackbarHostState.showSnackbar(msg)
      viewModel.clearSnackbar()
    }
  }

  // Runtime-запрос POST_NOTIFICATIONS для Android 13+ перед запуском ForegroundService
  val notificationPermLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
      if (!granted) {
        viewModel.notifyMessage("Уведомления отключены: сервис запущен без видимой карточки")
      }
      viewModel.startTracking()
    }

  val onStartTrackingWithPermission = {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      val granted =
        ContextCompat.checkSelfPermission(
          context,
          Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
      if (granted) {
        viewModel.startTracking()
      } else {
        notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
      }
    } else {
      viewModel.startTracking()
    }
  }

  // SAF выбор папки с пользовательскими MP3/WAV объявлениями
  val safFolderPicker =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
      if (uri != null) {
        runCatching {
          context.contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION,
          )
        }
        viewModel.setCustomAudioFolderUri(uri.toString())
      }
    }

  // SAF экспорт JSON-бэкапа пресетов
  val exportJsonLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
      if (uri != null) {
        scope.launch {
          runCatching {
            val json = viewModel.buildBackupJson()
            context.contentResolver.openOutputStream(uri)?.use { out ->
              out.write(json.toByteArray(Charsets.UTF_8))
            }
          }.onSuccess {
            viewModel.notifyMessage("Резервная копия JSON сохранена")
          }.onFailure { err ->
            viewModel.notifyMessage("Ошибка экспорта JSON: ${err.message}")
          }
        }
      }
    }

  // SAF импорт JSON-бэкапа пресетов
  val importJsonLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
      if (uri != null) {
        scope.launch {
          runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
              input.bufferedReader(Charsets.UTF_8).readText()
            }.orEmpty()
          }.onSuccess { json ->
            if (json.isNotBlank()) {
              viewModel.importBackupJson(json)
            }
          }.onFailure { err ->
            viewModel.notifyMessage("Ошибка чтения JSON: ${err.message}")
          }
        }
      }
    }

  BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
    val useNavRail = maxWidth >= 840.dp

    Scaffold(
      modifier = Modifier.fillMaxSize(),
      containerColor = StudioBackground,
      contentWindowInsets = WindowInsets.safeDrawing,
      snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
      topBar = {
        TopAppBar(
          title = {
            Text(
              text = "Киров Автоинформатор • Sub-Bass DSP",
              style = MaterialTheme.typography.titleLarge,
              color = LedAmber,
            )
          },
          colors = TopAppBarDefaults.topAppBarColors(
            containerColor = StudioSurface,
          ),
        )
      },
      bottomBar = {
        if (!useNavRail) {
          NavigationBar(containerColor = StudioSurface) {
            AppTab.entries.forEach { tab ->
              NavigationBarItem(
                selected = currentTab == tab,
                onClick = { currentTab = tab },
                modifier = Modifier.testTag("nav_tab_${tab.name.lowercase()}"),
                icon = {
                  Icon(
                    imageVector = when (tab) {
                      AppTab.DASHBOARD -> Icons.Rounded.Dashboard
                      AppTab.PRESETS -> Icons.Rounded.BookmarkAdded
                      AppTab.LOGS -> Icons.Rounded.Terminal
                    },
                    contentDescription = tab.label,
                  )
                },
                label = { Text(tab.label) },
              )
            }
          }
        }
      },
    ) { innerPadding ->
      Row(
        modifier = Modifier
          .fillMaxSize()
          .padding(innerPadding),
      ) {
        if (useNavRail) {
          NavigationRail(containerColor = StudioSurface) {
            AppTab.entries.forEach { tab ->
              NavigationRailItem(
                selected = currentTab == tab,
                onClick = { currentTab = tab },
                icon = {
                  Icon(
                    imageVector = when (tab) {
                      AppTab.DASHBOARD -> Icons.Rounded.Dashboard
                      AppTab.PRESETS -> Icons.Rounded.BookmarkAdded
                      AppTab.LOGS -> Icons.Rounded.Terminal
                    },
                    contentDescription = tab.label,
                  )
                },
                label = { Text(tab.label) },
              )
            }
          }
        }

        when (currentTab) {
          AppTab.DASHBOARD ->
            DashboardScreen(
              state = state,
              onSelectTransportType = viewModel::selectTransportType,
              onSelectRoute = viewModel::selectRoute,
              onSelectVehicle = viewModel::selectVehicle,
              onAutoSelectVehicle = viewModel::autoSelectNearestVehicle,
              onRefreshVehicles = viewModel::refreshVehicles,
              onStartTracking = onStartTrackingWithPermission,
              onStopTracking = viewModel::stopTracking,
              onToggleOutputMode = viewModel::toggleOutputMode,
              onSubBassBoostChange = viewModel::updateSubBassBoost,
              onLowPassCutoffChange = viewModel::updateLowPassCutoff,
              onOverdriveChange = viewModel::updateOverdrive,
              onKeepAliveToggle = viewModel::setKeepAlive15Hz,
              onTtsPitchChange = viewModel::updateTtsPitch,
              onTestAnnouncement = viewModel::testAnnouncement,
            )

          AppTab.PRESETS ->
            PresetsBackupScreen(
              state = state,
              onPickAudioFolder = { safFolderPicker.launch(null) },
              onClearAudioFolder = { viewModel.setCustomAudioFolderUri(null) },
              onSavePreset = viewModel::savePreset,
              onApplyPreset = viewModel::applyPreset,
              onDeletePreset = viewModel::deletePreset,
              onExportJson = { exportJsonLauncher.launch("kirov_dsp_presets.json") },
              onImportJson = {
                importJsonLauncher.launch(arrayOf("application/json", "text/plain"))
              },
            )

          AppTab.LOGS ->
            SystemLogsScreen(
              logs = state.logs,
              onClearLogs = viewModel::clearLogs,
            )
        }
      }
    }
  }
}
