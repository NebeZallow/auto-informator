package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.DirectionsBus
import androidx.compose.material.icons.rounded.ElectricBolt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.domain.model.TransitRoute
import com.example.domain.model.TransportType
import com.example.domain.model.VehicleUnit
import com.example.ui.components.DspControlConsole
import com.example.ui.components.LedTransitBoard
import com.example.ui.theme.BassCrimson
import com.example.ui.theme.LedAmber
import com.example.ui.theme.MonoLedFontFamily
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.StudioBorder
import com.example.ui.theme.StudioCyan
import com.example.ui.theme.StudioSurface
import com.example.ui.theme.StudioSurfaceElevated
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextSecondary
import com.example.ui.viewmodel.MainUiState

@Composable
fun DashboardScreen(
  state: MainUiState,
  onSelectTransportType: (TransportType) -> Unit,
  onSelectRoute: (TransitRoute) -> Unit,
  onSelectVehicle: (VehicleUnit) -> Unit,
  onEmulationToggle: (Boolean) -> Unit,
  onRefreshVehicles: () -> Unit,
  onStartTracking: () -> Unit,
  onStopTracking: () -> Unit,
  onToggleOutputMode: () -> Unit,
  onSubBassBoostChange: (Float) -> Unit,
  onLowPassCutoffChange: (Float) -> Unit,
  onOverdriveChange: (Float) -> Unit,
  onKeepAliveToggle: (Boolean) -> Unit,
  onTtsPitchChange: (Float) -> Unit,
  onTestAnnouncement: () -> Unit,
  modifier: Modifier = Modifier,
) {
  BoxWithConstraints(modifier = modifier.fillMaxSize()) {
    val isWide = maxWidth >= 840.dp
    if (isWide) {
      Row(
        modifier = Modifier
          .fillMaxSize()
          .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
      ) {
        LazyColumn(
          modifier = Modifier.weight(1f),
          verticalArrangement = Arrangement.spacedBy(12.dp),
          contentPadding = PaddingValues(bottom = 24.dp),
        ) {
          item {
            TransitSelectionCard(
              state = state,
              onSelectTransportType = onSelectTransportType,
              onSelectRoute = onSelectRoute,
              onSelectVehicle = onSelectVehicle,
              onEmulationToggle = onEmulationToggle,
              onRefreshVehicles = onRefreshVehicles,
              onStartTracking = onStartTracking,
              onStopTracking = onStopTracking,
            )
          }
          item {
            LedTransitBoard(
              telemetry = state.telemetry,
              isSpeaking = state.isSpeaking,
            )
          }
        }
        LazyColumn(
          modifier = Modifier.weight(1f),
          verticalArrangement = Arrangement.spacedBy(12.dp),
          contentPadding = PaddingValues(bottom = 24.dp),
        ) {
          item {
            DspControlConsole(
              settings = state.dspSettings,
              subBassMeter = state.subBassMeter,
              onToggleMode = onToggleOutputMode,
              onSubBassBoostChange = onSubBassBoostChange,
              onLowPassCutoffChange = onLowPassCutoffChange,
              onOverdriveChange = onOverdriveChange,
              onKeepAliveToggle = onKeepAliveToggle,
              onTtsPitchChange = onTtsPitchChange,
              onTestAnnouncement = onTestAnnouncement,
            )
          }
        }
      }
    } else {
      LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        item {
          LedTransitBoard(
            telemetry = state.telemetry,
            isSpeaking = state.isSpeaking,
          )
        }
        item {
          TransitSelectionCard(
            state = state,
            onSelectTransportType = onSelectTransportType,
            onSelectRoute = onSelectRoute,
            onSelectVehicle = onSelectVehicle,
            onEmulationToggle = onEmulationToggle,
            onRefreshVehicles = onRefreshVehicles,
            onStartTracking = onStartTracking,
            onStopTracking = onStopTracking,
          )
        }
        item {
          DspControlConsole(
            settings = state.dspSettings,
            subBassMeter = state.subBassMeter,
            onToggleMode = onToggleOutputMode,
            onSubBassBoostChange = onSubBassBoostChange,
            onLowPassCutoffChange = onLowPassCutoffChange,
            onOverdriveChange = onOverdriveChange,
            onKeepAliveToggle = onKeepAliveToggle,
            onTtsPitchChange = onTtsPitchChange,
            onTestAnnouncement = onTestAnnouncement,
          )
        }
        item { Spacer(modifier = Modifier.height(12.dp)) }
      }
    }
  }
}

