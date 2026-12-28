package dev.wristgit

import android.content.Context
import android.content.res.Resources
import java.util.Locale

/** Resolves string resources from anywhere, including pure helpers without a Context. */
internal object Texts {
    @Volatile private var resources: Resources? = null
    @Volatile private var testResolver: ((Int, Array<out Any?>) -> String)? = null

    fun init(context: Context) {
        resources = context.applicationContext.resources
    }

    fun installTestResolver(resolver: ((Int, Array<out Any?>) -> String)?) {
        testResolver = resolver
    }

    fun get(id: Int, vararg args: Any?): String {
        testResolver?.let { return it(id, args) }
        val res = resources ?: throw IllegalStateException("Texts not initialized")
        val value = res.getString(id)
        return if (args.isEmpty()) value else String.format(Locale.getDefault(), value, *args)
    }
}

internal fun str(id: Int, vararg args: Any?): String = Texts.get(id, *args)
