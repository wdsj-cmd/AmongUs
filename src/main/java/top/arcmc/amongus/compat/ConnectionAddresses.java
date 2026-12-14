package top.arcmc.amongus.compat;

import com.destroystokyo.paper.event.player.PlayerConnectionCloseEvent;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;

import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.SocketAddress;

/** Keep login/close keys consistent on APIs with either IP-only or full socket events. */
public final class ConnectionAddresses {
    private static final Method RAW_SOCKET = find(AsyncPlayerPreLoginEvent.class, "getRawSocketAddress");
    private static final Method CLOSE_SOCKET = find(PlayerConnectionCloseEvent.class, "getSocketAddress");
    private static final boolean SOCKET_EVENTS = RAW_SOCKET != null && CLOSE_SOCKET != null;

    private ConnectionAddresses() {}

    public static boolean supportsSocketEvents() { return SOCKET_EVENTS; }

    public static SocketAddress preLogin(AsyncPlayerPreLoginEvent event) {
        if (SOCKET_EVENTS) {
            var connection = event.getConnection();
            return connection == null ? invoke(RAW_SOCKET, event) : connection.getClientAddress();
        }
        // Older close events expose only the forwarded client IP, without a port.
        return new InetSocketAddress(event.getAddress(), 0);
    }

    public static SocketAddress closed(PlayerConnectionCloseEvent event) {
        return SOCKET_EVENTS ? invoke(CLOSE_SOCKET, event) : new InetSocketAddress(event.getIpAddress(), 0);
    }

    private static Method find(Class<?> type, String name) {
        try { return type.getMethod(name); }
        catch (NoSuchMethodException missing) { return null; }
    }

    private static SocketAddress invoke(Method method, Object event) {
        try { return (SocketAddress)method.invoke(event); }
        catch (ReflectiveOperationException failure) { throw new IllegalStateException("Cannot read connection address", failure); }
    }
}
