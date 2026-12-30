package dev.rahul.rexwatch

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The launcher icon as the Pixel launcher masks it: plain, then themed light and dark. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w720dp-h240dp-xhdpi")
class IconShot {
    @Test fun icon() = captureRoboImage("build/shots/icon.png") {
        Row(Modifier.background(Color(0xFFE8ECEC)).padding(24.dp), Arrangement.spacedBy(24.dp)) {
            Box(Modifier.size(144.dp).clip(CircleShape)) {
                Image(painterResource(R.drawable.ic_launcher_bg), null, Modifier.requiredSize(216.dp))
                Image(painterResource(R.drawable.ic_launcher_fg), null, Modifier.requiredSize(216.dp))
            }
            Box(Modifier.size(144.dp).clip(RoundedCornerShape(40.dp))) {
                Image(painterResource(R.drawable.ic_launcher_bg), null, Modifier.requiredSize(216.dp))
                Image(painterResource(R.drawable.ic_launcher_fg), null, Modifier.requiredSize(216.dp))
            }
            Box(Modifier.size(144.dp).clip(CircleShape).background(Color(0xFFCCE8EA))) {
                Image(painterResource(R.drawable.ic_launcher_mono), null, Modifier.requiredSize(216.dp), colorFilter = ColorFilter.tint(Color(0xFF1D4E52)))
            }
            Box(Modifier.size(144.dp).clip(CircleShape).background(Color(0xFF1D3436))) {
                Image(painterResource(R.drawable.ic_launcher_mono), null, Modifier.requiredSize(216.dp), colorFilter = ColorFilter.tint(Color(0xFFBCEBEF)))
            }
        }
    }
}
