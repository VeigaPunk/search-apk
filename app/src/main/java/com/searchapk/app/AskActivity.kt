package com.searchapk.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.searchapk.app.ui.home.sharedQuestion

/**
 * "Ask Search" in other apps' share sheet and text-selection menu. Hands the text to Home's ask field
 * through [AppContainer.sharedQuestion] and opens the app; nothing is
 * sent to a provider until the user does.
 * It draws nothing, and is separate from [MainActivity] so the app stays one task with one screen stack.
 */
class AskActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Another app wrote the extras: ones that cannot be read count as no text.
        val question = runCatching {
            when (intent.action) {
                Intent.ACTION_PROCESS_TEXT -> sharedQuestion(null, intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT))
                Intent.ACTION_SEND ->
                    sharedQuestion(intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT), intent.getCharSequenceExtra(Intent.EXTRA_TEXT))
                else -> null
            }
        }.getOrNull()
        if (question != null) (application as SearchApp).container.sharedQuestion.value = question
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        finish()
    }
}
