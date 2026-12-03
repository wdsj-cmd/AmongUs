package top.arcmc.amongus.sabotage;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/** Mutable state of one room. Mutations are made under the sabotage manager's lock. */
final class SabotageState {
    static final int ALL_LIGHTS = 0b11111;

    enum Facility {
        LIGHTS, REACTOR, OXYGEN, COMMUNICATIONS;

        String key() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    enum Press { WAITING, OCCUPIED, REPAIRED, INVALID }

    enum DoorAvailability {
        READY("door-open"),
        CLOSED("door-closed"),
        COOLDOWN("door-cooldown"),
        BLOCKED("door-blocked");

        private final String messageKey;

        DoorAvailability(String message) {
            messageKey = "sabotage.gui." + message;
        }

        String messageKey() {
            return messageKey;
        }
    }

    record DoorStatus(DoorAvailability availability, long seconds) {}

    enum FacilityAvailability {
        READY, BUSY, DOORS_CLOSED, COOLDOWN;

        String messageKey() {
            return switch (this) {
                case READY -> throw new IllegalStateException("Available facilities need no blocking message");
                case BUSY -> "sabotage.gui.facility-busy";
                case DOORS_CLOSED -> "sabotage.gui.facility-doors-closed";
                case COOLDOWN -> "sabotage.gui.facility-cooldown";
            };
        }
    }

    record FacilityStatus(FacilityAvailability availability, long seconds) {
        boolean ready() {
            return availability == FacilityAvailability.READY;
        }
    }

    private record DoorClosure(long opensAt, int cooldownSeconds) {
        long readyAt(long reopenedAt) {
            return reopenedAt + cooldownSeconds * 1000L;
        }
    }

    record Incident(long id, Facility facility, long deadline, int lightsMask, int oxygenMask) {
        boolean expired(long now) {
            return deadline != 0 && now >= deadline;
        }

        long secondsLeft(long now) {
            return Math.max(0L, (deadline - now + 999L) / 1000L);
        }
    }

    private final Map<String, DoorClosure> doors = new LinkedHashMap<>();
    private final Map<String, Long> doorCooldowns = new LinkedHashMap<>();
    private final UUID[] reactorHolders = new UUID[2];
    private final int facilityCooldownSeconds;
    private long facilityReadyAt;
    private long sequence;
    private volatile Incident incident;
    private CommunicationTuning lastCommunications;

    SabotageState(int facilityCooldownSeconds) {
        this.facilityCooldownSeconds = facilityCooldownSeconds;
    }

    Incident incident() {
        return incident;
    }

    boolean blocksEmergencyMeeting() {
        return incident != null;
    }

    FacilityStatus facilityStatus(long now) {
        if (incident != null) {
            return new FacilityStatus(FacilityAvailability.BUSY, 0);
        }
        long lastDoorOpening = doors.values().stream().mapToLong(DoorClosure::opensAt).max().orElse(0L);
        if (lastDoorOpening > now) {
            return new FacilityStatus(FacilityAvailability.DOORS_CLOSED, remainingSeconds(lastDoorOpening, now));
        }
        if (facilityReadyAt > now) {
            return new FacilityStatus(FacilityAvailability.COOLDOWN, remainingSeconds(facilityReadyAt, now));
        }
        return new FacilityStatus(FacilityAvailability.READY, 0);
    }

    Incident start(Facility facility, long now, int seconds, int lightsMask) {
        if (!facilityStatus(now).ready()) {
            return null;
        }
        long deadline = seconds > 0 ? now + seconds * 1000L : 0;
        incident = new Incident(++sequence, facility, deadline, lightsMask, 0);
        if (facility == Facility.COMMUNICATIONS) {
            var random = ThreadLocalRandom.current();
            CommunicationTuning tuning;
            do {
                tuning = new CommunicationTuning(random);
            } while (tuning.hasSameTargets(lastCommunications));
            lastCommunications = tuning;
        }
        return incident;
    }

    boolean flipLight(long id, int index, long now) {
        if (!matches(id, Facility.LIGHTS)) {
            return false;
        }
        int updated = incident.lightsMask() ^ (1 << index);
        if (updated == ALL_LIGHTS) {
            endIncident(now);
            return true;
        }
        incident = new Incident(id, Facility.LIGHTS, 0, updated, 0);
        return false;
    }

    Press pressReactor(long id, int index, UUID player, long now) {
        if (!matches(id, Facility.REACTOR) || incident.expired(now)) {
            return Press.INVALID;
        }
        UUID holder = reactorHolders[index];
        UUID other = reactorHolders[1 - index];
        if (holder != null && !holder.equals(player) || player.equals(other)) {
            return Press.OCCUPIED;
        }
        reactorHolders[index] = player;
        if (other == null) {
            return Press.WAITING;
        }
        endIncident(now);
        return Press.REPAIRED;
    }

