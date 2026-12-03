package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Campaign
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.domain.model.DspOutputMode
import com.example.domain.model.DspSettings
import com.example.ui.theme.BassCrimson
import com.example.ui.theme.BassCrimsonDim
import com.example.ui.theme.LedAmber
import com.example.ui.theme.MonoLedFontFamily
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.StudioBorder
import com.example.ui.theme.StudioCyan
import com.example.ui.theme.StudioCyanDim
import com.example.ui.theme.StudioSurface
import com.example.ui.theme.StudioSurfaceElevated
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextSecondary
import kotlin.math.roundToInt

/**
 * Студийный DSP-пульт управления сабвуфером Edifier T5 + JBL Flip 5:
 * - Переключение на лету: «ТОЛЬКО БАСС (до 80–100 Гц + зуд)» <-> «ПОЛНЫЙ ДИАПАЗОН».
 * - Слайдер Sub-Bass Boost (0..24 дБ, от 0 Гц без срезов снизу).
 * - Слайдер частоты среза Butterworth LPF (80..100 Гц) + сатуратор/овердрайв.
 * - Индикатор активности 15 Гц keep-alive сигнала и кнопка «ТЕСТ ОБЪЯВЛЕНИЯ».
 */
@Composable
fun DspControlConsole(
  settings: DspSettings,
  subBassMeter: Float,
  onToggleMode: () -> Unit,
  onSubBassBoostChange: (Float) -> Unit,
  onLowPassCutoffChange: (Float) -> Unit,
  onOverdriveChange: (Float) -> Unit,
  onKeepAliveToggle: (Boolean) -> Unit,
  onTtsPitchChange: (Float) -> Unit,
  onTestAnnouncement: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val isBassOnly = settings.outputMode == DspOutputMode.BASS_ONLY
  val modeButtonBg by animateColorAsState(
    targetValue = if (isBassOnly) BassCrimsonDim else StudioCyanDim,
    animationSpec = spring(),
    label = "modeBg",
  )
  val modeButtonAccent by animateColorAsState(
    targetValue = if (isBassOnly) BassCrimson else StudioCyan,
    animationSpec = spring(),
    label = "modeAccent",
  )
  val animatedMeter by animateFloatAsState(
    targetValue = subBassMeter.coerceIn(0f, 1f),
    animationSpec = spring(),
    label = "meterAnim",
  )

  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = RoundedCornerShape(18.dp),
    color = StudioSurface,
    border = BorderStroke(1.dp, StudioBorder),
    tonalElevation = 4.dp,
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      // Заголовок пульта + живой VU-метр хода сабвуфера (0–100 Гц)
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Icon(
            imageVector = Icons.Rounded.Speaker,
            contentDescription = "DSP-пульт",
            tint = StudioCyan,
            modifier = Modifier.size(20.dp),
          )
          Column {
            Text(
              text = "ПУЛЬТ УПРАВЛЕНИЯ БАСОМ (0–100 ГЦ)",
              style = MaterialTheme.typography.titleMedium,
              color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
              text = "HPF отключён • Полный пропуск от 0 Гц",
              style = MaterialTheme.typography.labelSmall,
              color = SignalEmerald,
            )
          }
        }
      }

      // Сегментный LED-индикатор Sub-Bass excursion
      SubBassVuMeter(level = animatedMeter)

      // Большая кнопка-переключатель режимов звука на лету
      Surface(
        onClick = onToggleMode,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("toggle_dsp_mode_button"),
        shape = RoundedCornerShape(14.dp),
        color = modeButtonBg,
        border = BorderStroke(1.5.dp, modeButtonAccent),
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Icon(
              imageVector = Icons.Rounded.Waves,
              contentDescription = "Режим DSP",
              tint = modeButtonAccent,
              modifier = Modifier.size(24.dp),
            )
            Column {
              Text(
                text = "РЕЖИМ ЗВУКА (НА ЛЕТУ)",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary,
              )
              Text(
                text = settings.outputMode.fullLabel,
                fontFamily = MonoLedFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                color = modeButtonAccent,
              )
            }
          }
        }
      }

      // Слайдер Sub-Bass Boost
      DspSliderRow(
        label = "Усиление Sub-Bass Boost (0–100 Гц)",
        valueText = "+${settings.subBassBoostDb.roundToInt()} дБ",
        value = settings.subBassBoostDb,
        valueRange = 0f..24f,
        accent = LedAmber,
        testTag = "sub_bass_boost_slider",
        onValueChange = onSubBassBoostChange,
      )

      // Слайдер частоты среза Low-Pass фильтра (80-100 Гц)
      DspSliderRow(
        label = "Срез LPF Баттерворта (24 дБ/окт)",
        valueText = "${settings.lowPassCutoffHz.roundToInt()} Гц",
        value = settings.lowPassCutoffHz,
        valueRange = 80f..100f,
        accent = StudioCyan,
        testTag = "lpf_cutoff_slider",
        onValueChange = onLowPassCutoffChange,
      )

      // Слайдер нелинейного сатуратора/овердрайва («зуд» обшивки)
      DspSliderRow(
        label = "Сатуратор / «зуд» обшивки салона",
        valueText = "${(settings.overdriveIntensity * 100).roundToInt()}%",
        value = settings.overdriveIntensity,
        valueRange = 0f..1f,
        accent = BassCrimson,
        testTag = "overdrive_slider",
        onValueChange = onOverdriveChange,
      )

      // Слайдер низкого мужского тембра TTS
      DspSliderRow(
        label = "Тембр голоса TTS (солидный бас)",
        valueText = String.format("%.2f×", settings.ttsPitch),
        value = settings.ttsPitch,
        valueRange = 0.5f..1.2f,
        accent = SignalEmerald,
        testTag = "tts_pitch_slider",
        onValueChange = onTtsPitchChange,
      )

      // Переключатель 15 Гц Keep-Alive для JBL Flip 5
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
              text = "Фоновый сигнал 15 Гц (Keep-Alive)",
              style = MaterialTheme.typography.titleMedium,
              color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
              text = "Не даёт JBL Flip 5 засыпать на конечных остановках",
              style = MaterialTheme.typography.bodyMedium,
              color = TextMuted,
            )
          }
          Switch(
            checked = settings.keepAlive15HzEnabled,
            onCheckedChange = onKeepAliveToggle,
            modifier = Modifier.testTag("keep_alive_15hz_switch"),
            colors = SwitchDefaults.colors(
              checkedThumbColor = StudioBackgroundColor,
              checkedTrackColor = SignalEmerald,
            ),
          )
        }
      }

      // Кнопка «ТЕСТ ОБЪЯВЛЕНИЯ»
      Button(
        onClick = onTestAnnouncement,
        modifier = Modifier
          .fillMaxWidth()
          .height(52.dp)
          .testTag("test_announcement_button"),
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(
          containerColor = LedAmber,
          contentColor = Color(0xFF0B0D10),
        ),
      ) {
        Icon(
          imageVector = Icons.Rounded.Campaign,
          contentDescription = null,
          modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
          text = "ТЕСТ ОБЪЯВЛЕНИЯ",
          fontFamily = MonoLedFontFamily,
          fontWeight = FontWeight.Bold,
          fontSize = 14.sp,
        )
      }
    }
  }
}

