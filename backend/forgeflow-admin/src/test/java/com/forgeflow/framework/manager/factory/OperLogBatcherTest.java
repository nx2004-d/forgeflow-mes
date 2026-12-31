package com.forgeflow.framework.manager.factory;

import com.forgeflow.system.domain.SysOperLog;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.TimerTask;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import static org.junit.Assert.*;

public class OperLogBatcherTest
{
    @Test
    public void oldTimerCannotCloseTheNextBatch()
    {
        List<TimerTask> tasks = new ArrayList<>();
        List<List<SysOperLog>> writes = new ArrayList<>();
        OperLogBatcher batcher = new OperLogBatcher(tasks::add, writes::add);
        IntStream.rangeClosed(0, OperLogBatcher.LIMIT).forEach(i -> batcher.add(new SysOperLog()));
        assertEquals(2, tasks.size());
        assertTrue(writes.isEmpty());
        tasks.get(0).run();
        batcher.add(new SysOperLog());
        assertEquals(2, tasks.size());
        tasks.get(1).run();
        assertEquals(OperLogBatcher.LIMIT, writes.get(0).size());
        assertEquals(2, writes.get(1).size());
        batcher.add(new SysOperLog());
        tasks.get(2).run();
        assertEquals(1, writes.get(2).size());
    }

    @Test
    public void concurrentWritersSubmitEveryEventOnce()
    {
        ConcurrentLinkedQueue<TimerTask> tasks = new ConcurrentLinkedQueue<>();
        ConcurrentLinkedQueue<SysOperLog> written = new ConcurrentLinkedQueue<>();
        OperLogBatcher batcher = new OperLogBatcher(tasks::add, logs -> {
            assertTrue(logs.size() <= OperLogBatcher.LIMIT);
            written.addAll(logs);
        });
        List<SysOperLog> input = new ArrayList<>();
        IntStream.range(0, 1003).forEach(i -> input.add(new SysOperLog()));
        input.parallelStream().forEach(batcher::add);
        assertEquals(1 + (input.size() - 1) / OperLogBatcher.LIMIT, tasks.size());
        tasks.parallelStream().forEach(TimerTask::run);
        assertEquals(input.size(), written.size());
        assertEquals(new HashSet<>(input), new HashSet<>(written));
    }

    @Test
    public void badRowDoesNotDiscardValidNeighbors()
    {
        SysOperLog first = new SysOperLog(), bad = new SysOperLog(), last = new SysOperLog();
        List<TimerTask> tasks = new ArrayList<>();
        List<SysOperLog> written = new ArrayList<>();
        OperLogBatcher batcher = new OperLogBatcher(tasks::add, logs -> {
            if (logs.contains(bad))
            {
                throw new DataIntegrityViolationException("rejected");
            }
            written.addAll(logs);
        });
        Arrays.asList(first, bad, last).forEach(batcher::add);
        tasks.get(0).run();
        assertEquals(Arrays.asList(first, last), written);
    }

    @Test
    public void unknownCommitIsNeverReplayed()
    {
        List<TimerTask> tasks = new ArrayList<>();
        AtomicInteger attempts = new AtomicInteger();
        OperLogBatcher batcher = new OperLogBatcher(tasks::add, logs -> {
            attempts.incrementAndGet();
            throw new DataAccessResourceFailureException("disconnected");
        });
        batcher.add(new SysOperLog());
        batcher.add(new SysOperLog());
        tasks.get(0).run();
        assertEquals(1, attempts.get());
    }

    @Test
    public void immediateShutdownFlushAndScheduleFailureLeaveNoPendingWrites()
    {
        List<SysOperLog> written = new ArrayList<>();
        AtomicInteger calls = new AtomicInteger();
        OperLogBatcher batcher = new OperLogBatcher(task -> {
            if (calls.incrementAndGet() == 1)
            {
                throw new IllegalStateException("unavailable");
            }
            task.run();
        }, written::addAll);
        try
        {
            batcher.add(new SysOperLog());
            fail("schedule error should reach the caller");
        }
        catch (IllegalStateException expected)
        {
            assertEquals("unavailable", expected.getMessage());
        }
        SysOperLog next = new SysOperLog();
        batcher.add(next);
        assertEquals(Collections.singletonList(next), written);
    }
}
