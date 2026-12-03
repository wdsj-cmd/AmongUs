package top.arcmc.amongus.task.impl;

import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import top.arcmc.amongus.config.Messages;
import top.arcmc.amongus.gui.ItemBuilder;
import top.arcmc.amongus.gui.TaskGui;
import top.arcmc.amongus.task.Task;
import top.arcmc.amongus.task.TaskContext;
import top.arcmc.amongus.task.TaskVisuals;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

public final class WasteTask implements Task {
    private static final int FIRST_SCRAP = 10;
    private static final int RECYCLE = 20;
    private static final int RESIDUAL = 24;
    private static final int VALVE = 22;
    private static final int FINISH = 31;
    private static final int MAX_PRESSURE = 3;

    private record Scrap(Material material, boolean recyclable) {}

    private final Messages messages;

    public WasteTask(Messages messages) {
        this.messages = messages;
    }

    @Override
    public String id() {
        return "waste";
    }

    @Override
    public Component displayName() {
        return messages.component("task.waste.title");
    }

    @Override
    public void open(Player player, TaskContext context) {
        new Gui(context.task().step() < context.task().totalSteps()).open(player, context);
    }

    private final class Gui extends TaskGui {
        private final boolean collection;
        private final List<Scrap> scraps = new ArrayList<>(List.of(
                new Scrap(Material.PAPER, true), new Scrap(Material.GLASS_BOTTLE, true),
                new Scrap(Material.IRON_NUGGET, true), new Scrap(Material.ROTTEN_FLESH, false),
                new Scrap(Material.SPIDER_EYE, false), new Scrap(Material.POISONOUS_POTATO, false)));
        private int remaining = scraps.size();
        private int selected = -1;
        private int pressure = MAX_PRESSURE;

        private Gui(boolean collection) {
            super(WasteTask.this.messages);
            this.collection = collection;
            Collections.shuffle(scraps, ThreadLocalRandom.current());
        }

        @Override
        protected int size() {
            return 45;
        }

        @Override
        protected Component title(TaskContext context) {
            return displayName();
        }

        @Override
        protected void populate(Inventory inventory, TaskContext context) {
            background(inventory, Material.BLACK_STAINED_GLASS_PANE);
            if (collection) {
                inventory.setItem(4, item(Material.BOOK, "sort-info"));
                for (int i = 0; i < scraps.size(); i++) {
                    Scrap scrap = scraps.get(i);
                    if (scrap != null) {
                        putButton(inventory, FIRST_SCRAP + i, ItemBuilder.of(scrap.material())
                                .lore(List.of(messages.component(i == selected ? "task.waste.selected" : "task.waste.select")))
                                .glow(i == selected).hideAll().build());
                    }
                }
                putButton(inventory, RECYCLE, item(Material.HOPPER, "recycle"));
                putButton(inventory, RESIDUAL, item(Material.CAULDRON, "residual"));
                putButton(inventory, FINISH, item(remaining == 0 ? Material.LIME_DYE : Material.GRAY_DYE, "seal"));
            } else {
                inventory.setItem(4, item(Material.BOOK, "vent-info"));
                putButton(inventory, VALVE, ItemBuilder.of(pressure == 0 ? Material.LIME_DYE : Material.LEVER)
                        .name(messages.component("task.waste.valve", "pressure", pressure, "max", MAX_PRESSURE))
                        .hideAll().build());
                putButton(inventory, FINISH, item(pressure == 0 ? Material.LIME_DYE : Material.GRAY_DYE, "eject"));
            }
        }

        private ItemStack item(Material material, String label) {
            return ItemBuilder.of(material).name(messages.component("task.waste." + label)).hideAll().build();
        }

        @Override
        public void handleClick(Player player, int slot, TaskContext context) {
            if (context.task().completed()) {
                return;
            }
            if (slot == FINISH) {
                if (collection ? remaining > 0 : pressure > 0) {
                    context.actionBar(collection ? "task.waste.sort-first" : "task.waste.vent-first");
                    return;
                }
                if (!collection) {
                    TaskVisuals.wasteDischarge(context);
                }
                context.advance();
                return;
            }
            if (!collection) {
                if (slot == VALVE && pressure > 0) {
                    pressure--;
                    refresh(player, context);
                }
                return;
            }
            int index = slot - FIRST_SCRAP;
            if (index >= 0 && index < scraps.size() && scraps.get(index) != null) {
                selected = index;
                refresh(player, context);
            } else if ((slot == RECYCLE || slot == RESIDUAL) && selected >= 0) {
                Scrap scrap = scraps.get(selected);
                if (scrap.recyclable() != (slot == RECYCLE)) {
                    context.actionBar("task.waste.wrong-bin");
                    return;
                }
                scraps.set(selected, null);
                selected = -1;
                remaining--;
                refresh(player, context);
            }
        }
    }
}
