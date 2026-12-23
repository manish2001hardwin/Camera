package com.aethercam.camera

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.aethercam.coach.Advice
import com.aethercam.coach.CoachState
import com.aethercam.coach.Joint
import com.aethercam.coach.PoseTemplate

private val bones = listOf(
    Joint.LEFT_SHOULDER to Joint.RIGHT_SHOULDER,
    Joint.LEFT_HIP to Joint.RIGHT_HIP,
    Joint.LEFT_SHOULDER to Joint.LEFT_HIP,
    Joint.RIGHT_SHOULDER to Joint.RIGHT_HIP,
    Joint.LEFT_SHOULDER to Joint.LEFT_ELBOW,
    Joint.LEFT_ELBOW to Joint.LEFT_WRIST,
    Joint.RIGHT_SHOULDER to Joint.RIGHT_ELBOW,
    Joint.RIGHT_ELBOW to Joint.RIGHT_WRIST,
    Joint.LEFT_HIP to Joint.LEFT_KNEE,
    Joint.LEFT_KNEE to Joint.LEFT_ANKLE,
    Joint.RIGHT_HIP to Joint.RIGHT_KNEE,
    Joint.RIGHT_KNEE to Joint.RIGHT_ANKLE,
)

/** Translucent outline of the chosen pose, in the preview's own coordinates. */
@Composable
fun GhostOverlay(template: PoseTemplate, matched: Boolean, modifier: Modifier = Modifier) {
    val color = if (matched) Color(0x9966E08A) else Color(0x80FFFFFF)
    Canvas(modifier.fillMaxSize()) {
        fun at(joint: Joint) = template.landmarks.getValue(joint).let {
            Offset(it.x * size.width, it.y * size.height)
        }
        bones.forEach { (from, to) ->
            drawLine(color, at(from), at(to), strokeWidth = 10.dp.toPx(), cap = StrokeCap.Round)
        }
        val shoulders = (at(Joint.LEFT_SHOULDER) + at(Joint.RIGHT_SHOULDER)) / 2f
        val head = (at(Joint.NOSE) - shoulders).getDistance() * 0.55f
        drawCircle(color, radius = head, center = at(Joint.NOSE), style = Stroke(3.dp.toPx()))
    }
}

@Composable
fun CoachHud(advice: Advice, modifier: Modifier = Modifier) {
    val (label, tint) = when (advice.state) {
        CoachState.ADJUST -> "Theek karo" to Color(0xCCB3541E)
        CoachState.NEARLY -> "Thoda aur" to Color(0xCC8A7A14)
        CoachState.HOLD -> "Perfect" to Color(0xCC1E7A45)
    }
    Text(
        "$label · ${advice.hint}",
        color = Color.White,
        modifier = modifier
            .background(tint, RoundedCornerShape(20.dp))
            .padding(horizontal = 16.dp, vertical = 8.dp),
    )
}
