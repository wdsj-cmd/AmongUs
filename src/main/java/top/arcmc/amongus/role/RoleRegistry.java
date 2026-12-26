package top.arcmc.amongus.role;

import top.arcmc.amongus.config.RoomSettings;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

/**
 * 职业注册表。
 */
public final class RoleRegistry {

    private final Map<String, Role> roles = new LinkedHashMap<>();

    public RoleRegistry() {
        register(new ImpostorRole());
        register(new ShapeshifterRole());
        register(new CrewmateRole());
        register(new LoudmouthRole());
        register(new GuardianAngelRole());
    }

    public void register(Role role) {
        roles.put(role.id().toLowerCase(Locale.ROOT), role);
    }

    public Role get(String id) {
        return id == null ? null : roles.get(id.toLowerCase(Locale.ROOT));
    }

    public Collection<Role> roles() {
        return new ArrayList<>(roles.values());
    }

    public Role impostor() {
        return roles.get("impostor");
    }

    public Role crewmate() {
        return roles.get("crewmate");
    }

    public Role baseRole(Faction faction) {
        return faction == Faction.IMPOSTOR ? impostor() : crewmate();
    }

    public List<Role> assignRoles(Faction faction, int slots, RoomSettings settings, Random random) {
        Role base = baseRole(faction);
        List<Role> assigned = new ArrayList<>();
        for (Role role : roles.values()) {
            if (role == base || role.faction() != faction || role.assignedOnDeath()) {
                continue;
            }
            var allocation = settings.roleAllocation(role.id());
            int seats = Math.min(slots, allocation.count());
            for (int seat = 0; seat < seats; seat++) {
                if (random.nextInt(100) < allocation.probability()) {
                    assigned.add(role);
                }
            }
        }
        if (assigned.size() > slots) {
            Collections.shuffle(assigned, random);
            assigned.subList(slots, assigned.size()).clear();
        }
        while (assigned.size() < slots) {
            assigned.add(base);
        }
        return assigned;
    }
}
