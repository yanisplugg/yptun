package org.olcbox.app.ui.components

internal data class VkBrowserSession(
    val cookies: String,
    val userAgent: String,
)

internal expect object VkBrowserLogin {
    fun isSupported(): Boolean
    suspend fun login(): Result<VkBrowserSession>
}
