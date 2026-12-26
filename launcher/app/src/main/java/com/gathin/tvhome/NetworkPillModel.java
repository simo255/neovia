package com.gathin.tvhome;

import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Pure network-pill state model, diff calculation, and single-flight refresh coordinator.
 * Keeps binder queries off the UI thread and avoids redundant view mutations when state is unchanged.
 */
final class NetworkPillModel {

    /** Immutable connectivity snapshot collected off the UI thread. */
    static final class Snapshot {
        final boolean online;
        final boolean ethernet;
        final boolean wifi;
        final boolean vpn;
        final String ssid;
        final int flame;
        final boolean steady;

        Snapshot(boolean online, boolean ethernet, boolean wifi, boolean vpn,
                 String ssid, int flame, boolean steady) {
            this.online = online;
            this.ethernet = ethernet;
            this.wifi = wifi;
            this.vpn = online && vpn;
            this.ssid = ssid == null ? "" : ssid;
            this.flame = flame;
            this.steady = steady;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Snapshot)) return false;
            Snapshot other = (Snapshot) o;
            return online == other.online
                    && ethernet == other.ethernet
                    && wifi == other.wifi
                    && vpn == other.vpn
                    && flame == other.flame
                    && steady == other.steady
                    && ssid.equals(other.ssid);
        }

        @Override
        public int hashCode() {
            return Objects.hash(online, ethernet, wifi, vpn, ssid, flame, steady);
        }
    }

    /** Static pill configuration and localized strings for rendering. */
    static final class Config {
        final boolean networkPillEnabled;
        final boolean vpnActiveOnly;
        final boolean vpnLocationEnabled;
        final boolean vpnConfigured;
        final boolean refinedHome;
        final boolean wifiIconOnly;
        final boolean festive;
        final int wifiIconRes;
        final int ethernetIconRes;
        final int lockIconRes;
        final String wifiLabel;
        final String ethernetLabel;
        final String offlineLabel;
        final String vpnLabel;
        final String vpnOffLabel;

        Config(boolean networkPillEnabled, boolean vpnActiveOnly, boolean vpnLocationEnabled,
               boolean vpnConfigured, boolean refinedHome, boolean wifiIconOnly, boolean festive,
               int wifiIconRes, int ethernetIconRes, int lockIconRes,
               String wifiLabel, String ethernetLabel, String offlineLabel,
               String vpnLabel, String vpnOffLabel) {
            this.networkPillEnabled = networkPillEnabled;
            this.vpnActiveOnly = vpnActiveOnly;
            this.vpnLocationEnabled = vpnLocationEnabled;
            this.vpnConfigured = vpnConfigured;
            this.refinedHome = refinedHome;
            this.wifiIconOnly = wifiIconOnly;
            this.festive = festive;
            this.wifiIconRes = wifiIconRes;
            this.ethernetIconRes = ethernetIconRes;
            this.lockIconRes = lockIconRes;
            this.wifiLabel = nonNull(wifiLabel);
            this.ethernetLabel = nonNull(ethernetLabel);
            this.offlineLabel = nonNull(offlineLabel);
            this.vpnLabel = nonNull(vpnLabel);
            this.vpnOffLabel = nonNull(vpnOffLabel);
        }
    }

    /** Computed UI state for the network pill. */
    static final class State {
        final boolean visible;
        final boolean online;
        final boolean vpn;
        final boolean vpnDown;
        final boolean needsBadge;
        final boolean iconOnly;
        final int iconRes;
        final boolean ethernetIcon;
        final String baseText;
        final String badgeText;
        final String text;
        final String displayText;
        final String contentDescription;
        final int flame;
        final boolean steady;

        State(boolean visible, boolean online, boolean vpn, boolean vpnDown,
              boolean needsBadge, boolean iconOnly, int iconRes, boolean ethernetIcon,
              String baseText, String badgeText, String text, String displayText,
              String contentDescription, int flame, boolean steady) {
            this.visible = visible;
            this.online = online;
            this.vpn = vpn;
            this.vpnDown = vpnDown;
            this.needsBadge = needsBadge;
            this.iconOnly = iconOnly;
            this.iconRes = iconRes;
            this.ethernetIcon = ethernetIcon;
            this.baseText = baseText;
            this.badgeText = badgeText;
            this.text = text;
            this.displayText = displayText;
            this.contentDescription = contentDescription;
            this.flame = flame;
            this.steady = steady;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof State)) return false;
            State other = (State) o;
            return visible == other.visible
                    && online == other.online
                    && vpn == other.vpn
                    && vpnDown == other.vpnDown
                    && needsBadge == other.needsBadge
                    && iconOnly == other.iconOnly
                    && iconRes == other.iconRes
                    && ethernetIcon == other.ethernetIcon
                    && flame == other.flame
                    && steady == other.steady
                    && Objects.equals(baseText, other.baseText)
                    && Objects.equals(badgeText, other.badgeText)
                    && Objects.equals(text, other.text)
                    && Objects.equals(displayText, other.displayText)
                    && Objects.equals(contentDescription, other.contentDescription);
        }

        @Override
        public int hashCode() {
            return Objects.hash(visible, online, vpn, vpnDown, needsBadge, iconOnly, iconRes,
                    ethernetIcon, baseText, badgeText, text, displayText, contentDescription, flame, steady);
        }
    }

    /** Property-level diff between two computed pill states. */
    static final class Diff {
        final boolean visibilityChanged;
        final boolean iconChanged;
        final boolean tintChanged;
        final boolean textChanged;
        final boolean contentDescriptionChanged;
        final boolean flameChanged;

        Diff(boolean visibilityChanged, boolean iconChanged, boolean tintChanged,
             boolean textChanged, boolean contentDescriptionChanged, boolean flameChanged) {
            this.visibilityChanged = visibilityChanged;
            this.iconChanged = iconChanged;
            this.tintChanged = tintChanged;
            this.textChanged = textChanged;
            this.contentDescriptionChanged = contentDescriptionChanged;
            this.flameChanged = flameChanged;
        }

        boolean hasAnyChange() {
            return visibilityChanged || iconChanged || tintChanged
                    || textChanged || contentDescriptionChanged || flameChanged;
        }
    }

    /**
     * Single-flight coalescing refresher that runs snapshots on a background executor,
     * posts non-stale results to the UI executor, and caches the last snapshot for
     * zero-IPC layout refits and VPN country updates.
     */
    static final class Refresher {
        private final Object lock = new Object();
        private final Executor background;
        private final Executor main;
        private final Supplier<Snapshot> query;
        private final Consumer<Snapshot> render;
        private boolean running;
        private boolean pending;
        private boolean closed;
        private long generation;
        private volatile Snapshot lastSnapshot;

        Refresher(Executor background, Executor main,
                  Supplier<Snapshot> query, Consumer<Snapshot> render) {
            this.background = background;
            this.main = main;
            this.query = query;
            this.render = render;
        }

        void requestRefresh() {
            synchronized (lock) {
                if (closed) return;
                generation++;
                if (running) {
                    pending = true;
                    return;
                }
                running = true;
                pending = false;
            }
            try {
                background.execute(this::runLoop);
            } catch (RejectedExecutionException ignored) {
                synchronized (lock) {
                    running = false;
                    pending = false;
                }
            }
        }

        private Snapshot querySafely() {
            try {
                return query.get();
            } catch (RuntimeException unavailable) {
                // Keep the last rendered state and let the loop process pending refreshes.
                return null;
            }
        }

        private void runLoop() {
            while (true) {
                final long runGen;
                synchronized (lock) {
                    if (closed) {
                        running = false;
                        pending = false;
                        return;
                    }
                    runGen = generation;
                    pending = false;
                }
                Snapshot snapshot = querySafely();
                boolean shouldPost;
                synchronized (lock) {
                    if (closed) {
                        running = false;
                        pending = false;
                        return;
                    }
                    shouldPost = !pending && runGen == generation;
                }
                if (shouldPost && snapshot != null) {
                    main.execute(() -> {
                        synchronized (lock) {
                            if (closed || runGen != generation) return;
                            lastSnapshot = snapshot;
                        }
                        render.accept(snapshot);
                    });
                }
                synchronized (lock) {
                    if (closed || !pending) {
                        running = false;
                        return;
                    }
                }
            }
        }

        void renderFromCache() {
            Snapshot cached;
            synchronized (lock) {
                if (closed) return;
                cached = lastSnapshot;
            }
            if (cached != null) render.accept(cached);
        }

        Snapshot lastSnapshot() {
            return lastSnapshot;
        }

        void close() {
            synchronized (lock) {
                closed = true;
                pending = false;
            }
        }
    }

    /** Strips quotes/whitespace and discards Android's placeholder SSIDs. */
    static String cleanSsid(String raw) {
        if (raw == null) return "";
        String cleaned = raw.replace("\"", "").trim();
        if (cleaned.isEmpty() || cleaned.contains("unknown") || cleaned.equals("0x")) return "";
        return cleaned;
    }

    static State compute(Snapshot snapshot, String vpnCountry, Config config) {
        boolean online = snapshot.online;
        boolean vpn = online && snapshot.vpn;
        int iconRes = config.wifiIconRes;
        String baseText = config.wifiLabel;

        if (!online) {
            baseText = config.offlineLabel;
        } else if (snapshot.ethernet) {
            baseText = config.ethernetLabel;
            iconRes = config.ethernetIconRes;
        } else if (snapshot.wifi && !snapshot.ssid.isEmpty()) {
            baseText = snapshot.ssid;
        }
        if (config.vpnActiveOnly && vpn) {
            iconRes = config.lockIconRes;
        }

        String country = vpn && config.vpnLocationEnabled && vpnCountry != null ? vpnCountry : "";
        String vpnFullLabel = config.vpnLabel + (country.isEmpty() ? "" : " \u00b7 " + country);
        boolean visible = VpnCountry.visible(config.networkPillEnabled, config.vpnActiveOnly, vpn);
        boolean vpnDown = !config.vpnActiveOnly && !vpn && online && config.vpnConfigured;
        boolean needsBadge = !config.refinedHome && (vpn || vpnDown);
        boolean iconOnly = config.wifiIconOnly && !(vpn && config.vpnLocationEnabled);

        String badgeText = needsBadge ? (vpn ? vpnFullLabel : config.vpnOffLabel) : "";
        String text;
        if (config.refinedHome) {
            if (!online) text = config.offlineLabel;
            else if (vpn) text = vpnFullLabel;
            else if (vpnDown) text = config.vpnOffLabel;
            else text = config.wifiLabel;
        } else if (needsBadge) {
            text = baseText + " " + badgeText;
        } else {
            text = baseText;
        }

        String displayText = iconOnly ? null : text;
        String contentDescription = iconOnly ? text : null;
        int flame = online && snapshot.flame == 0 ? 3 : snapshot.flame;

        return new State(
                visible, online, vpn, vpnDown, needsBadge, iconOnly,
                iconRes, iconRes == config.ethernetIconRes,
                baseText, badgeText, text, displayText, contentDescription,
                flame, snapshot.steady);
    }

    static Diff diff(State previous, State next) {
        if (previous == null) {
            return new Diff(true, true, true, true, next.contentDescription != null, true);
        }
        boolean visibilityChanged = previous.visible != next.visible;
        boolean iconChanged = previous.iconRes != next.iconRes;
        boolean tintChanged = previous.online != next.online;
        boolean textChanged = previous.needsBadge != next.needsBadge
                || previous.iconOnly != next.iconOnly
                || previous.vpn != next.vpn
                || previous.vpnDown != next.vpnDown
                || !Objects.equals(previous.baseText, next.baseText)
                || !Objects.equals(previous.badgeText, next.badgeText)
                || !Objects.equals(previous.displayText, next.displayText);
        boolean contentDescriptionChanged = !Objects.equals(previous.contentDescription, next.contentDescription);
        boolean flameChanged = previous.flame != next.flame || previous.steady != next.steady;
        return new Diff(visibilityChanged, iconChanged, tintChanged,
                textChanged, contentDescriptionChanged, flameChanged);
    }

    private static String nonNull(String value) {
        return value == null ? "" : value;
    }

    private NetworkPillModel() { }
}
