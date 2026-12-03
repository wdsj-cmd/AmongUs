package top.arcmc.amongus.storage;

import org.bukkit.Bukkit;
import org.bukkit.inventory.ItemStack;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Updates the 26.3 native player save while the caller excludes logins and online saves. */
public final class OfflineInventoryStore {
    public static final String MATCH_KEY = "inventory-recovery-match";
    public static final String CURSOR_KEY = "inventory-recovery-cursor";
    private static final String CURSOR = "amongus:" + CURSOR_KEY;
    public static final int MAX_CURSOR_ITEMS = 4096;
    public static final int MAX_CURSOR_BYTES = 16 << 20;
    private static final int FRAME_HEADER_BYTES = 1 + Integer.BYTES;
    private static final String[] ARMOR = {"feet", "legs", "chest", "head"};
    private final Path directory;

    public OfflineInventoryStore(Path directory) {
        this.directory = Objects.requireNonNull(directory);
    }

    private OfflineInventoryStore() {
        directory = null;
    }

    public static OfflineInventoryStore forServer() {
        return new OfflineInventoryStore();
    }

    private Path file(UUID player) throws ReflectiveOperationException {
        Path dir = directory;
        if (dir == null) {
            Object craft = Bukkit.getServer();
            Object server = craft.getClass().getMethod("getServer").invoke(craft);
            Object players = server.getClass().getMethod("getPlayerList").invoke(server);
            Object storage = players.getClass().getField("playerIo").get(players);
            dir = ((File) storage.getClass().getMethod("getPlayerDir").invoke(storage)).toPath();
        }
        return dir.resolve(player + ".dat");
    }

    public boolean hasReceipt(UUID uuid, long matchId) throws IOException {
        return hasReceipt(uuid, matchId, MATCH_KEY);
    }

    public boolean hasReceipt(UUID uuid, long matchId, String receiptKey) throws IOException {
        try {
            Path path = file(uuid);
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return false;
            Nbt nbt = new Nbt();
            Object root = nbt.read(path);
            Object pdc = nbt.compound(root, "BukkitValues");
            return nbt.receipt(pdc, "amongus:" + receiptKey) == matchId && matchId > 0;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            throw new IOException("Cannot verify player inventory receipt", e);
        }
    }

    public boolean restore(MatchRepository.InventorySnapshot snapshot) throws IOException {
        return restore(snapshot, MATCH_KEY);
    }

