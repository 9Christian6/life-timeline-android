package io.github.lifetimeline;

public final class SyncNetworkRegression {
    public static void main(String[] args) {
        for (int flags = 0; flags < 16; flags++) {
            boolean vpn = (flags & 1) != 0;
            boolean wifi = (flags & 2) != 0;
            boolean validated = (flags & 4) != 0;
            boolean unmetered = (flags & 8) != 0;
            SyncNetwork network = SyncNetwork.classify(vpn, wifi, validated, unmetered);
            assert network.allowsOriginals(false) == (flags == 14);
            assert network.allowsOriginals(true) == !vpn;
            assert (network == SyncNetwork.VPN) == vpn;
        }
    }
}
