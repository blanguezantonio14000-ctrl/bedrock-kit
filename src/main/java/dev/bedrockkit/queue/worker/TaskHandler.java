package dev.bedrockkit.queue.worker;

import dev.bedrockkit.queue.Task;

/**
 * 任务执行器：由调用方实现，处理 task.payload() 并返回结果字符串。
 *
 * <p>返回值为成功结果 JSON 原文；抛异常表示失败，由 TaskWorker 转交 store.fail。</p>
 */
@FunctionalInterface
public interface TaskHandler {
    String handle(Task task) throws Exception;
}
