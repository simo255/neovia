package com.gathin.tvhome;

import org.junit.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/** State computation, diffing, and single-flight caching for the Home network pill. */
public class NetworkPillModelTest {
    @Test public void recoversAfterFailedQuery() {
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger renders = new AtomicInteger();
        NetworkPillModel.Refresher refresher = new NetworkPillModel.Refresher(
                Runnable::run, Runnable::run, () -> {
                    if (calls.incrementAndGet() == 1) throw new SecurityException();
                    return new NetworkPillModel.Snapshot(true, false, true, false, "Net", 3, false);
                }, snapshot -> renders.incrementAndGet());
        refresher.requestRefresh();
        refresher.requestRefresh();
        assertEquals(1, renders.get());
    }

    private static final int ICON_WIFI = 1;
    private static final int ICON_ETHERNET = 2;
    private static final int ICON_LOCK = 3;

    private static NetworkPillModel.Config config(
            boolean networkPillEnabled, boolean vpnActiveOnly, boolean vpnLocationEnabled,
            boolean vpnConfigured, boolean refinedHome, boolean wifiIconOnly, boolean festive) {
        return new NetworkPillModel.Config(
                networkPillEnabled, vpnActiveOnly, vpnLocationEnabled, vpnConfigured,
                refinedHome, wifiIconOnly, festive,
                ICON_WIFI, ICON_ETHERNET, ICON_LOCK,
                "Wi-Fi", "Ethernet", "Offline", "VPN", "VPN off");
    }

    @Test
    public void cleansQuotedAndPlaceholderSsids() {
        assertEquals("LivingRoom", NetworkPillModel.cleanSsid("\"LivingRoom\""));
        assertEquals("Guest 5G", NetworkPillModel.cleanSsid("  \"Guest 5G\"  "));
        assertEquals("", NetworkPillModel.cleanSsid("<unknown ssid>"));
        assertEquals("", NetworkPillModel.cleanSsid("0x"));
        assertEquals("", NetworkPillModel.cleanSsid(""));
        assertEquals("", NetworkPillModel.cleanSsid(null));
    }

    @Test
    public void computesWifiSsidAndFallback() {
        NetworkPillModel.Config cfg = config(true, false, false, false, false, false, false);

        NetworkPillModel.State withSsid = NetworkPillModel.compute(
                new NetworkPillModel.Snapshot(true, false, true, false, "HomeNet", 4, false), "", cfg);
        assertTrue(withSsid.visible);
        assertTrue(withSsid.online);
        assertFalse(withSsid.needsBadge);
        assertEquals(ICON_WIFI, withSsid.iconRes);
        assertEquals("HomeNet", withSsid.displayText);
        assertEquals(4, withSsid.flame);
        assertFalse(withSsid.steady);

        NetworkPillModel.State fallback = NetworkPillModel.compute(
                new NetworkPillModel.Snapshot(true, false, true, false, "", 2, false), "", cfg);
        assertEquals("Wi-Fi", fallback.displayText);
        assertEquals(ICON_WIFI, fallback.iconRes);
    }

    @Test
    public void computesEthernetAndOfflineStates() {
        NetworkPillModel.Config cfg = config(true, false, false, false, false, false, false);

        NetworkPillModel.State eth = NetworkPillModel.compute(
                new NetworkPillModel.Snapshot(true, true, true, false, "Ignored", 4, true), "", cfg);
        assertEquals(ICON_ETHERNET, eth.iconRes);
        assertTrue(eth.ethernetIcon);
        assertEquals("Ethernet", eth.displayText);
        assertEquals(4, eth.flame);
        assertTrue(eth.steady);

        NetworkPillModel.State offline = NetworkPillModel.compute(
                new NetworkPillModel.Snapshot(false, false, false, true, "", 0, false), "France", cfg);
        assertFalse(offline.online);
        assertFalse(offline.vpn);
        assertFalse(offline.needsBadge);
        assertEquals(ICON_WIFI, offline.iconRes);
        assertEquals("Offline", offline.displayText);
        assertEquals(0, offline.flame);

        // Online over cellular/USB (no Wi-Fi/Ethernet, flame 0) burns diya at level 3.
        NetworkPillModel.State cellular = NetworkPillModel.compute(
                new NetworkPillModel.Snapshot(true, false, false, false, "", 0, false), "", cfg);
        assertEquals(3, cellular.flame);
        assertEquals("Wi-Fi", cellular.displayText);
    }

