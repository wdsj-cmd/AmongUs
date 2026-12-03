package top.arcmc.amongus.sabotage;

import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.gui.GuiHolder;
import top.arcmc.amongus.gui.GuiType;
import top.arcmc.amongus.gui.ItemBuilder;
import top.arcmc.amongus.map.SabotageConfig.Door;
import top.arcmc.amongus.sabotage.SabotageState.DoorStatus;
import top.arcmc.amongus.sabotage.SabotageState.Facility;
import top.arcmc.amongus.sabotage.SabotageState.FacilityStatus;
import top.arcmc.amongus.sabotage.SabotageState.Incident;

import java.util.List;
import java.util.UUID;
import java.util.function.Function;

public final class SabotageMenu {
    static final int ACTION = 13;
    private static final int[] DIGITS = {31, 10, 11, 12, 19, 20, 21, 28, 29, 30};
    private static final int PASSWORD_INPUT = 14;
    static final int PASSWORD_CLEAR = 23;
    static final int FIRST_SWITCH = 11;
    static final int FIRST_DOOR = 9;
    static final int COMMUNICATIONS_SYNC = 31;
    private static final int FIRST_TUNING_COLUMN = 2;

    record TuningControl(int channel, int step) {}

    private final SabotageManager manager;
    final Player viewer;
    final UUID owner;
    final Facility facility;
    final long incidentId;
    final int station;
    final Inventory inventory;
    String typed = "";

    SabotageMenu(SabotageManager manager, Player player, Messages messages, Incident incident, int station) {
        this.manager = manager;
        this.viewer = player;
        this.owner = player.getUniqueId();
        this.facility = incident == null ? null : incident.facility();
        this.incidentId = incident == null ? 0 : incident.id();
        this.station = station;
        GuiHolder holder = new GuiHolder(GuiType.SABOTAGE, this);
        int size = switch (facility) {
            case null -> 54;
            case OXYGEN, COMMUNICATIONS -> 36;
            default -> 27;
        };
        inventory = holder.createInventory(size,
                messages.component("sabotage.gui." + (facility == null ? "menu" : facility.key())));
    }

    public void click(Player player, int slot) {
        if (owner.equals(player.getUniqueId()) && slot >= 0 && slot < inventory.getSize()) {
            manager.click(player, this, slot);
        }
    }

    public void close(Player player) {
        if (owner.equals(player.getUniqueId())) {
            manager.close(this);
        }
    }

    void drawActions(Messages messages, List<Facility> facilities, List<Door> doors, FacilityStatus facilityStatus,
                     Function<String, DoorStatus> statusOf) {
        for (Facility action : facilities) {
            Material material = switch (facilityStatus.availability()) {
                case READY -> icon(action);
                case BUSY -> Material.GRAY_DYE;
                case DOORS_CLOSED -> Material.BARRIER;
                case COOLDOWN -> Material.CLOCK;
            };
            var item = ItemBuilder.of(material).name(messages.component("sabotage.facility." + action.key()));
            if (!facilityStatus.ready()) {
                item.lore(List.of(messages.component(facilityStatus.availability().messageKey(),
                        "seconds", facilityStatus.seconds())));
            }
            GuiHolder.putButton(inventory, action.ordinal(), item.build());
        }
        for (int i = 0; i < doors.size(); i++) {
            Door door = doors.get(i);
            DoorStatus status = statusOf.apply(door.id());
            Material material = switch (status.availability()) {
                case READY -> Material.IRON_DOOR;
                case CLOSED -> Material.IRON_BLOCK;
                case COOLDOWN -> Material.CLOCK;
                case BLOCKED -> Material.BARRIER;
            };
            long seconds = status.availability() == SabotageState.DoorAvailability.READY
                    ? door.seconds() : status.seconds();
            GuiHolder.putButton(inventory, FIRST_DOOR + i, ItemBuilder.of(material)
                    .name(messages.component("sabotage.gui.door", "door", door.name()))
                    .lore(List.of(messages.component(status.availability().messageKey(), "seconds", seconds))).build());
        }
    }

