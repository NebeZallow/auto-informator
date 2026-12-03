package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DirectionsBus
import androidx.compose.material.icons.rounded.ElectricBolt
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.domain.model.ConnectionStatus
import com.example.domain.model.GeofencePhase
import com.example.domain.model.TrackingTelemetry
import com.example.domain.model.TransportType
import com.example.ui.theme.BassCrimson
import com.example.ui.theme.LedAmber
import com.example.ui.theme.LedAmberDim
import com.example.ui.theme.LedAmberGlow
import com.example.ui.theme.MonoLedFontFamily
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.StudioBorder
import com.example.ui.theme.StudioCyan
import com.example.ui.theme.StudioSurface
import com.example.ui.theme.StudioSurfaceElevated
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextSecondary

/**
 * Электронное LED-табло общественного транспорта Кирова:
 * отображает номер маршрута, текущую и следующую остановку, дистанцию до геозоны в метрах,
 * скорость борта, статус связи с ЦДС/эмулятором и фазу автоинформатора.
 */
@Composable
fun LedTransitBoard(
  telemetry: TrackingTelemetry,
  isSpeaking: Boolean,
  modifier: Modifier = Modifier,
) {
  val statusColor by animateColorAsState(
    targetValue = when (telemetry.connectionStatus) {
      ConnectionStatus.ONLINE_CDS -> SignalEmerald
      ConnectionStatus.EMPTY_LINE -> LedAmber
      ConnectionStatus.EMULATION -> StudioCyan
      ConnectionStatus.CONNECTING -> LedAmber
      ConnectionStatus.ERROR_FALLBACK -> BassCrimson
      ConnectionStatus.DISCONNECTED -> TextMuted
    },
    animationSpec = spring(),
    label = "statusColor",
  )

  val phaseColor by animateColorAsState(
    targetValue = when (telemetry.geofencePhase) {
      GeofencePhase.AT_STOP -> SignalEmerald
      GeofencePhase.DEPARTED -> LedAmberGlow
      GeofencePhase.APPROACHING -> StudioCyan
      GeofencePhase.IDLE -> TextMuted
    },
    animationSpec = spring(),
    label = "phaseColor",
  )

  val animatedDistance by animateFloatAsState(
    targetValue = telemetry.distanceToTargetMeters.toFloat(),
    animationSpec = spring(),
    label = "distanceAnim",
  )

  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = RoundedCornerShape(18.dp),
    color = Color(0xFF0E1117),
    border = BorderStroke(1.5.dp, if (telemetry.isTracking) LedAmber.copy(alpha = 0.55f) else StudioBorder),
    tonalElevation = 6.dp,
  ) {
    Box(modifier = Modifier.fillMaxWidth()) {
      // Фоновая матрица точек LED-панели
      Canvas(modifier = Modifier.matchParentSize()) {
        val step = 14.dp.toPx()
        var x = step * 0.5f
        while (x < size.width) {
          var y = step * 0.5f
          while (y < size.height) {
            drawCircle(
              color = LedAmber.copy(alpha = 0.045f),
              radius = 1.2.dp.toPx(),
              center = Offset(x, y),
            )
            y += step
          }
          x += step
        }
      }

      Column(
        modifier = Modifier
          .fillMaxWidth()
          .background(
            Brush.verticalGradient(
              listOf(
                LedAmber.copy(alpha = 0.06f),
                Color.Transparent,
              )
            )
          )
          .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        // Верхняя строка: бейдж маршрута + статус связи + индикатор речи
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Box(
              modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(LedAmberDim.copy(alpha = 0.85f))
                .border(1.dp, LedAmber, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Icon(
                  imageVector =
                    if (telemetry.selectedType == TransportType.TROLLEYBUS) {
                      Icons.Rounded.ElectricBolt
                    } else {
                      Icons.Rounded.DirectionsBus
                    },
                  contentDescription = telemetry.selectedType.labelRu,
                  tint = LedAmberGlow,
                  modifier = Modifier.size(18.dp),
                )
                Text(
                  text = "№ ${telemetry.selectedRoute?.number ?: "--"}",
                  fontFamily = MonoLedFontFamily,
                  fontWeight = FontWeight.Bold,
                  fontSize = 18.sp,
                  color = LedAmberGlow,
                )
              }
            }

            Column {
              Text(
                text = telemetry.selectedVehicle?.boardNumber ?: "Борт не выбран",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Box(
                  modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(statusColor),
                )
                Text(
                  text = telemetry.connectionStatus.labelRu,
                  style = MaterialTheme.typography.labelSmall,
                  color = statusColor,
                )
              }
            }
          }

          if (isSpeaking) {
            Surface(
              shape = RoundedCornerShape(8.dp),
              color = SignalEmerald.copy(alpha = 0.16f),
              border = BorderStroke(1.dp, SignalEmerald),
            ) {
              Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
              ) {
                Icon(
                  imageVector = Icons.Rounded.GraphicEq,
                  contentDescription = "Идёт объявление",
                  tint = SignalEmerald,
                  modifier = Modifier.size(14.dp),
                )
                Text(
                  text = "ЭФИР",
                  style = MaterialTheme.typography.labelSmall,
                  color = SignalEmerald,
                )
              }
            }
          }
        }

        // Главный блок LED-табло: Текущая и Следующая остановка
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF07090C))
            .border(1.dp, StudioBorder, RoundedCornerShape(12.dp))
            .padding(14.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = "ТЕКУЩАЯ / ЦЕЛЕВАЯ ОСТАНОВКА",
              style = MaterialTheme.typography.labelSmall,
              color = TextMuted,
            )
            Text(
              text = telemetry.geofencePhase.labelRu.uppercase(),
              style = MaterialTheme.typography.labelSmall,
              color = phaseColor,
            )
          }

          Text(
            text = (telemetry.currentStop?.name ?: "ОЖИДАНИЕ МАРШРУТА").uppercase(),
            fontFamily = MonoLedFontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 23.sp,
            lineHeight = 28.sp,
            color = LedAmber,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
          )

          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Row(
              modifier = Modifier.weight(1f),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Text(
                text = "СЛЕД:",
                style = MaterialTheme.typography.labelMedium,
                color = TextMuted,
              )
              Text(
                text = telemetry.nextStop?.name ?: "—",
                fontFamily = MonoLedFontFamily,
                fontWeight = FontWeight.Medium,
                fontSize = 15.sp,
                color = StudioCyan,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
            Text(
              text = "${telemetry.activeDirection.labelRu} • ${telemetry.headingDeg.toInt()}°",
              style = MaterialTheme.typography.labelSmall,
              color = TextMuted,
            )
          }

          Text(
            text = "Схема: ${telemetry.stopSchemeSource}",
            style = MaterialTheme.typography.labelSmall,
            color = TextMuted,
          )
        }

        // Нижняя строка телеметрии: дистанция (м), скорость (км/ч) и последнее объявление
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          TelemetryTile(
            icon = {
              Icon(
                imageVector = Icons.Rounded.Radar,
                contentDescription = "Дистанция до остановки",
                tint = LedAmber,
                modifier = Modifier.size(16.dp),
              )
            },
            label = "ДИСТАНЦИЯ",
            value = if (telemetry.isTracking) "${animatedDistance.toInt()} м" else "— м",
            accent = LedAmberGlow,
            modifier = Modifier.weight(1f),
          )
          TelemetryTile(
            icon = {
              Icon(
                imageVector = Icons.Rounded.Speed,
                contentDescription = "Скорость транспорта",
                tint = StudioCyan,
                modifier = Modifier.size(16.dp),
              )
            },
            label = "СКОРОСТЬ",
            value = "${telemetry.speedKmh.toInt()} км/ч",
            accent = StudioCyan,
            modifier = Modifier.weight(1f),
          )
        }

        Surface(
          shape = RoundedCornerShape(10.dp),
          color = StudioSurfaceElevated.copy(alpha = 0.7f),
          modifier = Modifier.fillMaxWidth(),
        ) {
          Text(
            text = "Автоинформатор: ${telemetry.lastAnnouncementText}",
            style = MaterialTheme.typography.bodyMedium,
            color = TextSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
          )
        }

        telemetry.errorMessage?.let { err ->
          Text(
            text = err,
            style = MaterialTheme.typography.labelMedium,
            color = BassCrimson,
          )
        }
      }
    }
  }
}

@Composable
private fun TelemetryTile(
  icon: @Composable () -> Unit,
  label: String,
  value: String,
  accent: Color,
  modifier: Modifier = Modifier,
) {
  Surface(
    modifier = modifier,
    shape = RoundedCornerShape(12.dp),
    color = StudioSurface,
    border = BorderStroke(1.dp, StudioBorder),
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      icon()
      Spacer(modifier = Modifier.width(8.dp))
      Column {
        Text(
          text = label,
          style = MaterialTheme.typography.labelSmall,
          color = TextMuted,
        )
        Text(
          text = value,
          fontFamily = MonoLedFontFamily,
          fontWeight = FontWeight.Bold,
          fontSize = 18.sp,
          color = accent,
        )
      }
    }
  }
}
