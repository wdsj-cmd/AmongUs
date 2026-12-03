package top.arcmc.amongus.game;

/**
 * 对局状态机：
 * WAITING -> STARTING(过场) -> PLAYING -> MEETING -> ENDING -> WAITING
 */
public enum GameState {
    WAITING,
    STARTING,
    PLAYING,
    MEETING,
    ENDING;

    public boolean isLocked() {
        return this != WAITING;
    }

    public boolean isRunning() {
        return this == STARTING || this == PLAYING || this == MEETING;
    }
}
