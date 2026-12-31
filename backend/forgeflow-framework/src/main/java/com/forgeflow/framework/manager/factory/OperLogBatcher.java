package com.forgeflow.framework.manager.factory;

import com.forgeflow.system.domain.SysOperLog;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TimerTask;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;

/** Share the existing async delay. Each scheduled task owns at most one bounded insert. */
final class OperLogBatcher
{
    private static final Logger LOG = LoggerFactory.getLogger(OperLogBatcher.class);
    static final int LIMIT = 16;
    private final Consumer<TimerTask> schedule;
    private final Consumer<List<SysOperLog>> write;
    private List<SysOperLog> pending;

    OperLogBatcher(Consumer<TimerTask> schedule, Consumer<List<SysOperLog>> write)
    {
        this.schedule = schedule;
        this.write = write;
    }

    synchronized void add(SysOperLog entry)
    {
        if (pending != null)
        {
            pending.add(entry);
            if (pending.size() == LIMIT)
            {
                pending = null;
            }
            return;
        }
        List<SysOperLog> batch = new ArrayList<>(LIMIT);
        batch.add(entry);
        pending = batch;
        try
        {
            schedule.accept(new TimerTask()
            {
                @Override
                public void run()
                {
                    flush(batch);
                }
            });
        }
        catch (RuntimeException failure)
        {
            pending = null;
            throw failure;
        }
    }

    private void flush(List<SysOperLog> batch)
    {
        synchronized (this)
        {
            if (pending == batch)
            {
                pending = null;
            }
        }
        try
        {
            write.accept(batch);
        }
        catch (DataIntegrityViolationException invalid)
        {
            // InnoDB rolls back a rejected INSERT. Isolate bad rows only on a known rejection.
            // Never retry a timeout or disconnect where the original commit may have succeeded.
            if (batch.size() == 1)
            {
                failed(1, invalid);
                return;
            }
            for (SysOperLog entry : batch)
            {
                try
                {
                    write.accept(Collections.singletonList(entry));
                }
                catch (RuntimeException failure)
                {
                    failed(1, failure);
                }
            }
        }
        catch (RuntimeException failure)
        {
            failed(batch.size(), failure);
        }
    }

    private void failed(int count, RuntimeException failure)
    {
        // Do not log SQL parameters, IPs or request bodies.
        LOG.error("操作审计写入异常，需核对 {} 条记录，错误类型 {}", count, failure.getClass().getSimpleName());
    }
}
