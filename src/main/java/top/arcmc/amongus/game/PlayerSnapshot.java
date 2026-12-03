package top.arcmc.amongus.game;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import top.arcmc.amongus.scheduler.SchedulerAdapter;
import top.arcmc.amongus.storage.MatchRepository;

import java.util.ArrayList;
import java.util.List;

/**
 * 进入对局前的玩家状态快照。
 *
 * 对局开始时清空背包、切冒险、清药水、满血；结束后恢复。
 * 这样玩家的原有物品不会在对局中丢失或被使用。
 */
public final class PlayerSnapshot {

    private final Location location;
    private final GameMode gameMode;
    private final boolean allowFlight;
    private final boolean flying;
    private final float walkSpeed;
    private final float flySpeed;
    private final boolean invulnerable;
    private final boolean gravity;
    private final boolean canPickupItems;
    private final double health;
    private final int food;
    private final float saturation;
    private final ItemStack[] inventory;
    private final ItemStack[] armor;
    private final ItemStack offHand;
    // 打开箱子时拿在鼠标光标上的物品，不属于背包内容，必须单独保存。
    private final ItemStack cursor;
    private final List<PotionEffect> effects;
    private final AttributeState moveSpeed;
    private final AttributeState jumpStrength;

    private PlayerSnapshot(Player player) {
        this.location = player.getLocation().clone();
        this.gameMode = player.getGameMode();
        this.allowFlight = player.getAllowFlight();
        this.flying = player.isFlying();
        this.walkSpeed = player.getWalkSpeed();
        this.flySpeed = player.getFlySpeed();
        this.invulnerable = player.isInvulnerable();
        this.gravity = player.hasGravity();
        this.canPickupItems = player.getCanPickupItems();
        this.health = player.getHealth();
        this.food = player.getFoodLevel();
        this.saturation = player.getSaturation();
        this.inventory = clone(player.getInventory().getContents());
        this.armor = clone(player.getInventory().getArmorContents());
        ItemStack hand = player.getInventory().getItemInOffHand();
        this.offHand = hand == null ? null : hand.clone();
        ItemStack onCursor = player.getItemOnCursor();
        this.cursor = onCursor == null || onCursor.getType().isAir() ? null : onCursor.clone();
        this.effects = new ArrayList<>(player.getActivePotionEffects());
        this.moveSpeed = AttributeState.capture(player, Attribute.MOVEMENT_SPEED);
        this.jumpStrength = AttributeState.capture(player, Attribute.JUMP_STRENGTH);
    }

    public static PlayerSnapshot capture(Player player) {
        return new PlayerSnapshot(player);
    }

    /**
     * 序列化为可写入 SQLite 的背包/基础状态数据。
     * 必须在玩家实体线程调用（ItemStack 序列化需要服务端注册表）。
     */
    public PersistentInventory persistentInventory() {
        return new PersistentInventory(
                safeItems(inventory),
                safeItems(armor),
                safeItems(offHand == null ? new ItemStack[0] : new ItemStack[]{offHand}),
                safeItems(cursor == null ? new ItemStack[0] : new ItemStack[]{cursor}),
                gameMode.name(),
                location.getWorld() == null ? null : location.getWorld().getName(),
                location.getX(), location.getY(), location.getZ(),
                location.getYaw(), location.getPitch(),
                allowFlight, flying, health, food, saturation,
                walkSpeed, flySpeed, gravity, invulnerable);
    }

    private static byte[] safeItems(ItemStack[] source) {
        ItemStack[] items = source == null ? new ItemStack[0] : new ItemStack[source.length];
        if (source != null) {
            for (int i = 0; i < source.length; i++) {
                items[i] = source[i] == null ? new ItemStack(Material.AIR) : source[i];
            }
        }
        return ItemStack.serializeItemsAsBytes(items);
    }