@Composable
private fun TransitSelectionCard(
  state: MainUiState,
  onSelectTransportType: (TransportType) -> Unit,
  onSelectRoute: (TransitRoute) -> Unit,
  onSelectVehicle: (VehicleUnit) -> Unit,
  onEmulationToggle: (Boolean) -> Unit,
  onRefreshVehicles: () -> Unit,
  onStartTracking: () -> Unit,
  onStopTracking: () -> Unit,
) {
  val telemetry = state.telemetry
  var vehicleMenuExpanded by remember { mutableStateOf(false) }

  Surface(
    modifier = Modifier.fillMaxWidth(),
    shape = RoundedCornerShape(18.dp),
    color = StudioSurface,
    border = BorderStroke(1.dp, StudioBorder),
    tonalElevation = 4.dp,
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      // Выбор типа транспорта: Автобус / Троллейбус
      SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
        TransportType.entries.forEachIndexed { index, type ->
          SegmentedButton(
            selected = telemetry.selectedType == type,
            onClick = { onSelectTransportType(type) },
            shape = SegmentedButtonDefaults.itemShape(
              index = index,
              count = TransportType.entries.size,
            ),
            modifier = Modifier.testTag("transport_type_${type.apiCode}"),
            icon = {
              Icon(
                imageVector =
                  if (type == TransportType.TROLLEYBUS) {
                    Icons.Rounded.ElectricBolt
                  } else {
                    Icons.Rounded.DirectionsBus
                  },
                contentDescription = null,
                modifier = Modifier.size(18.dp),
              )
            },
          ) {
            Text(text = type.labelRu)
          }
        }
      }

      // Выбор маршрута Кирова (быстрые чипсы + полный выпадающий список 1–702, К46, К53, Т1–Т8)
      var routeMenuExpanded by remember { mutableStateOf(false) }
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(
            text = "МАРШРУТ Г. КИРОВА (${state.routes.size})",
            style = MaterialTheme.typography.labelSmall,
            color = TextMuted,
          )
          Box {
            OutlinedButton(
              onClick = { routeMenuExpanded = true },
              modifier = Modifier.testTag("route_dropdown_button"),
              shape = RoundedCornerShape(10.dp),
              border = BorderStroke(1.dp, StudioBorder),
              contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
              Text(
                text = "Все маршруты",
                style = MaterialTheme.typography.labelMedium,
                color = LedAmber,
              )
              Icon(
                imageVector = Icons.Rounded.ArrowDropDown,
                contentDescription = "Список всех маршрутов Кирова",
                tint = LedAmber,
              )
            }
            DropdownMenu(
              expanded = routeMenuExpanded,
              onDismissRequest = { routeMenuExpanded = false },
            ) {
              state.routes.forEach { route ->
                DropdownMenuItem(
                  text = {
                    Text("№${route.number} • ${route.title}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                  },
                  onClick = {
                    onSelectRoute(route)
                    routeMenuExpanded = false
                  },
                )
              }
            }
          }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          items(state.routes, key = { it.id }) { route ->
            val selected = route.id == telemetry.selectedRoute?.id
            FilterChip(
              selected = selected,
              onClick = { onSelectRoute(route) },
              label = {
                Text(
                  text = "№${route.number}",
                  fontFamily = MonoLedFontFamily,
                  fontWeight = FontWeight.Bold,
                )
              },
              modifier = Modifier.testTag("route_chip_${route.id}"),
              colors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = LedAmber.copy(alpha = 0.22f),
                selectedLabelColor = LedAmber,
              ),
            )
          }
        }
        telemetry.selectedRoute?.let { route ->
          Text(
            text = route.title,
            style = MaterialTheme.typography.bodyMedium,
            color = TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }

      // Выбор конкретного борта из списка на линии
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Box(modifier = Modifier.weight(1f)) {
          OutlinedButton(
            onClick = { vehicleMenuExpanded = true },
            modifier = Modifier
              .fillMaxWidth()
              .testTag("vehicle_dropdown_button"),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, StudioBorder),
          ) {
            Text(
              text = telemetry.selectedVehicle?.boardNumber ?: "Выбрать борт на линии",
              modifier = Modifier.weight(1f),
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              color = MaterialTheme.colorScheme.onSurface,
            )
            Icon(
              imageVector = Icons.Rounded.ArrowDropDown,
              contentDescription = "Открыть список бортов",
            )
          }
          DropdownMenu(
            expanded = vehicleMenuExpanded,
            onDismissRequest = { vehicleMenuExpanded = false },
          ) {
            if (state.vehicles.isEmpty()) {
              DropdownMenuItem(
                text = { Text("Нет машин на линии или сервер ЦДС недоступен") },
                onClick = { vehicleMenuExpanded = false },
              )
            } else {
              state.vehicles.forEach { vehicle ->
                DropdownMenuItem(
                  text = {
                    Text("${vehicle.boardNumber} • ${vehicle.speedKmh.toInt()} км/ч • ${vehicle.headingDeg.toInt()}°")
                  },
                  onClick = {
                    onSelectVehicle(vehicle)
                    vehicleMenuExpanded = false
                  },
                )
              }
            }
          }
        }

        IconButton(
          onClick = onRefreshVehicles,
          modifier = Modifier.testTag("refresh_vehicles_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Refresh,
            contentDescription = "Обновить список бортов",
            tint = StudioCyan,
          )
        }
      }

      // Переключатель «Режим эмуляции»
      Surface(
        shape = RoundedCornerShape(12.dp),
        color = StudioSurfaceElevated,
        modifier = Modifier.fillMaxWidth(),
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = "Режим эмуляции маршрута",
              style = MaterialTheme.typography.titleMedium,
              color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
              text = "Виртуальный рейс по 5 остановкам Кирова для теста дома",
              style = MaterialTheme.typography.bodyMedium,
              color = TextMuted,
            )
          }
          Switch(
            checked = telemetry.isEmulationMode,
            onCheckedChange = onEmulationToggle,
            modifier = Modifier.testTag("emulation_mode_switch"),
            colors = SwitchDefaults.colors(
              checkedThumbColor = Color(0xFF0B0D10),
              checkedTrackColor = StudioCyan,
            ),
          )
        }
      }

      // Кнопка старта / остановки Foreground Service
      val isTracking = telemetry.isTracking
      Button(
        onClick = { if (isTracking) onStopTracking() else onStartTracking() },
        modifier = Modifier
          .fillMaxWidth()
          .height(52.dp)
          .testTag("tracking_toggle_button"),
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(
          containerColor = if (isTracking) BassCrimson else SignalEmerald,
          contentColor = Color(0xFF0B0D10),
        ),
      ) {
        Icon(
          imageVector = if (isTracking) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
          contentDescription = null,
          modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
          text = if (isTracking) "СТОП ОТСЛЕЖИВАНИЯ (FGS)" else "СТАРТ АВТОИНФОРМАТОРА (FGS)",
          fontFamily = MonoLedFontFamily,
          fontWeight = FontWeight.Bold,
          fontSize = 13.sp,
        )
      }
    }
  }
}
