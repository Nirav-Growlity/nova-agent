package com.nova.agent.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ButtonDefaults
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.ImageProvider
import androidx.glance.action.actionStartActivity
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.components.FilledButton
import androidx.glance.appwidget.components.SquareIconButton
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.nova.agent.input.FloatingInputActivity
import com.nova.agent.input.PushToTalkActivity
import com.nova.agent.ui.Nova
import com.composables.icons.lucide.R as L

/**
 * Home-screen widget: "Type" opens the floating input, the mic is push-to-talk.
 * Always the app's dark Moonlight colors, not the wallpaper's, so it matches the app.
 */
class NovaWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent { Content() }
    }

    @Composable
    private fun Content() {
        Row(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(ColorProvider(Nova.surface))
                .cornerRadius(android.R.dimen.system_app_widget_background_radius)
                .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Nova",
                modifier = GlanceModifier.defaultWeight(),
                maxLines = 1,
                style = TextStyle(fontWeight = FontWeight.Medium, fontSize = 16.sp, color = ColorProvider(Nova.text)),
            )
            FilledButton(
                text = "Type",
                onClick = actionStartActivity<FloatingInputActivity>(),
                icon = ImageProvider(L.drawable.lucide_ic_keyboard),
                colors = ButtonDefaults.buttonColors(
                    backgroundColor = ColorProvider(Nova.raised),
                    contentColor = ColorProvider(Nova.text),
                ),
                maxLines = 1,
            )
            Spacer(GlanceModifier.width(8.dp))
            SquareIconButton(
                imageProvider = ImageProvider(L.drawable.lucide_ic_mic),
                contentDescription = "Talk to Nova",
                onClick = actionStartActivity<PushToTalkActivity>(),
                modifier = GlanceModifier.size(48.dp),
                backgroundColor = ColorProvider(Nova.accent),
                contentColor = ColorProvider(Nova.onAccent),
            )
        }
    }
}

class NovaWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = NovaWidget()
}