    void releaseReactor(long id, UUID player) {
        if (!matches(id, Facility.REACTOR)) {
            return;
        }
        for (int i = 0; i < reactorHolders.length; i++) {
            if (player.equals(reactorHolders[i])) {
                reactorHolders[i] = null;
            }
        }
    }

    UUID reactorHolder(int index) {
        return reactorHolders[index];
    }

    boolean confirmOxygen(long id, int index, long now) {
        if (!matches(id, Facility.OXYGEN) || incident.expired(now)) {
            return false;
        }
        int updated = incident.oxygenMask() | (1 << index);
        if (updated == 0b11) {
            endIncident(now);
            return true;
        }
        incident = new Incident(id, Facility.OXYGEN, incident.deadline(), 0, updated);
        return false;
    }

    CommunicationTuning communications() {
        return incident != null && incident.facility() == Facility.COMMUNICATIONS ? lastCommunications : null;
    }

    boolean tuneCommunications(long id, int channel, int step) {
        return matches(id, Facility.COMMUNICATIONS) && lastCommunications.adjust(channel, step);
    }

    boolean repairCommunications(long id, long now) {
        if (!matches(id, Facility.COMMUNICATIONS) || !lastCommunications.calibrated()) {
            return false;
        }
        endIncident(now);
        return true;
    }

    boolean cancelForBodyReport(long now) {
        if (incident == null || (incident.facility() != Facility.REACTOR && incident.facility() != Facility.OXYGEN)) {
            return false;
        }
        endIncident(now);
        return true;
    }

    DoorStatus doorStatus(String id, long now) {
        DoorClosure closure = doors.get(id);
        if (closure != null && closure.opensAt() > now) {
            return new DoorStatus(DoorAvailability.CLOSED, remainingSeconds(closure.opensAt(), now));
        }
        if (incident != null && switch (incident.facility()) {
            case REACTOR, OXYGEN, COMMUNICATIONS -> true;
            case LIGHTS -> false;
        }) {
            return new DoorStatus(DoorAvailability.BLOCKED, 0);
        }
        // A late scheduler tick must not let players skip the cooldown after the planned opening.
        long readyAt = closure == null ? doorCooldowns.getOrDefault(id, 0L) : closure.readyAt(closure.opensAt());
        if (readyAt > now) {
            return new DoorStatus(DoorAvailability.COOLDOWN, remainingSeconds(readyAt, now));
        }
        return new DoorStatus(DoorAvailability.READY, 0);
    }

    DoorStatus closeDoor(String id, long now, int seconds, int cooldownSeconds) {
        DoorStatus status = doorStatus(id, now);
        if (status.availability() == DoorAvailability.READY) {
            doorCooldowns.remove(id);
            doors.put(id, new DoorClosure(now + seconds * 1000L, cooldownSeconds));
        }
        return status;
    }

    Map<String, Long> closedDoors() {
        Map<String, Long> deadlines = new LinkedHashMap<>();
        doors.forEach((id, closure) -> deadlines.put(id, closure.opensAt()));
        return deadlines;
    }

    boolean hasTimers() {
        return !doors.isEmpty() || !doorCooldowns.isEmpty() || facilityReadyAt != 0L;
    }

    void startFacilityCooldown(long now) {
        facilityReadyAt = facilityCooldownSeconds > 0 ? now + facilityCooldownSeconds * 1000L : 0L;
    }

    void expireFacilityCooldown(long now) {
        if (facilityReadyAt <= now) {
            facilityReadyAt = 0L;
        }
    }

    List<String> expireDoors(long now) {
        doorCooldowns.values().removeIf(readyAt -> readyAt <= now);
        List<String> opened = new ArrayList<>();
        doors.entrySet().removeIf(entry -> {
            if (entry.getValue().opensAt() > now) {
                return false;
            }
            rememberCooldown(entry.getKey(), entry.getValue(), now);
            opened.add(entry.getKey());
            return true;
        });
        return opened;
    }

    List<String> openAllDoors(long now) {
        List<String> opened = List.copyOf(doors.keySet());
        doors.forEach((id, closure) -> rememberCooldown(id, closure, now));
        doors.clear();
        return opened;
    }

    private void rememberCooldown(String id, DoorClosure closure, long now) {
        long readyAt = closure.readyAt(Math.min(now, closure.opensAt()));
        if (readyAt > now) {
            doorCooldowns.put(id, readyAt);
        }
    }

    private static long remainingSeconds(long deadline, long now) {
        return (deadline - now + 999L) / 1000L;
    }

    void clear() {
        clearIncident();
        doors.clear();
        doorCooldowns.clear();
        facilityReadyAt = 0L;
    }

    private boolean matches(long id, Facility facility) {
        return incident != null && incident.id() == id && incident.facility() == facility;
    }

    private void endIncident(long now) {
        clearIncident();
        startFacilityCooldown(now);
    }

    private void clearIncident() {
        incident = null;
        java.util.Arrays.fill(reactorHolders, null);
    }
}