private val StudioBackgroundColor = Color(0xFF0B0D10)

@Composable
private fun DspSliderRow(
  label: String,
  valueText: String,
  value: Float,
  valueRange: ClosedFloatingPointRange<Float>,
  accent: Color,
  testTag: String,
  onValueChange: (Float) -> Unit,
) {
  Column(modifier = Modifier.fillMaxWidth()) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = label,
        style = MaterialTheme.typography.bodyMedium,
        color = TextSecondary,
      )
      Text(
        text = valueText,
        fontFamily = MonoLedFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 13.sp,
        color = accent,
      )
    }
    Slider(
      value = value,
      onValueChange = onValueChange,
      valueRange = valueRange,
      modifier = Modifier
        .fillMaxWidth()
        .testTag(testTag),
      colors = SliderDefaults.colors(
        thumbColor = accent,
        activeTrackColor = accent,
        inactiveTrackColor = StudioBorder,
      ),
    )
  }
}

@Composable
private fun SubBassVuMeter(level: Float) {
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Icon(
          imageVector = Icons.Rounded.GraphicEq,
          contentDescription = null,
          tint = TextMuted,
          modifier = Modifier.size(14.dp),
        )
        Text(
          text = "SUB-BASS EXCURSION METER",
          style = MaterialTheme.typography.labelSmall,
          color = TextMuted,
        )
      }
      Text(
        text = "${(level * 100).roundToInt()}%",
        style = MaterialTheme.typography.labelSmall,
        color = if (level > 0.75f) BassCrimson else StudioCyan,
      )
    }

    Canvas(
      modifier = Modifier
        .fillMaxWidth()
        .height(14.dp)
        .background(Color(0xFF090B0E), RoundedCornerShape(6.dp))
        .padding(3.dp),
    ) {
      val segments = 24
      val gap = 3.dp.toPx()
      val segWidth = (size.width - gap * (segments - 1)) / segments
      val activeCount = (level * segments).roundToInt()

      for (i in 0 until segments) {
        val segColor =
          when {
            i >= activeCount -> StudioBorder.copy(alpha = 0.35f)
            i > 18 -> BassCrimson
            i > 12 -> LedAmber
            else -> SignalEmerald
          }
        drawRoundRect(
          color = segColor,
          topLeft = Offset(x = i * (segWidth + gap), y = 0f),
          size = Size(width = segWidth, height = size.height),
          cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
        )
      }
    }
  }
}
