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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Checks that an external client can use both APIs from one production JAR.
 * The compiler and client process use the artifact under test without
 * the project class directories. A separate compilation must fail because
 * the implementation is inaccessible outside its package.
 */
class PublishedJarIntegrationTest {
    @TempDir
    Path directory;

    @Test
    void bothContextsWorkFromOneJarWithIndependentValues() throws Exception {
        Path source = Files.writeString(directory.resolve("Client.java"), """
                package consumer;

                import conflux.Ctx;
                import conflux.CtxInterface;
                import conflux.Key;
                import conflux.shared.SharedContext;

                public class Client {
                    public static void main(String[] args) {
                        Key<String> key = Key.of("mode", String.class);
                        CtxInterface original = Ctx.INSTANCE.getContext("client");
                        try (SharedContext shared = SharedContext.create(Throwable::printStackTrace)) {
                            original.put(key, "original");
                            shared.publish(key, "shared");
                            if (!"original".equals(original.get(key))
                                    || !"shared".equals(shared.snapshot(key).value().orElseThrow())) {
                                throw new AssertionError("Context values are not independent");
                            }
                        } finally {
                            Ctx.INSTANCE.removeContext("client");
                        }
                    }
                }
                """);
        String jar = System.getProperty("conflux.jar");
        var diagnostics = new ByteArrayOutputStream();
        int result = ToolProvider.getSystemJavaCompiler().run(null, null, diagnostics,
                "-classpath", jar, "-d", directory.toString(), source.toString());
        assertEquals(0, result, diagnostics.toString(StandardCharsets.UTF_8));

        Path output = directory.resolve("client.log");
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", directory + java.io.File.pathSeparator + jar, "consumer.Client")
                .redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertTrue(process.waitFor(10, TimeUnit.SECONDS), "Consumer did not terminate");
            assertEquals(0, process.exitValue(), Files.readString(output));
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                assertTrue(process.waitFor(2, TimeUnit.SECONDS), "Consumer survived termination");
            }
        }
    }

    @Test
    void implementationIsInaccessibleToConsumers() throws Exception {
        Path source = Files.writeString(directory.resolve("Internal.java"), """
                package consumer;
                import conflux.shared.DefaultSharedContext;
                class Internal { DefaultSharedContext context; }
                """);
        var diagnostics = new ByteArrayOutputStream();
        int result = ToolProvider.getSystemJavaCompiler().run(null, null, diagnostics,
                "-XDrawDiagnostics", "-classpath", System.getProperty("conflux.jar"),
                "-d", directory.toString(), source.toString());
        String message = diagnostics.toString(StandardCharsets.UTF_8);
        assertNotEquals(0, result, "The implementation must be inaccessible");
        assertTrue(message.contains("compiler.err.not.def.public.cant.access"), message);
    }
}