    public boolean restore(MatchRepository.InventorySnapshot snapshot, String receiptKey) throws IOException {
        if (snapshot.matchId() <= 0) throw new IOException("Invalid recovery match");
        String receipt = "amongus:" + receiptKey;
        try {
            Path path = file(snapshot.uuid());
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return false;
            Nbt nbt = new Nbt();
            Object root = nbt.read(path);
            Object pdc = nbt.compound(root, "BukkitValues");
            long prior = nbt.receipt(pdc, receipt);
            if (prior == snapshot.matchId()) return true;
            if (prior > snapshot.matchId()) return false;

            int version = Bukkit.getUnsafe().getDataVersion();
            int savedVersion = nbt.version(root);
            if (savedVersion <= 0 || savedVersion > version) return false;
            if (savedVersion != version) {
                root = nbt.upgradePlayer(root, savedVersion, version);
                pdc = nbt.compound(root, "BukkitValues");
            }
            Object[] contents = nbt.items(snapshot.inventory(), 36, 43, version);
            if (contents.length != 36 && contents.length != 41 && contents.length != 43)
                throw new IOException("Unsupported inventory size");
            Object[] armor = snapshot.armor() == null && contents.length >= 41
                    ? Arrays.copyOfRange(contents, 36, 40)
                    : nbt.items(snapshot.armor(), 4, 4, version);
            Object[] offhand = snapshot.offhand() == null && contents.length >= 41
                    ? new Object[]{contents[40]} : nbt.items(snapshot.offhand(), 0, 1, version);
            Object[] cursor = snapshot.cursor() == null ? new Object[0] : nbt.items(snapshot.cursor(), 0, 1, version);

            byte[] nextCursor = cursor.length == 1 && cursor[0] != null ? snapshot.cursor() : null;
            byte[] queuedCursor = nbt.mergeCursor(pdc, nextCursor, version);

            Object oldInventory = nbt.get.invoke(root, "Inventory");
            if (oldInventory != null && !nbt.list.isInstance(oldInventory))
                throw new IOException("Invalid saved Inventory");
            Object equipment = nbt.compound(root, "equipment");
            @SuppressWarnings("unchecked")
            List<Object> inventory = (List<Object>) nbt.list.getConstructor().newInstance();
            for (int slot = 0; slot < 36; slot++) {
                if (contents[slot] == null) continue;
                nbt.putByte.invoke(contents[slot], "Slot", (byte) slot);
                inventory.add(contents[slot]);
            }
            for (int slot = 0; slot < ARMOR.length; slot++)
                nbt.replace(equipment, ARMOR[slot], armor[slot]);
            nbt.replace(equipment, "offhand", offhand.length == 0 ? null : offhand[0]);
            if (contents.length == 43) {
                nbt.replace(equipment, "body", contents[41]);
                nbt.replace(equipment, "saddle", contents[42]);
            }
            nbt.put.invoke(root, "Inventory", inventory);
            nbt.put.invoke(root, "equipment", equipment);
            nbt.putLong.invoke(pdc, receipt, snapshot.matchId());
            if (queuedCursor != null)
                nbt.putBytes.invoke(pdc, CURSOR, queuedCursor);
            nbt.put.invoke(root, "BukkitValues", pdc);

            Path temp = Files.createTempFile(path.getParent(), ".amongus-inventory-", ".tmp");
            try {
                nbt.write.invoke(null, root, temp);
                try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                    channel.force(true);
                }
                Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            throw new IOException("Cannot restore offline player inventory", e);
        }
    }

    /** Resolve lazily against the running server's Mojang-mapped NBT implementation. */
    private static final class Nbt {
        final Class<?> tag = type("Tag"), compound = type("CompoundTag"), list = type("ListTag");
        final Class<?> accounter = type("NbtAccounter"), io = type("NbtIo"), longTag = type("LongTag");
        final Method get = compound.getMethod("get", String.class);
        final Method put = compound.getMethod("put", String.class, tag);
        final Method remove = compound.getMethod("remove", String.class);
        final Method putByte = compound.getMethod("putByte", String.class, byte.class);
        final Method putBytes = compound.getMethod("putByteArray", String.class, byte[].class);
        final Method putLong = compound.getMethod("putLong", String.class, long.class);
        final Method getLong = compound.getMethod("getLongOr", String.class, long.class);
        final Method getInt = compound.getMethod("getIntOr", String.class, int.class);
        final Method limit = accounter.getMethod("create", long.class);
        final Method readFile = io.getMethod("readCompressed", Path.class, accounter);
        final Method readStream = io.getMethod("readCompressed", InputStream.class, accounter);
        final Method write = io.getMethod("writeCompressed", compound, Path.class);

        Nbt() throws ReflectiveOperationException {}

        private static Class<?> type(String name) throws ClassNotFoundException {
            return Class.forName("net.minecraft.nbt." + name);
        }

        Object read(Path file) throws ReflectiveOperationException {
            return readFile.invoke(null, file, limit.invoke(null, 128L << 20));
        }

        Object compound(Object parent, String name) throws ReflectiveOperationException, IOException {
            Object child = get.invoke(parent, name);
            if (child == null) return compound.getConstructor().newInstance();
            if (!compound.isInstance(child)) throw new IOException("Invalid saved " + name);
            return child;
        }

        long receipt(Object pdc, String key) throws ReflectiveOperationException, IOException {
            Object value = get.invoke(pdc, key);
            if (value == null) return 0;
            if (!longTag.isInstance(value)) throw new IOException("Invalid recovery receipt type");
            return (long) getLong.invoke(pdc, key, 0L);
        }