    void drawRepair(Messages messages, Incident incident, String code, UUID holder, CommunicationTuning tuning) {
        switch (facility) {
            case LIGHTS -> {
                for (int index = 0; index < 5; index++) {
                    boolean enabled = (incident.lightsMask() & (1 << index)) != 0;
                    String key = enabled ? "sabotage.gui.light-enabled" : "sabotage.gui.light-disabled";
                    GuiHolder.putButton(inventory, FIRST_SWITCH + index, ItemBuilder.of(enabled ? Material.LIME_DYE : Material.GRAY_DYE)
                            .name(messages.component(key, "switch", index + 1)).build());
                }
            }
            case REACTOR -> {
                String key = holder == null ? "reactor-press" : owner.equals(holder) ? "reactor-wait" : "reactor-occupied";
                GuiHolder.putButton(inventory, ACTION, ItemBuilder.of(holder == null ? Material.STONE_BUTTON : Material.LIME_DYE)
                        .name(messages.component("sabotage.gui." + key)).build());
            }
            case OXYGEN -> {
                inventory.setItem(5, ItemBuilder.of(Material.PAPER)
                        .name(messages.component("sabotage.gui.oxygen-code", "code", code)).build());
                inventory.setItem(PASSWORD_INPUT, ItemBuilder.of(Material.NAME_TAG)
                        .name(messages.component("sabotage.gui.oxygen-input", "input",
                                typed.isEmpty() ? "____" : typed)).build());
                GuiHolder.putButton(inventory, PASSWORD_CLEAR, ItemBuilder.of(Material.BARRIER)
                        .name(messages.component("sabotage.gui.oxygen-clear")).build());
                for (int digit = 0; digit < DIGITS.length; digit++) {
                    GuiHolder.putButton(inventory, DIGITS[digit], ItemBuilder.of(Material.PAPER)
                            .name(net.kyori.adventure.text.Component.text(digit)).build());
                }
            }
            case COMMUNICATIONS -> drawCommunications(messages, tuning);
        }
    }

    private void drawCommunications(Messages messages, CommunicationTuning tuning) {
        for (int channel = 0; channel < CommunicationTuning.CHANNELS; channel++) {
            int column = FIRST_TUNING_COLUMN + channel * 2;
            int band = channel + 1;
            var signal = tuning.signal(channel);
            Material indicator = switch (signal) {
                case LOW -> Material.LIGHT_BLUE_STAINED_GLASS_PANE;
                case HIGH -> Material.ORANGE_STAINED_GLASS_PANE;
                case ALIGNED -> Material.LIME_STAINED_GLASS_PANE;
            };
            String hint = switch (signal) {
                case LOW -> "communications-low";
                case HIGH -> "communications-high";
                case ALIGNED -> "communications-aligned";
            };
            GuiHolder.putButton(inventory, column, ItemBuilder.of(Material.LIME_DYE)
                    .name(messages.component("sabotage.gui.communications-increase", "band", band)).build());
            inventory.setItem(9 + column, ItemBuilder.of(indicator)
                    .name(messages.component("sabotage.gui.communications-channel",
                            "band", band, "level", tuning.level(channel)))
                    .lore(List.of(messages.component("sabotage.gui." + hint))).build());
            GuiHolder.putButton(inventory, 18 + column, ItemBuilder.of(Material.RED_DYE)
                    .name(messages.component("sabotage.gui.communications-decrease", "band", band)).build());
        }
        boolean calibrated = tuning.calibrated();
        GuiHolder.putButton(inventory, COMMUNICATIONS_SYNC, ItemBuilder.of(calibrated ? Material.COMPARATOR : Material.GRAY_DYE)
                .name(messages.component(calibrated ? "sabotage.gui.communications-sync"
                        : "sabotage.gui.communications-incomplete")).build());
    }

    static TuningControl tuningControl(int slot) {
        int row = slot / 9;
        int offset = slot % 9 - FIRST_TUNING_COLUMN;
        if ((row != 0 && row != 2) || offset < 0 || offset % 2 != 0
                || offset / 2 >= CommunicationTuning.CHANNELS) {
            return null;
        }
        return new TuningControl(offset / 2, row == 0 ? 1 : -1);
    }

    static int digit(int slot) {
        for (int digit = 0; digit < DIGITS.length; digit++) {
            if (DIGITS[digit] == slot) {
                return digit;
            }
        }
        return -1;
    }

    static Material icon(Facility facility) {
        return switch (facility) {
            case LIGHTS -> Material.REDSTONE_LAMP;
            case REACTOR -> Material.BLAZE_POWDER;
            case OXYGEN -> Material.GLASS_BOTTLE;
            case COMMUNICATIONS -> Material.COMPARATOR;
        };
    }
}
