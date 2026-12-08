package org.olcbox.app.ui.components

internal actual object VkBrowserLogin {
    actual fun isSupported(): Boolean = false
    actual suspend fun login(): Result<VkBrowserSession> =
        Result.failure(UnsupportedOperationException("Встроенный браузер доступен только на ПК"))
}
