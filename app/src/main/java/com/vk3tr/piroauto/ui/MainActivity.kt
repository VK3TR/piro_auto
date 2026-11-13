package com.vk3tr.piroauto.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.vk3tr.piroauto.R

/**
 * The phone screen (docs/phase1-plan.md, "Phone screen"). Phase 1 fills in
 * the status view, settings and the RF waterfall; this is a placeholder.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    StatusScreen()
                }
            }
        }
    }
}

@Composable
fun StatusScreen() {
    Column(modifier = Modifier.padding(24.dp)) {
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.not_connected), style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text("Server settings, the status view and the RF waterfall will appear here.")
    }
}

@Preview(showBackground = true)
@Composable
private fun StatusScreenPreview() {
    MaterialTheme { StatusScreen() }
}
