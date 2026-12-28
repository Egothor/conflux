/**
 * Copyright (C) 2025, Leo Galambos
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice,
 *    this list of conditions and the following disclaimer.
 *
 * 2. Redistributions in binary form must reproduce the above copyright notice,
 *    this list of conditions and the following disclaimer in the documentation
 *    and/or other materials provided with the distribution.
 *
 * 3. All advertising materials mentioning features or use of this software must
 *    display the following acknowledgement:
 *    This product includes software developed by the Egothor project.
 *
 * 4. Neither the name of the copyright holder nor the names of its contributors
 *    may be used to endorse or promote products derived from this software
 *    without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE
 * LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
 * SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
 * INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
 * CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
 * ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
 * POSSIBILITY OF SUCH DAMAGE.
 */
package conflux.shared;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Provides bounded worker execution for concurrency tests.
 * Each fixture owns its executor and allows five seconds for each wait.
 * To establish contention, the test observes a waiting thread inside
 * {@code publish} while the listener remains blocked.
 */
final class TestWorkers implements AutoCloseable {
    private static final int TIMEOUT_SECONDS = 5;
    private final ExecutorService executor = Executors.newCachedThreadPool();

    <T> Future<T> submit(Callable<T> action) {
        return executor.submit(action);
    }

    static <T> T result(Future<T> task) throws Exception {
        return task.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS), "Latch timed out");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    static void await(CyclicBarrier barrier) {
        try {
            barrier.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        } catch (java.util.concurrent.BrokenBarrierException | java.util.concurrent.TimeoutException failure) {
            throw new AssertionError(failure);
        }
    }

    static void awaitPublishWait(AtomicReference<Thread> publisher) {
        long start = System.nanoTime();
        while (System.nanoTime() - start < TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS)) {
            Thread worker = publisher.get();
            if (worker != null && isWaitingInsidePublish(worker)) {
                return;
            }
            Thread.yield();
        }
        fail("Publisher did not wait for the active delivery");
    }

    private static boolean isWaitingInsidePublish(Thread worker) {
        Thread.State state = worker.getState();
        if (state != Thread.State.BLOCKED && state != Thread.State.WAITING) {
            return false;
        }
        for (StackTraceElement frame : worker.getStackTrace()) {
            if (frame.getClassName().equals(DefaultSharedContext.class.getName())
                    && frame.getMethodName().equals("publish")) {
                return true;
            }
        }
        return false;
    }

    /**
     * Interrupts outstanding work and waits up to five seconds for termination.
     * An interrupted caller retains its interrupt status.
     *
     * @throws AssertionError if the wait times out or is interrupted
     */
    @Override
    public void close() {
        executor.shutdownNow();
        try {
            assertTrue(executor.awaitTermination(TIMEOUT_SECONDS, TimeUnit.SECONDS), "Workers did not terminate");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }
}
