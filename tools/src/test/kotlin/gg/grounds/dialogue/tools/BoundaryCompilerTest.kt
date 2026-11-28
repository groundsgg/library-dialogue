package gg.grounds.dialogue.tools

import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal object CompilerFixtures {
    val core: Path
        get() = Path.of(System.getProperty("boundary.coreJar"))

    val stdlib: Path
        get() = Path.of(Unit::class.java.protectionDomain.codeSource.location.toURI())

    data class Compiled(val directory: Path, val diagnostics: String, val result: String)

    fun kotlin(
        source: String,
        name: String = "External",
        jars: List<Path> = listOf(core),
    ): Compiled {
        val folder = Files.createTempDirectory("dialogue-external-kotlin")
        val file = folder.resolve("$name.kt")
        Files.writeString(file, source)
        val output = ByteArrayOutputStream()
        val classes = folder.resolve("classes")
        val classpath = (jars + listOf(stdlib)).joinToString(java.io.File.pathSeparator)
        val result =
            K2JVMCompiler()
                .exec(
                    PrintStream(output),
                    "-no-stdlib",
                    "-no-reflect",
                    "-Xrender-internal-diagnostic-names",
                    "-jvm-target",
                    "25",
                    "-classpath",
                    classpath,
                    "-d",
                    classes.toString(),
                    file.toString(),
                )
        return Compiled(classes, output.toString(), result.name)
    }

    fun java(
        source: String,
        name: String = "ExternalJava",
        jars: List<Path> = listOf(core),
    ): Compiled {
        val folder = Files.createTempDirectory("dialogue-external-java")
        val file = folder.resolve("$name.java")
        Files.writeString(file, source)
        val classes = Files.createDirectory(folder.resolve("classes"))
        val output = ByteArrayOutputStream()
        val result =
            ToolProvider.getSystemJavaCompiler()
                .run(
                    null,
                    output,
                    output,
                    "-classpath",
                    (jars + listOf(stdlib)).joinToString(java.io.File.pathSeparator),
                    "-d",
                    classes.toString(),
                    file.toString(),
                )
        return Compiled(classes, output.toString(), if (result == 0) "OK" else "ERROR")
    }

    fun run(compiled: Compiled, main: String, jars: List<Path> = listOf(core)): String {
        val javaExecutable = Path.of(System.getProperty("java.home"), "bin", "java").toString()
        val process =
            ProcessBuilder(
                    javaExecutable,
                    "-classpath",
                    (listOf(compiled.directory) + jars + listOf(stdlib)).joinToString(
                        java.io.File.pathSeparator
                    ),
                    main,
                )
                .redirectErrorStream(true)
                .start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(0, process.waitFor(), output)
        return output
    }
}

class BoundaryCompilerTest {
    @Test
    fun externalQueueUseWithoutOptInIsRejected() {
        val result =
            CompilerFixtures.kotlin(
                """
                import gg.grounds.dialogue.core.internal.SerialCommandQueue
                import gg.grounds.dialogue.core.port.DialogueScheduler
                fun queue(scheduler: DialogueScheduler) = SerialCommandQueue(scheduler) { throw it }
                """
                    .trimIndent()
            )
        assertNotEquals("OK", result.result, result.diagnostics)
        assertTrue(result.diagnostics.contains("OPT_IN_USAGE_ERROR"), result.diagnostics)
        assertTrue(result.diagnostics.contains("SerialCommandQueue"), result.diagnostics)
    }

    @Test
    fun constructorAndCompanionFormsRequireTheSameOptIn() {
        for (expression in
            listOf("OwnedScope.unwrap(error)", "OwnedScope.Companion.unwrap(error)")) {
            val result =
                CompilerFixtures.kotlin(
                    """
                import gg.grounds.dialogue.core.internal.OwnedScope
                fun unwrap(error: Throwable) = $expression
            """
                        .trimIndent()
                )
            assertNotEquals("OK", result.result, result.diagnostics)
            assertTrue(result.diagnostics.contains("OPT_IN_USAGE_ERROR"), result.diagnostics)
        }
        val result =
            CompilerFixtures.kotlin(
                """
                import gg.grounds.dialogue.core.internal.*
                import gg.grounds.dialogue.core.port.DialogueScheduler
                import java.time.Duration
                import java.util.concurrent.CompletableFuture
                fun observe(queue: SerialCommandQueue, clock: DialogueScheduler) {
                    PendingOperation(queue, clock, Duration.ofSeconds(1), CompletableFuture.completedFuture("value")) { _, _ -> }
                }
                """
                    .trimIndent()
            )
        assertNotEquals("OK", result.result, result.diagnostics)
        assertTrue(result.diagnostics.contains("OPT_IN_USAGE_ERROR"), result.diagnostics)
        assertTrue(result.diagnostics.contains("PendingOperation"), result.diagnostics)
    }