        /** The same converter and fallback DataFixTypes used by PlayerDataStorage.load on both server builds. */
        Object upgradePlayer(Object root, int from, int to) throws ReflectiveOperationException {
            Class<?> dataType = Class.forName("ca.spottedleaf.dataconverter.minecraft.datatypes.MCDataType");
            Class<?> types = Class.forName("ca.spottedleaf.dataconverter.minecraft.datatypes.MCTypeRegistry");
            Class<?> fixes = Class.forName("net.minecraft.util.datafix.DataFixTypes");
            Class<?> converter = Class.forName("ca.spottedleaf.dataconverter.minecraft.MCDataConverter");
            Method upgrade = converter.getMethod("convertTag", dataType, fixes, compound, int.class, int.class);
            Object result = upgrade.invoke(null, types.getField("PLAYER").get(null), fixes.getField("PLAYER").get(null),
                    root, from, to);
            compound.getMethod("putInt", String.class, int.class).invoke(result, "DataVersion", to);
            return result;
        }

        int version(Object node) throws ReflectiveOperationException {
            return (int) getInt.invoke(node, "DataVersion", -1);
        }

        void replace(Object parent, String key, Object item) throws ReflectiveOperationException {
            if (item == null) remove.invoke(parent, key);
            else put.invoke(parent, key, item);
        }

        /** A null result preserves the existing PDC bytes exactly. The new frame already passed item validation. */
        byte[] mergeCursor(Object pdc, byte[] next, int version) throws ReflectiveOperationException, IOException {
            if (next != null && next.length > MAX_CURSOR_BYTES) throw new IOException("Cursor frame too large");
            if (get.invoke(pdc, CURSOR) == null) return next;
            @SuppressWarnings("unchecked")
            Optional<byte[]> stored = (Optional<byte[]>) compound.getMethod("getByteArray", String.class).invoke(pdc, CURSOR);
            byte[] old = stored.orElseThrow(() -> new IOException("Invalid saved cursor type"));
            if (next == null) return null;
            long size = (long) old.length + next.length - FRAME_HEADER_BYTES;
            if (size > MAX_CURSOR_BYTES) throw new IOException("Cursor queue too large");
            Object[] previous = items(old, 1, MAX_CURSOR_ITEMS - 1, version);
            for (Object item : previous) {
                if (item == null) throw new IOException("Empty item in saved cursor queue");
            }
            // Keep the original length-prefixed compressed item bytes, including any older DataVersion.
            return ByteBuffer.allocate((int) size).put((byte) 1).putInt(previous.length + 1)
                    .put(old, FRAME_HEADER_BYTES, old.length - FRAME_HEADER_BYTES)
                    .put(next, FRAME_HEADER_BYTES, next.length - FRAME_HEADER_BYTES).array();
        }

        Object[] items(byte[] frame, int minimum, int maximum, int version)
                throws IOException, ReflectiveOperationException {
            if (frame == null) throw new IOException("Missing snapshot field");
            try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(frame))) {
                if (input.readUnsignedByte() != 1) throw new IOException("Unknown item frame version");
                int count = input.readInt();
                if (count < minimum || count > maximum) throw new IOException("Invalid item frame count");
                Object[] items = new Object[count];
                for (int i = 0; i < count; i++) {
                    int length = input.readInt();
                    if (length < 0 || length > input.available()) throw new IOException("Invalid item length");
                    if (length == 0) continue;
                    byte[] payload = input.readNBytes(length);
                    Object node = readItem(payload);
                    int savedVersion = version(node);
                    if (savedVersion < 0 || savedVersion > version) throw new IOException("Unknown item data version");
                    // Bukkit performs registry-aware component validation and DataFixer upgrades.
                    ItemStack decoded = ItemStack.deserializeBytes(payload);
                    if (decoded == null || decoded.isEmpty()) throw new IOException("Invalid item in snapshot");
                    if (savedVersion != version) node = readItem(decoded.serializeAsBytes());
                    remove.invoke(node, "DataVersion");
                    items[i] = node;
                }
                if (input.available() != 0) throw new IOException("Trailing item frame bytes");
                return items;
            }
        }

        private Object readItem(byte[] bytes) throws ReflectiveOperationException {
            return readStream.invoke(null, new ByteArrayInputStream(bytes), limit.invoke(null, 16L << 20));
        }
    }
}
