package com.chrishonson.gemmavoice.bench

import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import com.chrishonson.gemmavoice.llm.CONTEXT_TOKENS
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

private const val DEFAULT_RUNS = 3
private const val PADDING_DP = 24f
private const val STATUS_TEXT_SIZE_SP = 18f

class LlmBenchmarkActivity : ComponentActivity() {

    private val runner by lazy { LlmBenchmarkRunner(applicationContext) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        val params = parseLlmBenchmarkParams(
            backend = intent.getStringExtra("backend"),
            runs = intent.getIntExtra("runs", DEFAULT_RUNS),
            model = intent.getStringExtra("model"),
            harness = intent.getStringExtra("harness"),
            contextTokens = intent.getIntExtra("context_tokens", CONTEXT_TOKENS),
            prompt = intent.getStringExtra("prompt"),
            textOnly = intent.getBooleanExtra("text_only", false),
            thinking = intent.getBooleanExtra("thinking", false)
        )

        val paddingPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            PADDING_DP,
            resources.displayMetrics
        ).toInt()
        val statusView = TextView(this).apply {
            text = "Loading"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, STATUS_TEXT_SIZE_SP)
            gravity = Gravity.CENTER
            setPadding(paddingPx, paddingPx, paddingPx, paddingPx)
        }
        val root = FrameLayout(this).apply {
            fitsSystemWindows = true
            addView(
                statusView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
        }
        setContentView(root)

        scope.launch {
            runner.run(params) { status ->
                runOnUiThread { statusView.text = status }
            }
        }
    }

    override fun onDestroy() {
        runner.cancel()
        scope.cancel()
        super.onDestroy()
    }
}
