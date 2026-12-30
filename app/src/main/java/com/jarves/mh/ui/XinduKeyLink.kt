package com.jarves.mh.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Launch
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.jarves.mh.R

@Composable
internal fun XinduKeyLink() {
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    TextButton(onClick = {
        try {
            uriHandler.openUri("https://xindu.xyz")
        } catch (_: IllegalArgumentException) {
            Toast.makeText(context, R.string.vm_browser_open_failed_url, Toast.LENGTH_SHORT).show()
        }
    }) {
        Text(stringResource(R.string.provider_get_xindu_key), modifier = Modifier.weight(1f, fill = false))
        Spacer(Modifier.width(6.dp))
        Icon(Icons.AutoMirrored.Filled.Launch, null, Modifier.size(16.dp))
    }
}
