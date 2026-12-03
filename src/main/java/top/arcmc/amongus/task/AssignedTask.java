package top.arcmc.amongus.task;

import net.kyori.adventure.text.Component;
import top.arcmc.amongus.util.Text;

import java.util.List;

/**
 * 单个玩家身上的一个任务实例。
 *
 * points 是任务链：单步任务只有 1 个点，长任务可以是 2 个或更多连续点。
 */
public final class AssignedTask {

    private final List<TaskPoint> points;
    private final Task task;
    private final TaskCategory category;
    private final boolean fake;
    private final boolean publicVisual;

    private volatile int step = 1;
    private volatile boolean completed;
    private volatile long completedAt;
    private volatile boolean completionHidden;

    public AssignedTask(List<TaskPoint> points, Task task, TaskCategory category, boolean fake) {
        this(points, task, category, fake, true);
    }

    AssignedTask(List<TaskPoint> points, Task task, TaskCategory category, boolean fake, boolean publicVisual) {
        if (points == null || points.isEmpty()) {
            throw new IllegalArgumentException("任务链不能为空");
        }
        this.points = List.copyOf(points);
        this.task = task;
        this.category = category;
        this.fake = fake;
        this.publicVisual = publicVisual && !fake && task != null
                && TaskVisuals.hasPublicEffects(task.id(), this.points.size() > 1);
    }

    /**
     * 兼容旧构造：start + 可选 next。
     */
    public AssignedTask(TaskPoint startPoint, TaskPoint nextPoint,
                        Task task, TaskCategory category, boolean fake) {
        this(nextPoint == null ? List.of(startPoint) : List.of(startPoint, nextPoint),
                task, category, fake);
    }

    public TaskPoint startPoint() {
        return points.get(0);
    }

    public TaskPoint nextPoint() {
        return points.size() > 1 ? points.get(1) : null;
    }

    public List<TaskPoint> points() {
        return points;
    }

    public Task task() {
        return task;
    }

    public TaskCategory category() {
        return category;
    }

    public boolean fake() {
        return fake;
    }

    public boolean publicVisual() {
        return publicVisual;
    }

    public boolean isLong() {
        return points.size() > 1;
    }

    public int totalSteps() {
        return points.size();
    }

    public int step() {
        return step;
    }

    public boolean completed() {
        return completed;
    }

    /**
     * 完成时间戳（毫秒）；未完成时为 0。
     */
    public long completedAt() {
        return completedAt;
    }

    public TaskPoint currentPoint() {
        int index = Math.max(0, Math.min(step - 1, points.size() - 1));
        return points.get(index);
    }

    public TaskPoint pointForStep(int targetStep) {
        int index = Math.max(0, Math.min(targetStep - 1, points.size() - 1));
        return points.get(index);
    }

    /**
     * 当前阶段的下一个点；已经是最后一段时返回当前点。
     */
    public TaskPoint nextPointAfterCurrent() {
        int index = Math.max(0, Math.min(step - 1, points.size() - 1));
        return index + 1 < points.size() ? points.get(index + 1) : points.get(index);
    }

    /**
     * 推进一个步骤。
     *
     * @return true 表示整个任务完成
     */
    public synchronized boolean advance() {
        if (completed) {
            return true;
        }
        if (step < totalSteps()) {
            step++;
            return false;
        }
        completed = true;
        return true;
    }

    public synchronized boolean complete() {
        if (completedAt != 0L) {
            return false;
        }
        step = totalSteps();
        completedAt = System.currentTimeMillis();
        completed = true;
        return true;
    }

    boolean visibleInTaskList() {
        return !completionHidden;
    }

    synchronized boolean hideCompletion(long expectedCompletedAt) {
        if (!completed || completedAt != expectedCompletedAt) {
            return false;
        }
        completionHidden = true;
        return true;
    }

    public synchronized void reset() {
        step = 1;
        completed = false;
        completedAt = 0L;
        completionHidden = false;
    }

    public String progressText() {
        if (completed) {
            return "✔";
        }
        if (isLong()) {
            return "▸ " + step + "/" + totalSteps();
        }
        return "▸";
    }

    public Component displayLine() {
        StringBuilder builder = new StringBuilder();
        TaskPoint current = currentPoint();
        if (isLong() && !completed) {
            builder.append("[").append(current.area()).append("→")
                    .append(nextPointAfterCurrent().area()).append("] ");
        } else {
            builder.append("[").append(current.area()).append("] ");
        }
        builder.append(current.displayName());
        if (isLong()) {
            builder.append(" (").append(step).append("/").append(totalSteps()).append(")");
        }
        return Text.parse("<gray>" + builder);
    }
}
