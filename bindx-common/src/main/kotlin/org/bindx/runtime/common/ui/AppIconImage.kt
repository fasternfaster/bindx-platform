package org.bindx.runtime.common.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.compose.foundation.Image
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import org.bindx.runtime.common.R

@Composable
fun AppIconImage(packageName: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val drawable = remember(packageName) {
        try {
            if (packageName.startsWith("referrer:")) {
                val appName = packageName.removePrefix("referrer:").trim()
                val pm = context.packageManager
                @Suppress("DEPRECATION")
                val match = pm.getInstalledApplications(0).firstOrNull { info ->
                    pm.getApplicationLabel(info).toString().equals(appName, ignoreCase = true)
                }
                if (match != null) pm.getApplicationIcon(match) else null
            } else {
                context.packageManager.getApplicationIcon(packageName)
            }
        } catch (_: Exception) {
            null
        }
    }
    if (drawable != null) {
        val bitmap = remember(drawable) {
            drawableToBitmap(drawable)
        }
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = null,
            modifier = modifier,
        )
    } else if (packageName == "org.bindx.runtime") {
        Image(
            painter = painterResource(id = R.drawable.ic_bindx_logo),
            contentDescription = "BindX",
            modifier = modifier,
        )
    } else if (packageName == "org.bindx.manager") {
        Image(
            painter = painterResource(id = R.drawable.ic_bindx_manager_logo),
            contentDescription = "BindX Manager",
            modifier = modifier,
        )
    } else {
        Icon(
            Icons.Default.Apps,
            contentDescription = null,
            tint = Color(0xFF80D8FF),
            modifier = modifier,
        )
    }
}

fun drawableToBitmap(drawable: Drawable): Bitmap {
    if (drawable is BitmapDrawable && drawable.bitmap != null) {
        return drawable.bitmap
    }
    val bitmap = Bitmap.createBitmap(
        if (drawable.intrinsicWidth > 0) drawable.intrinsicWidth else 96,
        if (drawable.intrinsicHeight > 0) drawable.intrinsicHeight else 96,
        Bitmap.Config.ARGB_8888,
    )
    val canvas = Canvas(bitmap)
    drawable.setBounds(0, 0, canvas.width, canvas.height)
    drawable.draw(canvas)
    return bitmap
}
