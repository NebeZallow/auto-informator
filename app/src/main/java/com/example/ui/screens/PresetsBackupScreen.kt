package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.example.data.local.db.DspPresetEntity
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
import kotlin.math.roundToInt

@Composable
fun PresetsBackupScreen(
  state: MainUiState,
  onPickAudioFolder: () -> Unit,
  onClearAudioFolder: () -> Unit,
  onSavePreset: (String) -> Unit,
  onApplyPreset: (DspPresetEntity) -> Unit,
  onDeletePreset: (Long) -> Unit,
  onExportJson: () -> Unit,
  onImportJson: () -> Unit,
  modifier: Modifier = Modifier,
) {
  var newPresetName by remember { mutableStateOf("") }

  LazyColumn(
    modifier = modifier.fillMaxSize(),
    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    verticalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    // Карточка выбора папки SAF с пользовательскими MP3/WAV
    item {
      Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = StudioSurface,
        border = BorderStroke(1.dp, StudioBorder),
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Text(
            text = "ПОЛЬЗОВАТЕЛЬСКИЕ ОБЪЯВЛЕНИЯ (SAF)",
            style = MaterialTheme.typography.titleMedium,
            color = LedAmber,
          )
          Text(
            text = "Подключите папку с MP3/WAV-файлами (напр. «театральная_площадь.mp3» или «прибытие_цум.wav»). Если файл не найден — сработает низкий мужской TTS.",
            style = MaterialTheme.typography.bodyMedium,
            color = TextSecondary,
          )
          val folderUri = state.dspSettings.customAudioFolderUri
          Surface(
            shape = RoundedCornerShape(10.dp),
            color = StudioSurfaceElevated,
            modifier = Modifier.fillMaxWidth(),
          ) {
            Text(
              text =
                if (folderUri != null) {
                  "Папка подключена • Найдено аудиофайлов: ${state.safAudioFilesCount}"
                } else {
                  "Папка не выбрана (активен только встроенный TTS)"
                },
              style = MaterialTheme.typography.labelMedium,
              color = if (folderUri != null) SignalEmerald else TextMuted,
              modifier = Modifier.padding(12.dp),
            )
          }
          Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
              onClick = onPickAudioFolder,
              modifier = Modifier
                .weight(1f)
                .testTag("pick_saf_folder_button"),
              shape = RoundedCornerShape(12.dp),
              colors = ButtonDefaults.buttonColors(
                containerColor = StudioCyan,
                contentColor = Color(0xFF0B0D10),
              ),
            ) {
              Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(6.dp))
              Text("Выбрать папку")
            }
            if (folderUri != null) {
              OutlinedButton(
                onClick = onClearAudioFolder,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, StudioBorder),
              ) {
                Text("Сбросить", color = BassCrimson)
              }
            }
          }
        }
      }
    }

    // Сохранение текущего пресета в Room + JSON экспорт/импорт
    item {
      Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = StudioSurface,
        border = BorderStroke(1.dp, StudioBorder),
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Text(
            text = "ПРЕСЕТЫ ROOM И РЕЗЕРВНАЯ КОПИЯ JSON",
            style = MaterialTheme.typography.titleMedium,
            color = StudioCyan,
          )
          OutlinedTextField(
            value = newPresetName,
            onValueChange = { newPresetName = it },
            label = { Text("Название нового пресета DSP") },
            singleLine = true,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("preset_name_input"),
          )
          Button(
            onClick = {
              onSavePreset(newPresetName)
              newPresetName = ""
            },
            modifier = Modifier
              .fillMaxWidth()
              .testTag("save_preset_button"),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
              containerColor = LedAmber,
              contentColor = Color(0xFF0B0D10),
            ),
          ) {
            Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("Сохранить текущие настройки в Room")
          }
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            OutlinedButton(
              onClick = onExportJson,
              modifier = Modifier
                .weight(1f)
                .testTag("export_json_button"),
              shape = RoundedCornerShape(12.dp),
              border = BorderStroke(1.dp, StudioCyan),
            ) {
              Icon(Icons.Rounded.Upload, contentDescription = null, tint = StudioCyan, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(6.dp))
              Text("Экспорт JSON", color = StudioCyan)
            }
            OutlinedButton(
              onClick = onImportJson,
              modifier = Modifier
                .weight(1f)
                .testTag("import_json_button"),
              shape = RoundedCornerShape(12.dp),
              border = BorderStroke(1.dp, SignalEmerald),
            ) {
              Icon(Icons.Rounded.Download, contentDescription = null, tint = SignalEmerald, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(6.dp))
              Text("Импорт JSON", color = SignalEmerald)
            }
          }
        }
      }
    }

    item {
      Text(
        text = "СОХРАНЁННЫЕ ПРЕСЕТЫ (${state.presets.size})",
        style = MaterialTheme.typography.labelLarge,
        color = TextMuted,
      )
    }

    if (state.presets.isEmpty()) {
      item {
        Surface(
          shape = RoundedCornerShape(14.dp),
          color = StudioSurface,
          modifier = Modifier.fillMaxWidth(),
        ) {
          Text(
            text = "Список пресетов пуст. Сохраните текущую конфигурацию DSP или импортируйте JSON.",
            style = MaterialTheme.typography.bodyMedium,
            color = TextMuted,
            modifier = Modifier.padding(16.dp),
          )
        }
      }
    } else {
      items(state.presets, key = { it.id }) { preset ->
        PresetItemCard(
          preset = preset,
          onApply = { onApplyPreset(preset) },
          onDelete = { onDeletePreset(preset.id) },
        )
      }
    }

    item { Spacer(modifier = Modifier.height(12.dp)) }
  }
}

@Composable
private fun PresetItemCard(
  preset: DspPresetEntity,
  onApply: () -> Unit,
  onDelete: () -> Unit,
) {
  Surface(
    modifier = Modifier.fillMaxWidth(),
    shape = RoundedCornerShape(14.dp),
    color = StudioSurface,
    border = BorderStroke(1.dp, StudioBorder),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 14.dp, vertical = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
          text = preset.name,
          style = MaterialTheme.typography.titleMedium,
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = "Boost +${preset.subBassBoostDb.roundToInt()} дБ • LPF ${preset.lowPassCutoffHz.roundToInt()} Гц • Зуд ${(preset.overdriveIntensity * 100).roundToInt()}%",
          fontFamily = MonoLedFontFamily,
          style = MaterialTheme.typography.labelSmall,
          color = TextSecondary,
        )
      }
      Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(
          onClick = onApply,
          modifier = Modifier.testTag("apply_preset_${preset.id}"),
        ) {
          Text("Применить", color = LedAmber, fontWeight = FontWeight.Bold)
        }
        IconButton(
          onClick = onDelete,
          modifier = Modifier.testTag("delete_preset_${preset.id}"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Delete,
            contentDescription = "Удалить пресет",
            tint = BassCrimson,
          )
        }
      }
    }
  }
}
