package top.arcmc.amongus.scheduler;

import java.util.function.BooleanSupplier;

/**
 * 跨 Folia / Paper 的可取消任务句柄。
 */
public interface TaskHandle {

    void cancel();

    boolean isCancelled();

    static TaskHandle of(Runnable cancel, BooleanSupplier cancelled) {
        return new TaskHandle() {
            @Override
            public void cancel() {
                cancel.run();
            }

            @Override
            public boolean isCancelled() {
                return cancelled.getAsBoolean();
            }
        };
    }
}
