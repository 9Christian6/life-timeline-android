package io.github.lifetimeline;

// A VPN can advertise its underlying Wi-Fi transport and unmetered capability.
enum SyncNetwork {
    VPN, DIRECT_WIFI, OTHER;

    static SyncNetwork classify(boolean vpn, boolean wifi, boolean validated, boolean unmetered) {
        if (vpn) return VPN;
        return wifi && validated && unmetered ? DIRECT_WIFI : OTHER;
    }

    boolean allowsOriginals(boolean manual) {
        return this == DIRECT_WIFI || (manual && this != VPN);
    }
}
