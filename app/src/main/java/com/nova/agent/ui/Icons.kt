package com.nova.agent.ui

import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import com.composables.icons.lucide.R as L

/**
 * Nova's icons, all from Lucide (one line set, 24 grid, 2px stroke), drawn at 18–20dp.
 * Names describe what Nova means by them, so screens don't care which Lucide glyph is behind it.
 */
object NovaIcons {
    @Composable private fun lucide(@DrawableRes id: Int) = ImageVector.vectorResource(id)

    val Chat: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_message_square_text)
    val Voice: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_audio_lines)
    val Tune: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_sliders_horizontal)
    val Trace: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_list_tree)
    val Setup: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_shield_check)
    val Mic: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_mic)
    val Send: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_arrow_up)
    val Check: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_check)
    val Circle: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_circle)
    val CircleCheck: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_circle_check)
    val Close: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_x)
    val Gear: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_settings)
    val Scale: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_scale)
    val Headphones: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_headphones)
    val Phone: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_smartphone)
    val Key: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_key_round)
    val Pin: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_map_pin)
    val Spark: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_activity)
    val Flask: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_flask_conical)
    val Brain: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_brain)
    val Bell: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_bell)
    val Battery: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_battery_charging)
    val Layers: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_layers)
    val Whisper: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_wind)
    val Trash: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_trash_2)
    val Arrow: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_chevron_right)
    val Plus: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_plus)
    val Play: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_play)
    val Stop: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_square)
    val Pointer: ImageVector @Composable get() = lucide(L.drawable.lucide_ic_pointer)
}
