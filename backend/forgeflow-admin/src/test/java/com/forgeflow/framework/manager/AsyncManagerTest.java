package com.forgeflow.framework.manager;

import java.util.TimerTask;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class AsyncManagerTest
{
    @Test
    public void shutdownDrainsAcceptedTasksAndIsolatesLateAuditFailures()
    {
        ScheduledThreadPoolExecutor pool = new ScheduledThreadPoolExecutor(1, new ThreadPoolExecutor.AbortPolicy());
        AsyncManager manager = new AsyncManager(pool);
        AtomicInteger calls = new AtomicInteger();
        try
        {
            manager.execute(new TimerTask()
            {
                public void run()
                {
                    calls.incrementAndGet();
                }
            });
            manager.shutdown();
            assertTrue(pool.isTerminated());
            assertEquals(1, calls.get());
            manager.execute(new TimerTask()
            {
                public void run()
                {
                    calls.incrementAndGet();
                    throw new IllegalStateException("audit service closed");
                }
            });
            assertEquals(2, calls.get());
        }
        finally
        {
            pool.shutdownNow();
        }
    }
}
