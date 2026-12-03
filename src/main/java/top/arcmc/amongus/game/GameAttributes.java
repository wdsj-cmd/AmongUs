package top.arcmc.amongus.game;

import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Player;

import java.util.ArrayList;

/**
 * 对局属性设置。
 *
 * 奔跑速度用基础值覆盖，并移除原版/其他插件的修饰符，
 * 保证房间设置是有效速度；结束时由 PlayerSnapshot 恢复。
 */
public final class GameAttributes {

    private GameAttributes() {
    }

    public static void applyMoveSpeed(Player player, double speed) {
        AttributeInstance instance = player.getAttribute(Attribute.MOVEMENT_SPEED);
        if (instance == null) {
            return;
        }
        for (AttributeModifier modifier : new ArrayList<>(instance.getModifiers())) {
            instance.removeModifier(modifier);
        }
        instance.setBaseValue(speed);
        // 原版 FOV 使用 MOVEMENT_SPEED / abilities.walkingSpeed 计算。
        // Paper 的 Player#setWalkSpeed 会把参数除以 2 写入 abilities.walkingSpeed，
        // 因此要传 speed * 2，使内部 walkingSpeed 与 MOVEMENT_SPEED 相同，FOV 才能保持 1.0。
        // 只改 MOVEMENT_SPEED 会让高速度房间出现超广角。
        try {
            float bukkitWalkSpeed = (float) Math.max(0.0D, Math.min(1.0D, speed * 2.0D));
            player.setWalkSpeed(bukkitWalkSpeed);
        } catch (IllegalArgumentException ignored) {
            // 第三方插件写入非法 walkSpeed 时忽略
        }
    }
}
