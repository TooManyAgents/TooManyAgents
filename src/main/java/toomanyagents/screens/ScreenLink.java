package toomanyagents.screens;

import com.google.gson.JsonObject;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;
import toomanyagents.TooManyAgentsClientSettings;

/**
 * Another player's screen shared as a link, as this client has it: the host passes on the owner's address, and the page
 * loads here in a browser of this client's own, in an in-memory profile apart from the player's (Chromium.open). The
 * player may scroll and click their copy; where it goes stays here, and the reload key brings it back to the owner's
 * page. When the owner's page goes somewhere else, the copy follows. A copy loads nothing whose address is plainly this
 * machine or its network. A name that only resolves there isn't looked up: a copy is trusted as far as any page a
 * player opens in a browser, since screens are shared among players who trust each other. Client thread, except where
 * noted.
 */
final class ScreenLink {
    static final String PRIVATE = "Not loaded: a local or private address";

    /** The owner's address, "" for none, and why it doesn't load here, "" if it does. */
    static final class State {
        private String url = "", refused = "";
    }

    private ScreenLink() {}

    static boolean linked(ScreenView view) { return view.link != null && !view.link.url.isEmpty(); }

    /** The address another player's screen is shared by, or none, from the host. */
    static void receive(ScreenStream.Message message) {
        var view = ScreenViews.existing(message.screen());
        if (view == null || view.owned) return;
        String url = ScreenStream.link(message.data());
        var state = view.link == null ? view.link = new State() : view.link;
        if (url.equals(state.url)) return;
        state.url = url;
        state.refused = !url.isEmpty() && local(url) ? PRIVATE : "";
        view.url = url;
        if (url.isEmpty() || !state.refused.isEmpty()) view.closePage();
        // The copy follows the owner's page.
        else if (view.browser != null) view.showLink(url);
    }

    /**
     * Loads the page while the player may want it: once drawn within the live distance, as their own pages are, until
     * they go out of reach, where the host stops saying where it goes. Without the setting it shows only the address.
     */
    static void tick(ScreenView view, boolean shares, double distance, boolean drawn) {
        var state = view.link;
        if (state == null) return;
        if (!shares || distance > ScreenStream.REACH) {
            closed(view);
            return;
        }
        if (!loads(view)) {
            if (view.browser != null) view.closePage();
            return;
        }
        if (view.browser != null || !drawn || distance > ScreenViews.LIVE_DISTANCE) return;
        if (Chromium.phase() != Chromium.Phase.READY) Chromium.start();
        else if (Chromium.sharedBrowsers() < ScreenViews.MAX_BROWSERS) view.showLink(state.url);
    }

    /** The reload key: back to the owner's page. */
    static void reload(ScreenView view) {
        var state = view.link;
        if (state != null && view.browser != null) view.showLink(state.url);
    }

    /** What the page says instead of itself, or null. */
    static String status(ScreenView view) {
        var state = view.link;
        return state == null || state.refused.isEmpty() ? null : state.refused;
    }

    /** Whether the shared page would load here once there is a browser. */
    static boolean loads(ScreenView view) {
        return linked(view) && view.link.refused.isEmpty() && TooManyAgentsClientSettings.get().loadSharedPages();
    }

    /** The link is gone, or out of reach: so is its page. */
    static void closed(ScreenView view) {
        if (view.link == null) return;
        view.link = null;
        view.url = "";
        view.closePage();
    }

    /** Whether the player's own page can be shared as a link: a web address others could load, short enough to send. */
    static boolean linkable(String url) {
        return !ScreenStream.link(url.getBytes(java.nio.charset.StandardCharsets.UTF_8)).isEmpty() && !local(url);
    }

    /** Whether a browser showing a shared link may go to url: a blank page, or a web address that isn't local. Any thread. */
    static boolean mayBrowse(String url) {
        if (url.equals("about:blank")) return true;
        String host = host(url);
        return host != null && !plainlyLocal(host);
    }

    /** Whether a web address is on this machine or its network, by its name or number alone, or can't be read. Any thread. */
    static boolean local(String url) {
        String host = host(url);
        return host != null && plainlyLocal(host);
    }

    /**
     * The host of an http, https, ws or wss address, in lowercase without brackets, port or a final dot. Blank if it
     * can't be read, or the address carries a name and password; null for any other kind of address.
     */
    private static String host(String url) {
        int colon = url.indexOf("://");
        if (colon < 0 || !List.of("http", "https", "ws", "wss").contains(url.substring(0, colon).toLowerCase(Locale.ROOT))) return null;
        int end = colon + 3;
        while (end < url.length() && "/?#\\".indexOf(url.charAt(end)) < 0) end++;
        String host = url.substring(colon + 3, end).toLowerCase(Locale.ROOT);
        if (host.contains("@")) return "";
        if (host.startsWith("[")) host = host.contains("]") ? host.substring(1, host.indexOf(']')) : "";
        else if (host.contains(":")) host = host.substring(0, host.indexOf(':'));
        return host.endsWith(".") ? host.substring(0, host.length() - 1) : host;
    }

    /** A local name, or a number for a local or unreadable address, or no host at all. */
    private static boolean plainlyLocal(String host) {
        if (host.isEmpty() || host.equals("localhost") || host.endsWith(".localhost") || host.endsWith(".local")) return true;
        if (!host.contains(":") && !host.matches("[0-9.]+")) return false;
        var address = number(host);
        return address == null || local(address);
    }

    /** The address a host gives as a number, read without asking DNS; null for a name or a number that isn't one. */
    private static InetAddress number(String host) {
        try {
            if (host.contains(":")) return host.matches("[0-9a-f:.]+") ? InetAddress.getByName(host) : null;
            String[] parts = host.split("\\.", -1);
            if (parts.length != 4) return null;
            byte[] bytes = new byte[4];
            for (int i = 0; i < 4; i++) {
                if (!parts[i].matches("[0-9]{1,3}") || Integer.parseInt(parts[i]) > 255) return null;
                bytes[i] = (byte) Integer.parseInt(parts[i]);
            }
            return InetAddress.getByAddress(bytes);
        } catch (UnknownHostException invalid) {
            return null;
        }
    }

    /** Loopback, private, link-local, unique-local, shared (100.64/10), unspecified or multicast. */
    private static boolean local(InetAddress address) {
        if (address.isLoopbackAddress() || address.isSiteLocalAddress() || address.isLinkLocalAddress() || address.isAnyLocalAddress()
            || address.isMulticastAddress()) return true;
        byte[] b = address.getAddress();
        if (b.length == 4) return b[0] == 0 || (b[0] & 0xFF) == 100 && (b[1] & 0xC0) == 64;
        return (b[0] & 0xFE) == 0xFC;
    }

    static JsonObject json(ScreenView view) {
        var json = new JsonObject();
        var state = view.link;
        json.addProperty("url", state == null ? "" : state.url);
        if (state == null) return json;
        json.addProperty("refused", state.refused);
        json.addProperty("load", TooManyAgentsClientSettings.get().loadSharedPages());
        json.addProperty("page", view.browser == null ? "" : view.url);
        return json;
    }
}
