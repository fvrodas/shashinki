package dev.shashinki.app.ui

import android.content.res.Resources
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources

/** Text to show, as a resource and its arguments. Arguments may themselves be [UiText]. */
sealed interface UiText {
    val res: Int

    fun resolve(resources: Resources): String

    data class Str(@param:StringRes override val res: Int, val args: List<Any>) : UiText {
        override fun resolve(resources: Resources): String = resources.getString(res, *args.resolved(resources))
    }

    data class Plural(@param:PluralsRes override val res: Int, val quantity: Int, val args: List<Any>) : UiText {
        override fun resolve(resources: Resources): String =
            resources.getQuantityString(res, quantity, *args.resolved(resources))
    }

    companion object {
        operator fun invoke(@StringRes res: Int, vararg args: Any): UiText = Str(res, args.toList())

        fun plural(@PluralsRes res: Int, quantity: Int, vararg args: Any): UiText = Plural(res, quantity, args.toList())
    }
}

private fun List<Any>.resolved(resources: Resources): Array<Any> =
    map { if (it is UiText) it.resolve(resources) else it }.toTypedArray()

@Composable
fun UiText.resolve(): String = resolve(LocalResources.current)
