package io.github.nodyssey.ui.common

/**
 * Whether this platform runs the Compose Navigation 3 stack that supports opting into
 * `SharedTransitionLayout` shared-element transitions (currently Android only; iOS uses
 * `UINavigationController` in `NativeShell.kt`).
 */
internal expect val sharedElementTransitionSupported: Boolean

/**
 * Whether this platform supports Android-style predictive back gesture animations on the
 * Navigation 3 stack.
 */
internal expect val predictiveBackSupported: Boolean