    /**
     * 从数据库快照恢复背包、游戏模式、位置、血量/饥饿和基础状态。
     */
    public static void restorePersistent(Player player, MatchRepository.InventorySnapshot data,
                                         SchedulerAdapter scheduler, boolean restoreInventory) {
        if (restoreInventory) {
            // 先解析和检查所有物品，再开始覆盖；损坏的快照必须保留待恢复状态。
            ItemStack[] inventory = ItemStack.deserializeItemsFromBytes(data.inventory());
            ItemStack[] armor = data.armor() == null ? null : ItemStack.deserializeItemsFromBytes(data.armor());
            ItemStack[] offhand = data.offhand() == null ? null : ItemStack.deserializeItemsFromBytes(data.offhand());
            ItemStack[] cursor = data.cursor() == null ? null : ItemStack.deserializeItemsFromBytes(data.cursor());
            var current = player.getInventory();
            if (inventory.length < current.getStorageContents().length || inventory.length > current.getContents().length
                    || (armor != null && armor.length != current.getArmorContents().length)
                    || (offhand != null && offhand.length > 1) || (cursor != null && cursor.length > 1)) {
                throw new IllegalArgumentException("背包快照的槽位数量无效");
            }
            current.setContents(inventory);
            if (armor != null) {
                current.setArmorContents(armor);
            }
            if (offhand != null) {
                current.setItemInOffHand(offhand.length == 0 ? null : offhand[0]);
            }
            if (cursor != null) {
                restoreCursorItem(player, cursor.length == 0 ? null : cursor[0]);
            }
        }

        if (data.gameMode() != null) {
            try {
                player.setGameMode(GameMode.valueOf(data.gameMode()));
            } catch (IllegalArgumentException ignored) {
            }
        }
        player.setAllowFlight(data.allowFlight());
        if (data.flying() && data.allowFlight()) {
            player.setFlying(true);
        }
        player.setGravity(data.gravity());
        player.setInvulnerable(data.invulnerable());
        try {
            player.setWalkSpeed(data.walkSpeed());
            player.setFlySpeed(data.flySpeed());
        } catch (IllegalArgumentException ignored) {
        }
        // 数据库快照不保存属性修饰符；把移动属性恢复为与 walkSpeed 匹配，
        // 避免残留房间速度导致 FOV 超广角。
        AttributeInstance movement = player.getAttribute(Attribute.MOVEMENT_SPEED);
        if (movement != null) {
            for (AttributeModifier modifier : new ArrayList<>(movement.getModifiers())) {
                movement.removeModifier(modifier);
            }
            movement.setBaseValue(Math.max(0.0D, data.walkSpeed() / 2.0D));
        }
        AttributeInstance jump = player.getAttribute(Attribute.JUMP_STRENGTH);
        if (jump != null) {
            for (AttributeModifier modifier : new ArrayList<>(jump.getModifiers())) {
                jump.removeModifier(modifier);
            }
            jump.setBaseValue(0.42D);
        }
        AttributeInstance maxHealth = player.getAttribute(Attribute.MAX_HEALTH);
        double max = maxHealth == null ? 20.0D : maxHealth.getValue();
        player.setHealth(Math.max(1.0D, Math.min(data.health(), max)));
        player.setFoodLevel(data.food());
        player.setSaturation(data.saturation());
        player.setFallDistance(0.0F);

        if (data.world() != null) {
            org.bukkit.World world = Bukkit.getWorld(data.world());
            if (world != null) {
                Location location = new Location(world, data.x(), data.y(), data.z(),
                        data.yaw(), data.pitch());
                scheduler.teleportAsync(player, location, ignored -> {
                });
            }
        }
    }

    public record PersistentInventory(byte[] inventory,
                                      byte[] armor,
                                      byte[] offhand,
                                      byte[] cursor,
                                      String gameMode,
                                      String world,
                                      double x, double y, double z,
                                      float yaw, float pitch,
                                      boolean allowFlight,
                                      boolean flying,
                                      double health,
                                      int food,
                                      float saturation,
                                      float walkSpeed,
                                      float flySpeed,
                                      boolean gravity,
                                      boolean invulnerable) {
    }

    public Location location() {
        return location.clone();
    }

    /**
     * 进入对局状态：清空背包、冒险模式、满血、清药水。
     * 必须在玩家实体调度器上调用。
     */
    public void prepareForGame(Player player) {
        // 光标物品可能是从箱子拿起、还没放进背包的物品；快照已保存，先关闭 GUI 并清理光标。
        player.closeInventory();
        player.setItemOnCursor(null);
        player.getInventory().clear();
        player.getInventory().setArmorContents(new ItemStack[4]);
        player.getInventory().setItemInOffHand(null);
        player.setGameMode(GameMode.ADVENTURE);
        player.setAllowFlight(false);
        player.setFlying(false);
        player.setGliding(false);
        player.setFallDistance(0.0F);
        player.setFireTicks(0);
        player.setInvulnerable(true);
        player.setGravity(true);
        player.setCanPickupItems(true);
        clearEffects(player);

        AttributeInstance maxHealth = player.getAttribute(Attribute.MAX_HEALTH);
        double max = maxHealth == null ? 20.0D : maxHealth.getValue();
        player.setHealth(max);
        player.setFoodLevel(20);
        player.setSaturation(20.0F);
    }

