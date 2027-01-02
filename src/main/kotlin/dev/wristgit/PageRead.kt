package dev.wristgit

internal inline fun <T> Result<T>.completePageRead(
    markerPresent: Boolean,
    latest: Boolean,
    removeMarker: () -> Unit,
    show: (T) -> Unit,
    fail: (Throwable) -> Unit
) {
    // Local diff navigation clears the rows without starting a newer request.
    if (!markerPresent) return
    removeMarker()
    if (latest) fold(show, fail)
}
