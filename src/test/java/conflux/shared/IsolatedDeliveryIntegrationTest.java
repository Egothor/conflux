/*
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

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Files;
import java.nio.file.Path;
import java.lang.management.ManagementFactory;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Runs each delivery scenario in a separate JVM with a ten-second limit.
 * A stalled child cannot strand the Gradle test worker. On timeout, the
 * parent requests a thread dump and terminates any surviving process.
 */
class IsolatedDeliveryIntegrationTest {
    private static final Path BIN = Path.of(System.getProperty("java.home"), "bin");

    @ValueSource(strings = {"D01", "D02", "D03", "D04", "D05", "D06", "D07", "D08"})
    @ParameterizedTest
    void scenarioCompletesInItsOwnJvm(String scenario, @TempDir Path directory) throws Exception {
        Path output = directory.resolve(scenario + ".log");
        Process child = new ProcessBuilder(BIN.resolve("java").toString(), "-cp",
                System.getProperty("conflux.testClasspath"), DiagnosticChild.class.getName(), scenario)
                .redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            if (!child.waitFor(10, SECONDS)) {
                requestThreadDump(child, output);
                fail(scenario + " exceeded 10 seconds\n" + Files.readString(output));
            }
            assertEquals(0, child.exitValue(), Files.readString(output));
        } finally {
            terminate(child);
        }
    }

    private static void requestThreadDump(Process child, Path output) throws Exception {
        child.getOutputStream().write(1);
        child.getOutputStream().flush();
        long start = System.nanoTime();
        while (System.nanoTime() - start < SECONDS.toNanos(2)) {
            if (Files.readString(output).contains(DiagnosticChild.DUMP_COMPLETE)) {
                return;
            }
            Thread.yield();
        }
        fail("Thread dump timed out for process " + child.pid() + "\n" + Files.readString(output));
    }

    /**
     * Runs the scenario alongside a daemon that handles diagnostic requests.
     * The parent can request a thread dump over standard input even when
     * the JVM disables attachment. The daemon writes the dump and a completion
     * marker to standard error.
     */
    static final class DiagnosticChild {
        private static final String DUMP_COMPLETE = "End of thread dump";

        /**
         * Runs the scenario and answers a diagnostic request from its parent.
         *
         * @param args the scenario identifier
         * @throws Exception if the scenario fails
         */
        public static void main(String[] args) throws Exception {
            Thread.ofPlatform().daemon().name("test-diagnostics").start(DiagnosticChild::reportOnRequest);
            DeliveryScenarios.main(args);
        }

        private static void reportOnRequest() {
            try {
                if (System.in.read() >= 0) {
                    System.err.println("Full thread dump");
                    for (var thread : ManagementFactory.getThreadMXBean().dumpAllThreads(true, true)) {
                        System.err.printf("%s [%s]%n", thread.getThreadName(), thread.getThreadState());
                        for (StackTraceElement frame : thread.getStackTrace()) {
                            System.err.println("    at " + frame);
                        }
                    }
                    System.err.println(DUMP_COMPLETE);
                }
            } catch (java.io.IOException failure) {
                System.err.println(failure);
            }
        }
    }

    private static void terminate(Process process) throws InterruptedException {
        if (process.isAlive()) {
            process.destroyForcibly();
            assertTrue(process.waitFor(2, SECONDS), "Process survived termination");
        }
    }
}