    @Test
    public void computesVpnActiveCountryAndVpnDownStates() {
        NetworkPillModel.Config cfg = config(true, false, true, true, false, false, false);

        NetworkPillModel.State vpnWithCountry = NetworkPillModel.compute(
                new NetworkPillModel.Snapshot(true, false, true, true, "HomeNet", 3, false), "France", cfg);
        assertTrue(vpnWithCountry.visible);
        assertTrue(vpnWithCountry.vpn);
        assertFalse(vpnWithCountry.vpnDown);
        assertTrue(vpnWithCountry.needsBadge);
        assertEquals("HomeNet", vpnWithCountry.baseText);
        assertEquals("VPN \u00b7 France", vpnWithCountry.badgeText);

        NetworkPillModel.State vpnWithoutCountry = NetworkPillModel.compute(
                new NetworkPillModel.Snapshot(true, false, true, true, "HomeNet", 3, false), "", cfg);
        assertEquals("VPN", vpnWithoutCountry.badgeText);

        NetworkPillModel.State vpnDown = NetworkPillModel.compute(
                new NetworkPillModel.Snapshot(true, false, true, false, "HomeNet", 3, false), "France", cfg);
        assertFalse(vpnDown.vpn);
        assertTrue(vpnDown.vpnDown);
        assertTrue(vpnDown.needsBadge);
        assertEquals("VPN off", vpnDown.badgeText);
    }

    @Test
    public void computesVpnActiveOnlyVisibilityAndLockIcon() {
        NetworkPillModel.Config cfg = config(true, true, true, true, false, false, false);

        NetworkPillModel.State inactive = NetworkPillModel.compute(
                new NetworkPillModel.Snapshot(true, false, true, false, "HomeNet", 3, false), "", cfg);
        assertFalse(inactive.visible);
        assertFalse(inactive.vpnDown);
        assertEquals(ICON_WIFI, inactive.iconRes);

        NetworkPillModel.State active = NetworkPillModel.compute(
                new NetworkPillModel.Snapshot(true, false, true, true, "HomeNet", 3, false), "Japan", cfg);
        assertTrue(active.visible);
        assertEquals(ICON_LOCK, active.iconRes);
        assertEquals("VPN \u00b7 Japan", active.badgeText);

        NetworkPillModel.Config hiddenPill = config(false, true, true, true, false, false, false);
        assertFalse(NetworkPillModel.compute(
                new NetworkPillModel.Snapshot(true, false, true, true, "HomeNet", 3, false), "Japan", hiddenPill).visible);
    }

    @Test
    public void computesRefinedHomeSingleFinalText() {
        NetworkPillModel.Config cfg = config(true, false, true, true, true, false, false);

        NetworkPillModel.State offline = NetworkPillModel.compute(
                new NetworkPillModel.Snapshot(false, false, false, false, "", 0, false), "", cfg);
        assertFalse(offline.needsBadge);
        assertEquals("Offline", offline.displayText);

        NetworkPillModel.State vpn = NetworkPillModel.compute(
                new NetworkPillModel.Snapshot(true, false, true, true, "HomeNet", 4, false), "Germany", cfg);
        assertFalse(vpn.needsBadge);
        assertEquals("VPN \u00b7 Germany", vpn.displayText);

        NetworkPillModel.State vpnDown = NetworkPillModel.compute(
                new NetworkPillModel.Snapshot(true, false, true, false, "HomeNet", 4, false), "", cfg);
        assertFalse(vpnDown.needsBadge);
        assertEquals("VPN off", vpnDown.displayText);

        NetworkPillModel.Config noVpnCfg = config(true, false, false, false, true, false, false);
        NetworkPillModel.State plain = NetworkPillModel.compute(
                new NetworkPillModel.Snapshot(true, false, true, false, "HomeNet", 4, false), "", noVpnCfg);
        assertEquals("Wi-Fi", plain.displayText);
    }