    /**
     * 恢复进入对局前的状态，并传送到原位置。
     */
    public void restore(Player player, SchedulerAdapter scheduler) {
        restore(player, scheduler, () -> {});
    }

    public void restore(Player player, SchedulerAdapter scheduler, Runnable afterReturn) {
        restoreInventory(player);

        player.setGameMode(gameMode);
        player.setAllowFlight(allowFlight);
        try {
            player.setWalkSpeed(walkSpeed);
            player.setFlySpeed(flySpeed);
        } catch (RuntimeException ignored) {
            // 外部插件可能改过速度，忽略非法值
        }
        if (flying && allowFlight) {
            player.setFlying(true);
        }
        player.setInvulnerable(invulnerable);
        player.setGravity(gravity);
        player.setCanPickupItems(canPickupItems);
        player.setGliding(false);
        player.setFallDistance(0.0F);
        player.setFireTicks(0);

        AttributeState.restore(player, Attribute.MOVEMENT_SPEED, moveSpeed);
        AttributeState.restore(player, Attribute.JUMP_STRENGTH, jumpStrength);

        clearEffects(player);
        for (PotionEffect effect : effects) {
            player.addPotionEffect(effect);
        }

        AttributeInstance maxHealth = player.getAttribute(Attribute.MAX_HEALTH);
        double max = maxHealth == null ? 20.0D : maxHealth.getValue();
        player.setHealth(Math.max(1.0D, Math.min(health, max)));
        player.setFoodLevel(food);
        player.setSaturation(saturation);

        if (location.getWorld() != null) {
            scheduler.teleportAsync(player, location, ignored -> afterReturn.run());
        } else {
            afterReturn.run();
        }
    }

    void restoreInventory(Player player) {
        player.getInventory().clear();
        player.getInventory().setContents(clone(inventory));
        player.getInventory().setArmorContents(clone(armor));
        player.getInventory().setItemInOffHand(offHand == null ? null : offHand.clone());
        restoreCursorItem(player, cursor);
    }

    /**
     * 光标物品不属于背包槽位，直接放回背包；背包满时掉落在玩家脚下，避免消失。
     */
    private static void restoreCursorItem(Player player, ItemStack item) {
        player.setItemOnCursor(null);
        if (item == null || item.getType().isAir()) {
            return;
        }
        java.util.Map<Integer, ItemStack> leftovers = player.getInventory().addItem(item.clone());
        if (!leftovers.isEmpty() && player.getWorld() != null) {
            for (ItemStack leftover : leftovers.values()) {
                player.getWorld().dropItemNaturally(player.getLocation(), leftover);
            }
        }
    }

    private static void clearEffects(Player player) {
        for (PotionEffect effect : new ArrayList<>(player.getActivePotionEffects())) {
            player.removePotionEffect(effect.getType());
        }
    }

    private static ItemStack[] clone(ItemStack[] source) {
        if (source == null) {
            return new ItemStack[0];
        }
        ItemStack[] result = new ItemStack[source.length];
        for (int i = 0; i < source.length; i++) {
            result[i] = source[i] == null ? null : source[i].clone();
        }
        return result;
    }

    /**
     * 属性基础值 + 修饰符快照。
     */
    public static final class AttributeState {

        private final double base;
        private final List<AttributeModifier> modifiers;

        private AttributeState(double base, List<AttributeModifier> modifiers) {
            this.base = base;
            this.modifiers = List.copyOf(modifiers);
        }

        public static AttributeState capture(Player player, Attribute attribute) {
            AttributeInstance instance = player.getAttribute(attribute);
            if (instance == null) {
                return null;
            }
            return new AttributeState(instance.getBaseValue(), new ArrayList<>(instance.getModifiers()));
        }

        public static void restore(Player player, Attribute attribute, AttributeState state) {
            AttributeInstance instance = player.getAttribute(attribute);
            if (instance == null) {
                return;
            }
            for (AttributeModifier modifier : new ArrayList<>(instance.getModifiers())) {
                instance.removeModifier(modifier);
            }
            if (state == null) {
                return;
            }
            instance.setBaseValue(state.base);
            for (AttributeModifier modifier : state.modifiers) {
                instance.addModifier(modifier);
            }
        }
    }
}
