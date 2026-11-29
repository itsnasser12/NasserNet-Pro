package com.nassernet.pro

import android.content.Context

object VpnAppPolicy {

    /**
     * Returns packages that must bypass the local VPN.
     *
     * Bypass policy:
     * 1. NasserNet Pro itself.
     * 2. User-selected applications (including selected system apps).
     *
     * All other installed applications, including system applications,
     * remain routed through the local VPN firewall.
     */
    fun getDisallowedPackages(context: Context): Set<String> {
        val packageManager = context.packageManager
        val selectedPackages = AppPrefs.getSelectedGames(context)

        // Keep only currently installed packages. This avoids passing stale
        // package names to VpnService.Builder.addDisallowedApplication().
        val installedPackages = packageManager
            .getInstalledApplications(0)
            .mapTo(mutableSetOf()) { it.packageName }

        return buildSet {
            // The firewall app must retain its own normal network access.
            add(context.packageName)

            // Only explicitly selected apps bypass the VPN.
            // System apps are NOT automatically excluded anymore.
            selectedPackages
                .asSequence()
                .filter { it in installedPackages }
                .forEach { add(it) }
        }
    }
}
