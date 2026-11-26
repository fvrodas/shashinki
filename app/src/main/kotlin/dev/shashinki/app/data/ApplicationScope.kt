package dev.shashinki.app.data

import javax.inject.Qualifier

/** A process-wide scope for work that must outlive screens (device tracking, interval runs). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope
