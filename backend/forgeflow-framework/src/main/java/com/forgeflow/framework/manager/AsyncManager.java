package com.forgeflow.framework.manager;

import java.util.TimerTask;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import com.forgeflow.common.utils.Threads;
import com.forgeflow.common.utils.spring.SpringUtils;

/**
 * 异步任务管理器
 * 
 * @author ForgeFlow contributors
 */
public class AsyncManager
{
    /**
     * 操作延迟10毫秒
     */
    private static final Logger LOG = LoggerFactory.getLogger(AsyncManager.class);
    private static final int OPERATE_DELAY_TIME = 10;

    /**
     * 异步操作任务调度线程池
     */
    private final ScheduledExecutorService executor;

    AsyncManager(ScheduledExecutorService executor)
    {
        this.executor = executor;
    }

    private static final class Holder
    {
        static final AsyncManager INSTANCE = new AsyncManager(SpringUtils.getBean("scheduledExecutorService"));
    }

    public static AsyncManager me()
    {
        return Holder.INSTANCE;
    }

    /**
     * 执行任务
     * 
     * @param task 任务
     */
    public void execute(TimerTask task)
    {
        try
        {
            executor.schedule(task, OPERATE_DELAY_TIME, TimeUnit.MILLISECONDS);
        }
        catch (RejectedExecutionException shuttingDown)
        {
            // CallerRunsPolicy silently discards work submitted after shutdown.
            try
            {
                task.run();
            }
            catch (RuntimeException failure)
            {
                // A late audit failure must not reach the authentication request.
                LOG.error("关闭期间异步任务执行失败，错误类型 {}", failure.getClass().getSimpleName());
            }
        }
    }

    /**
     * 停止任务线程池
     */
    public void shutdown()
    {
        Threads.shutdownAndAwaitTermination(executor);
    }
}