    @Test
    public void computesWifiIconOnlyBehavior() {
        NetworkPillModel.Config cfg = config(true, false, true, false, false, true, false);

        NetworkPillModel.State plain = NetworkPillModel.compute(
                new NetworkPillModel.Snapshot(true, false, true, false, "HomeNet", 3, false), "", cfg);
        assertTrue(plain.iconOnly);
        assertNull(plain.displayText);
        assertEquals("HomeNet", plain.contentDescription);

        // When VPN + vpnLocationEnabled are both active, iconOnly is bypassed so the country badge is visible.
        NetworkPillModel.State vpnLoc = NetworkPillModel.compute(
                new NetworkPillModel.Snapshot(true, false, true, true, "HomeNet", 3, false), "Canada", cfg);
        assertFalse(vpnLoc.iconOnly);
        assertTrue(vpnLoc.needsBadge);
        assertEquals("VPN \u00b7 Canada", vpnLoc.badgeText);
        assertNull(vpnLoc.contentDescription);

        // Without vpnLocationEnabled, iconOnly stays active even with VPN on.
        NetworkPillModel.Config noLocCfg = config(true, false, false, false, false, true, false);
        NetworkPillModel.State vpnNoLoc = NetworkPillModel.compute(
                new NetworkPillModel.Snapshot(true, false, true, true, "HomeNet", 3, false), "Canada", noLocCfg);
        assertTrue(vpnNoLoc.iconOnly);
        assertNull(vpnNoLoc.displayText);
        assertEquals("HomeNet VPN", vpnNoLoc.contentDescription);
    }

    @Test
    public void unchangedStateProducesNoOpDiff() {
        NetworkPillModel.Config cfg = config(true, false, true, true, false, false, false);
        NetworkPillModel.Snapshot snap = new NetworkPillModel.Snapshot(true, false, true, true, "HomeNet", 3, false);

        NetworkPillModel.State first = NetworkPillModel.compute(snap, "France", cfg);
        NetworkPillModel.Diff initialDiff = NetworkPillModel.diff(null, first);
        assertTrue(initialDiff.hasAnyChange());
        assertTrue(initialDiff.visibilityChanged);
        assertTrue(initialDiff.iconChanged);
        assertTrue(initialDiff.textChanged);

        NetworkPillModel.State second = NetworkPillModel.compute(snap, "France", cfg);
        NetworkPillModel.Diff unchanged = NetworkPillModel.diff(first, second);
        assertFalse(unchanged.hasAnyChange());
        assertFalse(unchanged.visibilityChanged);
        assertFalse(unchanged.iconChanged);
        assertFalse(unchanged.tintChanged);
        assertFalse(unchanged.textChanged);
        assertFalse(unchanged.contentDescriptionChanged);
        assertFalse(unchanged.flameChanged);

        // Changing only the VPN country marks only textChanged.
        NetworkPillModel.State countryChanged = NetworkPillModel.compute(snap, "Spain", cfg);
        NetworkPillModel.Diff countryDiff = NetworkPillModel.diff(first, countryChanged);
        assertTrue(countryDiff.textChanged);
        assertFalse(countryDiff.iconChanged);
        assertFalse(countryDiff.visibilityChanged);
        assertFalse(countryDiff.tintChanged);
        assertFalse(countryDiff.flameChanged);
    }

