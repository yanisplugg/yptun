package org.olcbox.app.data.repository

import kotlinx.coroutines.flow.StateFlow
import org.olcbox.app.data.model.LocationBundleV4
import org.olcbox.app.data.model.LocationConfig
import org.olcbox.app.data.model.LocationEntry
import org.olcbox.app.data.model.LocationViewIndex

interface LocationsRepository {
    val changes: StateFlow<Long>
    suspend fun getBundle(): LocationBundleV4

    /**
     * Loads the lightweight view index (names + metadata only) so the UI can paint the location list
     * instantly on a cold start, before the full [getBundle] decode completes. Null when the platform
     * has no persisted index yet (first run / non-Android) — callers then fall back to [getBundle].
     */
    suspend fun getViewIndex(): LocationViewIndex?
    suspend fun saveBundle(bundle: LocationBundleV4)
    suspend fun exportBundle(): String
    suspend fun importText(text: String, subscriptionProxy: SubscriptionFetchProxy? = null): Boolean
    suspend fun refreshSubscriptions(subscriptionProxy: SubscriptionFetchProxy? = null): Int
    suspend fun refreshSubscription(
        subscriptionUrl: String,
        subscriptionProxy: SubscriptionFetchProxy? = null
    ): Int
    /**
     * Refreshes subscriptions whose update interval has elapsed. By default the schedule is keyed off
     * the last ATTEMPT (success or failure) so a periodic poll won't hammer an unreachable panel.
     * With [retryFailed] = true (used once per app launch) it is keyed off the last SUCCESSFUL refresh
     * only, so a subscription that's overdue but failed last time is retried again. Always silent.
     */
    suspend fun refreshDueSubscriptions(
        subscriptionProxy: SubscriptionFetchProxy? = null,
        retryFailed: Boolean = false
    ): Int

    /**
     * One-time backfill for subscriptions imported before the expiry field was captured: force-refreshes
     * only the URLs whose entries still have no stored expiry, ignoring the auto-refresh interval. Lets
     * the "show subscription expiry" toggle work on existing subscriptions without re-importing them.
     */
    suspend fun refreshSubscriptionsMissingExpiry(subscriptionProxy: SubscriptionFetchProxy? = null): Int

    /**
     * Reports usage for every subscription carrying a Happ/Remnawave `providerid` to the provider check
     * endpoint (`https://check.happ-proxy.com/provider?id=<id>`), once per calendar day per id — the
     * same provider-tracking behaviour as Happ. Best-effort and silent; no-op when no provider id.
     */
    suspend fun reportProviderUsage()

    suspend fun setSubscriptionUpdateInterval(subscriptionUrl: String, hours: Int)
    /** Enables/disables automatic refresh for a single subscription (manual refresh still works). */
    suspend fun setSubscriptionAutoUpdate(subscriptionUrl: String, enabled: Boolean)
    /** Sets the user's own name for a subscription; blank restores the panel's name. */
    suspend fun setSubscriptionCustomName(subscriptionUrl: String, name: String)
    /**
     * Sets (or, with a blank [link], removes) a cascade — a second proxy — for EVERY server of a subscription and
     * remembers it, so each later refresh puts it back. False (nothing changed) when [link] is not a usable proxy link
     * or the subscription does not exist.
     */
    suspend fun setSubscriptionCascade(subscriptionUrl: String, link: String): Boolean
    /** Pins / unpins one location (by storage id); a pinned free server is kept when the free servers are replaced. */
    suspend fun setLocationPinned(storageId: String, pinned: Boolean)
    /** Own VK call link(s) for a VK-TURN location (blank = back to the subscription's); survives subscription refreshes. */
    suspend fun setLocationVkLink(storageId: String, link: String)
    /** Client-side VK-TURN settings (link + auto-call + qWDTT/freeturn toggles) for a locked location. */
    suspend fun setLocationVkSettings(
        storageId: String,
        link: String,
        override: org.olcbox.app.data.model.LockedVkSettingsOverride,
    ) = setLocationVkLink(storageId, link)
    /**
     * Points a subscription (all its servers) at another URL — a moved panel, a re-issued link, a typo. Servers,
     * names and settings stay as they are; the next refresh downloads from the new URL. False (nothing changed)
     * when the new URL is not http(s), equals the old one, or already belongs to another subscription.
     */
    suspend fun changeSubscriptionUrl(oldUrl: String, newUrl: String): Boolean
    suspend fun saveLocation(storageId: String, location: LocationConfig)
    /** Reorders the subset of locations matching [orderedIds] in-place within their current bundle slots. */
    suspend fun reorderLocations(orderedIds: List<String>) = Unit
    suspend fun loadLocation(storageId: String): LocationConfig?
    suspend fun deleteLocation(storageId: String)

    /**
     * Deletes many locations in a single bundle rewrite (one load + one save), instead of N
     * sequential rewrites. Essential for long subscriptions where per-item deletion is O(N²).
     */
    suspend fun deleteLocations(storageIds: Collection<String>)
    suspend fun getAllLocations(): List<LocationEntry>
    suspend fun getActiveLocationId(): String?
    suspend fun setActiveLocationId(storageId: String?)
    suspend fun getActiveLocation(): LocationEntry?
    suspend fun getDeviceIdentity(): String
    /** Clears the cached WARP config so a fresh one is generated on next connect. */
    suspend fun resetTelegramWarpConfig()
}

data class SubscriptionFetchProxy(
    val host: String,
    val port: Int,
    val username: String = "",
    val password: String = ""
)