    @Test
    fun localOptInCompilesAndRunsAllSharedHelpersFromTheJar() {
        val source =
            """
            import gg.grounds.dialogue.core.InternalDialogueApi
            import gg.grounds.dialogue.core.internal.*
            import gg.grounds.dialogue.core.port.DialogueScheduler
            import java.time.Duration
            import java.util.concurrent.CompletableFuture
            @OptIn(InternalDialogueApi::class)
            fun main() {
                val clock = object : DialogueScheduler {
                    override fun execute(command: Runnable) = command.run()
                    override fun schedule(delay: Duration, command: Runnable) = DialogueScheduler.ScheduledTask {}
                    override fun nanoTime() = 0L
                }
                val queue = SerialCommandQueue(clock) { throw it }
                val events = arrayListOf<String>()
                queue.execute { events += "outer"; queue.execute { events += "inner" } }
                check(events == listOf("outer", "inner"))
                val scope = OwnedScope(queue, clock, Duration.ofSeconds(1))
                scope.closeAsync().toCompletableFuture().join()
                val error = IllegalStateException("expected")
                check(OwnedScope.unwrap(error) === error)
                check(OwnedScope.Companion.unwrap(error) === error)
                val operation = PendingOperation(queue, clock, Duration.ofSeconds(1), CompletableFuture.completedFuture("value")) { value, failure -> check(value == "value" && failure == null) }
                check(operation.isDone())
                println("EXTERNAL_KOTLIN_IMPLEMENTATION_OPT_IN_OK")
            }
            """
                .trimIndent()
        val rejected =
            CompilerFixtures.kotlin(source.replace("@OptIn(InternalDialogueApi::class)", ""))
        assertNotEquals("OK", rejected.result, rejected.diagnostics)
        assertTrue(rejected.diagnostics.contains("OPT_IN_USAGE_ERROR"), rejected.diagnostics)
        val result = CompilerFixtures.kotlin(source)
        assertEquals("OK", result.result, result.diagnostics)
        assertTrue(
            CompilerFixtures.run(result, "ExternalKt")
                .contains("EXTERNAL_KOTLIN_IMPLEMENTATION_OPT_IN_OK")
        )
    }

    @Test
    fun supportedOnlyKotlinClientNeedsNoOptIn() {
        val result =
            CompilerFixtures.kotlin(
                """
                import gg.grounds.dialogue.core.runtime.PresentationPreferences
                fun main() { check(PresentationPreferences.defaults().surfaceKey.isNotEmpty()); println("SUPPORTED_KOTLIN_OK") }
                """
                    .trimIndent()
            )
        assertEquals("OK", result.result, result.diagnostics)
        assertTrue(CompilerFixtures.run(result, "ExternalKt").contains("SUPPORTED_KOTLIN_OK"))
    }

    @Test
    fun ordinaryJavaCanStillUseImplementationBytecodeWithoutAnAnnotation() {
        val result =
            CompilerFixtures.java(
                """
                import gg.grounds.dialogue.core.internal.*;
                import gg.grounds.dialogue.core.port.DialogueScheduler;
                import java.time.Duration;
                import java.util.concurrent.CompletableFuture;
                public class ExternalJava {
                    public static void main(String[] args) {
                        DialogueScheduler clock = new DialogueScheduler() {
                            public void execute(Runnable command) { command.run(); }
                            public ScheduledTask schedule(Duration delay, Runnable command) { return () -> {}; }
                            public long nanoTime() { return 0; }
                        };
                        SerialCommandQueue queue = new SerialCommandQueue(clock, error -> { throw new AssertionError(error); });
                        int[] count = {0}; queue.execute(() -> count[0]++);
                        if(count[0] != 1) throw new AssertionError("queue did not execute");
                        new OwnedScope(queue, clock, Duration.ofSeconds(1)).closeAsync().toCompletableFuture().join();
                        Throwable error = new IllegalStateException("expected");
                        if(OwnedScope.unwrap(error) != error || OwnedScope.Companion.unwrap(error) != error) throw new AssertionError("unwrap changed");
                        PendingOperation<String> operation = new PendingOperation<>(queue, clock, Duration.ofSeconds(1), CompletableFuture.completedFuture("value"), (value, failure) -> {});
                        if(!operation.isDone()) throw new AssertionError("observation did not complete");
                        System.out.println("JAVA_IMPLEMENTATION_BYTECODE_REMAINS_AVAILABLE");
                    }
                }
                """
                    .trimIndent()
            )
        assertEquals("OK", result.result, result.diagnostics)
        assertTrue(
            CompilerFixtures.run(result, "ExternalJava")
                .contains("JAVA_IMPLEMENTATION_BYTECODE_REMAINS_AVAILABLE")
        )
    }
}
