package com.chrishonson.gemmavoice.bench

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.chrishonson.gemmavoice.GemmaVoiceTheme
import com.chrishonson.gemmavoice.llm.CONTEXT_TOKENS

private const val DEFAULT_RUNS = 3
private const val PADDING_DP = 24

class LlmBenchmarkActivity : ComponentActivity() {

    private val runner by lazy { LlmBenchmarkRunner(applicationContext) }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        val params = parseLlmBenchmarkParams(
            backend = intent.getStringExtra("backend"),
            runs = intent.getIntExtra("runs", DEFAULT_RUNS),
            model = intent.getStringExtra("model"),
            harness = intent.getStringExtra("harness"),
            contextTokens = intent.getIntExtra("context_tokens", CONTEXT_TOKENS),
            prompt = intent.getStringExtra("prompt")
        )

        setContent {
            GemmaVoiceTheme {
                var statusText by remember { mutableStateOf("Loading") }

                LaunchedEffect(Unit) {
                    runner.run(params) { statusText = it }
                }

                BenchmarkScreen(statusText = statusText)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        runner.close()
    }
}

@Composable
private fun BenchmarkScreen(statusText: String) {
    Surface(
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        color = MaterialTheme.colorScheme.background
    ) {
        Box(
            modifier = Modifier.fillMaxSize().padding(PADDING_DP.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = statusText,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground
            )
        }
    }
}
