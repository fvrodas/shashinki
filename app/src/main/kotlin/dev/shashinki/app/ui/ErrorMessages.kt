package dev.shashinki.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.shashinki.app.R

/** User-facing text for an error. Completed in a later task with the full plan §9.3 map. */
@Composable
fun errorMessage(error: Throwable): String = stringResource(R.string.error_generic, error.message ?: error.javaClass.simpleName)