    @Test
    public void coalescesRapidRefreshBurstsAndSkipsStaleSnapshots() {
        Queue<Runnable> bgQueue = new ArrayDeque<>();
        Queue<Runnable> mainQueue = new ArrayDeque<>();
        Executor bg = bgQueue::add;
        Executor main = mainQueue::add;

        AtomicInteger queryCount = new AtomicInteger();
        List<NetworkPillModel.Snapshot> rendered = new ArrayList<>();
        NetworkPillModel.Refresher[] holder = new NetworkPillModel.Refresher[1];

        holder[0] = new NetworkPillModel.Refresher(bg, main, () -> {
            int n = queryCount.incrementAndGet();
            if (n == 1) {
                // Burst of overlapping requests while query #1 is in flight.
                holder[0].requestRefresh();
                holder[0].requestRefresh();
                holder[0].requestRefresh();
            }
            return new NetworkPillModel.Snapshot(true, false, true, false, "Net-" + n, 3, false);
        }, rendered::add);

        holder[0].requestRefresh();
        // Only a single background task was queued.
        assertEquals(1, bgQueue.size());
        bgQueue.poll().run();

        // Query #1 + 1 coalesced trailing query #2 (not 4).
        assertEquals(2, queryCount.get());
        // Stale snapshot #1 was dropped; only snapshot #2 was posted to main.
        assertEquals(1, mainQueue.size());
        mainQueue.poll().run();

        assertEquals(1, rendered.size());
        assertEquals("Net-2", rendered.get(0).ssid);
        assertSame(rendered.get(0), holder[0].lastSnapshot());
    }

    @Test
    public void layoutRefitAndVpnStatusChangedReuseCachedSnapshotWithZeroQueries() {
        Executor immediate = Runnable::run;
        AtomicInteger queryCount = new AtomicInteger();
        List<NetworkPillModel.Snapshot> rendered = new ArrayList<>();
        NetworkPillModel.Snapshot snapshot = new NetworkPillModel.Snapshot(
                true, false, true, true, "HomeNet", 4, false);

        NetworkPillModel.Refresher refresher = new NetworkPillModel.Refresher(
                immediate, immediate,
                () -> {
                    queryCount.incrementAndGet();
                    return snapshot;
                },
                rendered::add);

        // Before first snapshot arrives, cached refit is a safe no-op with zero queries.
        refresher.renderFromCache();
        assertEquals(0, queryCount.get());
        assertEquals(0, rendered.size());

        // Initial network refresh runs exactly 1 query.
        refresher.requestRefresh();
        assertEquals(1, queryCount.get());
        assertEquals(1, rendered.size());

        // Simulated vpnStatusChanged and multiple layout-change refits reuse cached snapshot with 0 queries.
        refresher.renderFromCache();
        refresher.renderFromCache();
        refresher.renderFromCache();

        assertEquals(1, queryCount.get());
        assertEquals(4, rendered.size());
        assertSame(snapshot, rendered.get(3));
    }

    @Test
    public void closeStopsFurtherQueriesAndDropsInFlightResults() {
        Queue<Runnable> bgQueue = new ArrayDeque<>();
        Queue<Runnable> mainQueue = new ArrayDeque<>();
        AtomicInteger queryCount = new AtomicInteger();
        List<NetworkPillModel.Snapshot> rendered = new ArrayList<>();

        NetworkPillModel.Refresher refresher = new NetworkPillModel.Refresher(
                bgQueue::add, mainQueue::add,
                () -> {
                    queryCount.incrementAndGet();
                    return new NetworkPillModel.Snapshot(true, false, true, false, "Net", 3, false);
                },
                rendered::add);

        refresher.requestRefresh();
        assertEquals(1, bgQueue.size());
        bgQueue.poll().run();
        assertEquals(1, mainQueue.size());

        // Close before main delivers the result.
        refresher.close();
        mainQueue.poll().run();
        assertEquals(0, rendered.size());

        // Further refresh requests after close do nothing.
        refresher.requestRefresh();
        refresher.renderFromCache();
        assertEquals(0, bgQueue.size());
        assertEquals(1, queryCount.get());
        assertEquals(0, rendered.size());
    }
}
