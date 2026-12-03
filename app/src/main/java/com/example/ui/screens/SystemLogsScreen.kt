package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.logging.LogEntry
import com.example.data.logging.LogLevel
import com.example.ui.theme.BassCrimson
import com.example.ui.theme.LedAmber
import com.example.ui.theme.MonoLedFontFamily
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.StudioBorder
import com.example.ui.theme.StudioCyan
import com.example.ui.theme.StudioSurface
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextSecondary

@Composable
fun SystemLogsScreen(
  logs: List<LogEntry>,
  onClearLogs: () -> Unit,
  modifier: Modifier = Modifier,
) {
  var selectedLevel by remember { mutableStateOf<LogLevel?>(null) }
  val visibleLogs =
    remember(logs, selectedLevel) {
      val filtered = if (selectedLevel == null) logs else logs.filter { it.level == selectedLevel }
      filtered.asReversed()
    }

  Column(
    modifier = modifier
      .fillMaxSize()
      .padding(horizontal = 16.dp, vertical = 12.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Text(
        text = "ЖУРНАЛ СИСТЕМЫ И ДИАГНОСТИКА",
        style = MaterialTheme.typography.titleMedium,
        color = StudioCyan,
      )
      IconButton(
        onClick = onClearLogs,
        modifier = Modifier.testTag("clear_logs_button"),
      ) {
        Icon(
          imageVector = Icons.Rounded.DeleteSweep,
          contentDescription = "Очистить логи",
          tint = BassCrimson,
        )
      }
    }

    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      item {
        FilterChip(
          selected = selectedLevel == null,
          onClick = { selectedLevel = null },
          label = { Text("Все (${logs.size})") },
        )
      }
      items(LogLevel.entries) { level ->
        FilterChip(
          selected = selectedLevel == level,
          onClick = { selectedLevel = if (selectedLevel == level) null else level },
          label = { Text(level.badge) },
        )
      }
    }

    if (visibleLogs.isEmpty()) {
      Surface(
        shape = RoundedCornerShape(14.dp),
        color = StudioSurface,
        border = BorderStroke(1.dp, StudioBorder),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Text(
          text = "Системные события появятся здесь после запуска опроса, геозон или теста DSP.",
          style = MaterialTheme.typography.bodyMedium,
          color = TextMuted,
          modifier = Modifier.padding(16.dp),
        )
      }
    } else {
      LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        contentPadding = PaddingValues(bottom = 20.dp),
      ) {
        items(visibleLogs, key = { it.id }) { entry ->
          val levelColor =
            when (entry.level) {
              LogLevel.ERROR -> BassCrimson
              LogLevel.WARN -> LedAmber
              LogLevel.GEO -> SignalEmerald
              LogLevel.DSP -> StudioCyan
              LogLevel.NET -> LedAmber
              LogLevel.INFO -> TextSecondary
            }

          Surface(
            shape = RoundedCornerShape(10.dp),
            color = StudioSurface,
            border = BorderStroke(1.dp, StudioBorder.copy(alpha = 0.6f)),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(
              modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
              verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
              ) {
                Text(
                  text = "[${entry.level.badge}] ${entry.tag}",
                  fontFamily = MonoLedFontFamily,
                  style = MaterialTheme.typography.labelSmall,
                  color = levelColor,
                )
                Text(
                  text = entry.timestampText,
                  fontFamily = MonoLedFontFamily,
                  style = MaterialTheme.typography.labelSmall,
                  color = TextMuted,
                )
              }
              Text(
                text = entry.message,
                fontFamily = MonoLedFontFamily,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
              )
            }
          }
        }
      }
    }
  }
}
