package gg.grounds.dialogue.tools

import java.lang.classfile.ClassFile
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SupportedSignatureTest {
    private fun jar(classes: Path): Path {
        val target = classes.parent.resolve("fixture.jar")
        JarOutputStream(Files.newOutputStream(target)).use { output ->
            Files.walk(classes).use { files ->
                files.filter(Files::isRegularFile).sorted().forEach { file ->
                    val entry = JarEntry(classes.relativize(file).toString().replace('\\', '/'))
                    entry.time = 0
                    output.putNextEntry(entry)
                    Files.copy(file, output)
                    output.closeEntry()
                }
            }
        }
        return target
    }

    private fun check(
        source: String,
        language: String = "kotlin",
        change: (Path) -> Unit = {},
        audit: Boolean = false,
        contractArguments: List<String> = emptyList(),
    ): Pair<Int, String> {
        val compiled =
            if (language == "kotlin") CompilerFixtures.kotlin(source, "Api")
            else CompilerFixtures.java(source, "Api")
        assertEquals("OK", compiled.result, compiled.diagnostics)
        change(compiled.directory)
        val command =
            listOf(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Dboundary.compilerVersion=" + System.getProperty("boundary.compilerVersion"),
                "-classpath",
                System.getProperty("boundary.toolClasspath"),
                "gg.grounds.dialogue.tools.SupportedSignatureChecker",
                "--artifact",
                "core",
                CompilerFixtures.core.toString(),
                "--kotlin-output",
                "core",
                System.getProperty("boundary.coreKotlinOutput"),
                "--artifact",
                "fixture",
                jar(compiled.directory).toString(),
                "--$language-output",
                "fixture",
                compiled.directory.toString(),
            )
        val auditFile = compiled.directory.parent.resolve("audit.tsv")
        val actualCommand =
            command +
                contractArguments +
                if (audit) listOf("--audit", "all", auditFile.toString()) else emptyList()
        val process = ProcessBuilder(actualCommand).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        val exit = process.waitFor()
        return exit to
            (output + if (audit && Files.exists(auditFile)) Files.readString(auditFile) else "")
    }

    @Test
    fun optInDoesNotPermitAnUnsupportedPublicPropertySignature() {
        val (exit, output) =
            check(
                """
                package gg.grounds.dialogue.fixture
                import gg.grounds.dialogue.core.InternalDialogueApi
                import gg.grounds.dialogue.core.internal.SerialCommandQueue
                @OptIn(InternalDialogueApi::class)
                class Api(val queue: SerialCommandQueue)
                """
                    .trimIndent()
            )
        assertNotEquals(0, exit, output)
        assertTrue(output.contains("gg/grounds/dialogue/fixture/Api"), output)
        assertTrue(output.contains("SerialCommandQueue"), output)
        assertTrue(output.contains("SUPPORTED_SIGNATURE_LEAK"), output)
    }

    @Test
    fun realJavaPublicArrayGenericBoundIsChecked() {
        val (exit, output) =
            check(
                """
                package gg.grounds.dialogue.fixture;
                import gg.grounds.dialogue.core.internal.SerialCommandQueue;
                public class Api<T extends SerialCommandQueue> { public T[] queues; }
                """
                    .trimIndent(),
                "java",
            )
        assertNotEquals(0, exit, output)
        assertTrue(output.contains("gg/grounds/dialogue/fixture/Api"), output)
        assertTrue(output.contains("SerialCommandQueue"), output)
        assertTrue(output.contains("SUPPORTED_SIGNATURE_LEAK"), output)
    }

    @Test
    fun mixedInternalConstructorAndPrivateHelperStateKeepPublicConstructionSupported() {
        val (exit, output) =
            check(
                """
                package gg.grounds.dialogue.fixture
                import gg.grounds.dialogue.core.InternalDialogueApi
                import gg.grounds.dialogue.core.internal.SerialCommandQueue
                @OptIn(InternalDialogueApi::class)
                class Api internal constructor(private val queue: SerialCommandQueue?) {
                    constructor(value: String) : this(null)
                    fun value(): String = "supported"
                }
                """
                    .trimIndent()
            )
        assertEquals(0, exit, output)
        assertTrue(output.contains("SUPPORTED_SIGNATURES_OK"), output)
    }

    @Test
    fun parameterAnnotationClassValueCannotExposeAnUnsupportedType() {
        val (exit, output) =
            check(
                """
                package gg.grounds.dialogue.fixture;
                import java.lang.annotation.*;
                import gg.grounds.dialogue.core.internal.SerialCommandQueue;
                public class Api {
                    @Retention(RetentionPolicy.RUNTIME) @Target(ElementType.PARAMETER)
                    public @interface Tag { Class<?> value(); }
                    public void accept(@Tag(SerialCommandQueue.class) String value) {}
                }
                """
                    .trimIndent(),
                "java",
            )
        assertNotEquals(0, exit, output)
        assertTrue(output.contains("SerialCommandQueue"), output)
    }

    @Test
    fun annotationDefaultClassValueCannotExposeAnUnsupportedType() {
        val (exit, output) =
            check(
                """
                package gg.grounds.dialogue.fixture;
                import gg.grounds.dialogue.core.internal.SerialCommandQueue;
                public @interface Api { Class<?> value() default SerialCommandQueue.class; }
                """
                    .trimIndent(),
                "java",
            )
        assertNotEquals(0, exit, output)
        assertTrue(output.contains("SerialCommandQueue"), output)
    }

    @Test
    fun publicSourceJvmSyntheticFunctionIsStillChecked() {
        val (exit, output) =
            check(
                """
                @file:OptIn(gg.grounds.dialogue.core.InternalDialogueApi::class)
                package gg.grounds.dialogue.fixture
                import gg.grounds.dialogue.core.internal.SerialCommandQueue
                class Api { @JvmSynthetic fun expose(): SerialCommandQueue? = null }
                """
                    .trimIndent()
            )
        assertNotEquals(0, exit, output)
        assertTrue(output.contains("expose"), output)
        assertTrue(output.contains("SerialCommandQueue"), output)
    }

    @Test
    fun plausiblePrivateForwarderCannotHideAnAdditionalGenericSignatureLeak() {
        val (exit, output) =
            check(
                """
                @file:OptIn(gg.grounds.dialogue.core.InternalDialogueApi::class)
                package gg.grounds.dialogue.fixture
                import gg.grounds.dialogue.core.internal.SerialCommandQueue
                internal class Secret
                class Api { private fun finish(queue: SerialCommandQueue?) {} }
                """
                    .trimIndent(),
                change = { classes ->
                    val file = classes.resolve("gg/grounds/dialogue/fixture/Api.class")
                    val model = java.lang.classfile.ClassFile.of().parse(Files.readAllBytes(file))
                    val owner = java.lang.constant.ClassDesc.of("gg.grounds.dialogue.fixture.Api")
                    val target =
                        java.lang.constant.MethodTypeDesc.ofDescriptor(
                            "(Lgg/grounds/dialogue/core/internal/SerialCommandQueue;)V"
                        )
                    val descriptor =
                        java.lang.constant.MethodTypeDesc.ofDescriptor(
                            "(Lgg/grounds/dialogue/fixture/Api;Lgg/grounds/dialogue/core/internal/SerialCommandQueue;)V"
                        )
                    val bytes =
                        java.lang.classfile.ClassFile.of().build(owner) { builder ->
                            model.forEach { builder.with(it) }
                            builder.withMethod("forward", descriptor, 0x1009) { method ->
                                method.with(
                                    java.lang.classfile.attribute.SignatureAttribute.of(
                                        java.lang.classfile.MethodSignature.parseFrom(
                                            "<T:Lgg/grounds/dialogue/fixture/Secret;>(Lgg/grounds/dialogue/fixture/Api;Lgg/grounds/dialogue/core/internal/SerialCommandQueue;)V"
                                        )
                                    )
                                )
                                method.withCode { code ->
                                    code
                                        .aload(0)
                                        .aload(1)
                                        .invokespecial(owner, "finish", target)
                                        .return_()
                                }
                            }
                        }
                    Files.write(file, bytes)
                },
            )
        assertNotEquals(0, exit, output)
        assertTrue(output.contains("Secret"), output)
        assertTrue(output.contains("forward"), output)
    }

    private fun addGenericBound(classes: Path, ownerName: String, descriptor: String) {
        val file = classes.resolve(ownerName + ".class")
        val model = java.lang.classfile.ClassFile.of().parse(Files.readAllBytes(file))
        val candidate =
            model.methods().single {
                it.flags().flagsMask() and 8 != 0 && it.methodType().stringValue() == descriptor
            }
        val bytes =
            java.lang.classfile.ClassFile.of().build(model.thisClass().asSymbol()) { builder ->
                model.forEach { element ->
                    if (element === candidate) {
                        builder.withMethod(
                            candidate.methodName().stringValue(),
                            candidate.methodTypeSymbol(),
                            candidate.flags().flagsMask(),
                        ) { method ->
                            candidate.forEach { method.with(it) }
                            method.with(
                                java.lang.classfile.attribute.SignatureAttribute.of(
                                    java.lang.classfile.MethodSignature.parseFrom(
                                        "<T:Lgg/grounds/dialogue/fixture/Secret;>" + descriptor
                                    )
                                )
                            )
                        }
                    } else builder.with(element)
                }
            }
        Files.write(file, bytes)
    }

    @Test
    fun internalJvmStaticForwarderCannotHideAnAdditionalGenericBound() {
        val (exit, output) =
            check(
                """
                @file:OptIn(gg.grounds.dialogue.core.InternalDialogueApi::class)
                package gg.grounds.dialogue.fixture
                import gg.grounds.dialogue.core.internal.SerialCommandQueue
                internal class Secret
                class Api { companion object { @JvmStatic internal fun finish(queue: SerialCommandQueue?) {} } }
                """
                    .trimIndent(),
                change = { classes ->
                    addGenericBound(
                        classes,
                        "gg/grounds/dialogue/fixture/Api",
                        "(Lgg/grounds/dialogue/core/internal/SerialCommandQueue;)V",
                    )
                },
            )
        assertNotEquals(0, exit, output)
        assertTrue(output.contains("Secret"), output)
    }

    @Test
    fun privateNamedCompanionSingletonLoweringHasAnExactSourceRole() {
        val (exit, output) =
            check(
                """
                package gg.grounds.dialogue.fixture
                class Api {
                    private companion object Vault { fun value(): String = "ok" }
                    class Worker { fun value(): String = Api.value() }
                }
                """
                    .trimIndent()
            )
        assertEquals(0, exit, output)
    }

    @Test
    fun privateCompanionSingletonAccessorCannotAcquireAnExtraGenericBound() {
        val (exit, output) =
            check(
                """
                package gg.grounds.dialogue.fixture
                internal class Secret
                class Api {
                    private companion object Vault { fun value(): String = "ok" }
                    class Worker { fun value(): String = Api.value() }
                }
                """
                    .trimIndent(),
                change = { classes ->
                    addGenericBound(
                        classes,
                        "gg/grounds/dialogue/fixture/Api",
                        "()Lgg/grounds/dialogue/fixture/Api\$Vault;",
                    )
                },
            )
        assertNotEquals(0, exit, output)
        assertTrue(output.contains("Secret"), output)
    }

    @Test
    fun metadataDefaultDispatchClassifiesShortConstructorAndFunctionAsSupported() {
        val (exit, output) =
            check(
                """
                package gg.grounds.dialogue.fixture
                class Api @JvmOverloads constructor(val text: String, val count: Int = 2) {
                    @JvmOverloads fun result(text: String, times: Int = 2): String = text.repeat(times)
                }
                """
                    .trimIndent(),
                audit = true,
            )
        assertEquals(0, exit, output)
        val identities =
            listOf(
                "fixture:gg/grounds/dialogue/fixture/Api:method:<init>(Ljava/lang/String;)V",
                "fixture:gg/grounds/dialogue/fixture/Api:method:result(Ljava/lang/String;)Ljava/lang/String;",
            )
        for (identity in identities) {
            val line = output.lineSequence().singleOrNull { it.startsWith(identity + "\t") }
            assertTrue(
                line != null &&
                    line.contains("supported=true") &&
                    line.contains("verified @JvmOverloads"),
                identity + "\n" + output,
            )
        }
    }

    @Test
    fun aDifferentlyNamedAliasCannotBorrowAnInternalJvmStaticRole() {
        val source =
            """
            @file:OptIn(gg.grounds.dialogue.core.InternalDialogueApi::class)
            package gg.grounds.dialogue.fixture
            import gg.grounds.dialogue.core.internal.SerialCommandQueue
            class Api { companion object { @JvmStatic internal fun finish(queue: SerialCommandQueue?) {} } }
            """
                .trimIndent()
        val authentic = check(source)
        assertEquals(0, authentic.first, authentic.second)
        val (exit, output) =
            check(
                source,
                change = { classes ->
                    val file = classes.resolve("gg/grounds/dialogue/fixture/Api.class")
                    val model = java.lang.classfile.ClassFile.of().parse(Files.readAllBytes(file))
                    val target =
                        model.methods().single {
                            it.flags().flagsMask() and 8 != 0 &&
                                it.methodType().stringValue() ==
                                    "(Lgg/grounds/dialogue/core/internal/SerialCommandQueue;)V"
                        }
                    val bytes =
                        java.lang.classfile.ClassFile.of().build(model.thisClass().asSymbol()) {
                            builder ->
                            model.forEach { builder.with(it) }
                            builder.withMethod(
                                "differentAlias",
                                target.methodTypeSymbol(),
                                target.flags().flagsMask(),
                            ) { method ->
                                target.forEach { method.with(it) }
                            }
                        }
                    Files.write(file, bytes)
                },
            )
        assertNotEquals(0, exit, output)
        assertTrue(output.contains("differentAlias"), output)
        assertTrue(output.contains("SerialCommandQueue"), output)
    }

    @Test
    fun sourceOnlyAliasExpansionCannotHideAnUnsupportedType() {
        val (exit, output) =
            check(
                """
                @file:OptIn(gg.grounds.dialogue.core.InternalDialogueApi::class)
                package gg.grounds.dialogue.fixture
                typealias QueueList = List<gg.grounds.dialogue.core.internal.SerialCommandQueue>
                class Api
                """
                    .trimIndent()
            )
        assertNotEquals(0, exit, output)
        assertTrue(output.contains("typealias QueueList"), output)
        assertTrue(output.contains("SerialCommandQueue"), output)
    }

    @Test
    fun supportedAliasExpansionRemainsUsable() {
        val (exit, output) =
            check(
                """
                package gg.grounds.dialogue.fixture
                typealias Names = List<String>
                class Api { fun names(): Names = emptyList() }
                """
                    .trimIndent()
            )
        assertEquals(0, exit, output)
    }

    @Test
    fun enclosingInternalOwnerCannotBeHiddenByAPublicNestedClass() {
        val (exit, output) =
            check(
                """
                @file:Suppress("EXPOSED_FUNCTION_RETURN_TYPE")
                package gg.grounds.dialogue.fixture
                internal class HiddenOuter { class PublicNested }
                class Api { fun expose(): HiddenOuter.PublicNested? = null }
                """
                    .trimIndent()
            )
        assertNotEquals(0, exit, output)
        assertTrue(output.contains("HiddenOuter"), output)
        assertTrue(output.contains("PublicNested"), output)
    }

    @Test
    fun inheritedJavaGenericContractCannotSubstituteAnUnsupportedType() {
        val (exit, output) =
            check(
                """
                package gg.grounds.dialogue.fixture;
                class Secret {}
                public class Api {
                    public static class Base<T> { public T value() { return null; } }
                    public static class Child extends Base<Secret> {}
                }
                """
                    .trimIndent(),
                "java",
            )
        assertNotEquals(0, exit, output)
        assertTrue(output.contains("Child"), output)
        assertTrue(output.contains("Secret"), output)
    }

    private fun metadataChange(classes: Path, mode: String) {
        val file = classes.resolve("gg/grounds/dialogue/fixture/Api.class")
        val model = java.lang.classfile.ClassFile.of().parse(Files.readAllBytes(file))
        val bytes =
            java.lang.classfile.ClassFile.of().build(model.thisClass().asSymbol()) { builder ->
                model.forEach { element ->
                    if (
                        element is java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute
                    ) {
                        val changed =
                            element.annotations().mapNotNull { annotation ->
                                if (annotation.className().stringValue() != "Lkotlin/Metadata;")
                                    annotation
                                else if (mode == "missing") null
                                else
                                    java.lang.classfile.Annotation.of(
                                        annotation.className(),
                                        annotation.elements().map { field ->
                                            when {
                                                mode == "version" &&
                                                    field.name().stringValue() == "mv" ->
                                                    java.lang.classfile.AnnotationElement.ofArray(
                                                        "mv",
                                                        java.lang.classfile.AnnotationValue.ofInt(
                                                            99
                                                        ),
                                                        java.lang.classfile.AnnotationValue.ofInt(
                                                            0
                                                        ),
                                                        java.lang.classfile.AnnotationValue.ofInt(
                                                            0
                                                        ),
                                                    )
                                                mode == "corrupt" &&
                                                    field.name().stringValue() == "d1" ->
                                                    java.lang.classfile.AnnotationElement.ofArray(
                                                        "d1",
                                                        java.lang.classfile.AnnotationValue
                                                            .ofString("broken"),
                                                    )
                                                else -> field
                                            }
                                        },
                                    )
                            }
                        if (changed.isNotEmpty())
                            builder.with(
                                java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute.of(
                                    changed
                                )
                            )
                    } else builder.with(element)
                }
            }
        Files.write(file, bytes)
    }

    @Test
    fun missingKotlinMetadataNeverFallsBackToJavaVisibility() {
        val (exit, output) =
            check(
                "package gg.grounds.dialogue.fixture; class Api",
                change = { metadataChange(it, "missing") },
            )
        assertNotEquals(0, exit, output)
        assertTrue(output.contains("METADATA_REQUIRED"), output)
        assertTrue(output.contains("gg/grounds/dialogue/fixture/Api"), output)
    }

    @Test
    fun unsupportedMetadataVersionFailsWithTheExactOwner() {
        val (exit, output) =
            check(
                "package gg.grounds.dialogue.fixture; class Api",
                change = { metadataChange(it, "version") },
            )
        assertNotEquals(0, exit, output)
        assertTrue(output.contains("METADATA_UNREADABLE"), output)
        assertTrue(output.contains("gg/grounds/dialogue/fixture/Api"), output)
    }

    @Test
    fun corruptMetadataPayloadFailsWithTheExactOwner() {
        val (exit, output) =
            check(
                "package gg.grounds.dialogue.fixture; class Api",
                change = { metadataChange(it, "corrupt") },
            )
        assertNotEquals(0, exit, output)
        assertTrue(output.contains("METADATA_UNREADABLE"), output)
        assertTrue(output.contains("gg/grounds/dialogue/fixture/Api"), output)
    }

    @Test
    fun metadataOnlyTypeAnnotationCannotHideAnUnsupportedClassValue() {
        val (exit, output) =
            check(
                """
                package gg.grounds.dialogue.fixture
                import kotlin.reflect.KClass
                @Target(AnnotationTarget.TYPE)
                @Retention(AnnotationRetention.BINARY)
                annotation class Tag(val type: KClass<*>)
                internal class Secret
                class Api { fun echo(value: @Tag(Secret::class) String): String = value }
                """
                    .trimIndent(),
                change = { classes ->
                    val file = classes.resolve("gg/grounds/dialogue/fixture/Api.class")
                    val model = java.lang.classfile.ClassFile.of().parse(Files.readAllBytes(file))
                    val bytes =
                        java.lang.classfile.ClassFile.of().build(model.thisClass().asSymbol()) {
                            builder ->
                            model.forEach { element ->
                                if (element is java.lang.classfile.MethodModel) {
                                    builder.withMethod(
                                        element.methodName().stringValue(),
                                        element.methodTypeSymbol(),
                                        element.flags().flagsMask(),
                                    ) { method ->
                                        element.forEach { attribute ->
                                            if (
                                                attribute !is
                                                    java.lang.classfile.attribute.RuntimeVisibleTypeAnnotationsAttribute &&
                                                    attribute !is
                                                        java.lang.classfile.attribute.RuntimeInvisibleTypeAnnotationsAttribute
                                            )
                                                method.with(attribute)
                                        }
                                    }
                                } else builder.with(element)
                            }
                        }
                    Files.write(file, bytes)
                },
            )
        assertNotEquals(0, exit, output)
        assertTrue(output.contains("Secret"), output)
        assertTrue(output.contains("echo"), output)
    }

    @Test
    fun supportedContractAllowsCompiledAdditionsAndIgnoresArtifactDigestDrift() {
        val baseline = Files.createTempDirectory("source-contract").resolve("review.json")
        val source =
            """package gg.grounds.dialogue.fixture; class Api { fun value(text: String = "ok"): String = text }"""
        val captured =
            check(
                source,
                contractArguments = listOf("--capture-contract", "all", baseline.toString()),
            )
        assertEquals(0, captured.first, captured.second)
        assertTrue(Files.isRegularFile(baseline))
        val compared =
            check(
                source + "\nclass Extra",
                contractArguments = listOf("--compare-contract", "all", baseline.toString()),
            )
        assertEquals(0, compared.first, compared.second)
        assertTrue(compared.second.contains("SUPPORTED_SOURCE_CONTRACT_OK"), compared.second)
    }

    @Test
    fun contractRejectsCompiledSourceMutationsWithRetainedJvmDescriptors() {
        data class Mutation(val before: String, val after: String, val method: String)
        val cases =
            listOf(
                Mutation(
                    "@JvmName(\"stable\") fun old(text: String): String = text",
                    "@JvmName(\"stable\") fun renamed(text: String): String = text",
                    "stable(Ljava/lang/String;)Ljava/lang/String;",
                ),
                Mutation(
                    "@get:JvmName(\"stable\") val old: String get() = \"ok\"",
                    "@get:JvmName(\"stable\") val renamed: String get() = \"ok\"",
                    "stable()Ljava/lang/String;",
                ),
                Mutation(
                    "fun value(text: String): String = text",
                    "fun value(renamed: String): String = renamed",
                    "value(Ljava/lang/String;)Ljava/lang/String;",
                ),
                Mutation(
                    "fun value(): String = \"ok\"",
                    "fun value(): String? = null",
                    "value()Ljava/lang/String;",
                ),
                Mutation(
                    "fun value(items: List<String>): Int = items.size",
                    "fun value(items: List<Int>): Int = items.size",
                    "value(Ljava/util/List;)I",
                ),
                Mutation(
                    "fun <T: CharSequence> value(item: T): T = item",
                    "fun <T> value(item: T): T where T: CharSequence, T: java.io.Serializable = item",
                    "value(Ljava/lang/CharSequence;)Ljava/lang/CharSequence;",
                ),
                Mutation(
                    "class Api<out T> { fun value(): Int = 1 }",
                    "class Api<T> { fun value(): Int = 1 }",
                    "value()I",
                ),
                Mutation(
                    "class Api { var value: String = \"ok\" }",
                    "class Api { val value: String = \"ok\" }",
                    "getValue()Ljava/lang/String;",
                ),
                Mutation(
                    "fun value(text: String = \"ok\"): String = text",
                    "fun value(text: String): String = text",
                    "value(Ljava/lang/String;)Ljava/lang/String;",
                ),
                Mutation(
                    "operator fun String.invoke(): String = this",
                    "fun String.invoke(): String = this",
                    "invoke(Ljava/lang/String;)Ljava/lang/String;",
                ),
                Mutation(
                    "infix fun String.join(other: String): String = this + other",
                    "fun String.join(other: String): String = this + other",
                    "join(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
                ),
                Mutation(
                    "inline fun <reified T> value(): String = \"ok\"",
                    "inline fun <T> value(): String = \"ok\"",
                    "value()Ljava/lang/String;",
                ),
                Mutation(
                    "fun interface Api { fun value(): String }",
                    "interface Api { fun value(): String }",
                    "value()Ljava/lang/String;",
                ),
                Mutation(
                    "suspend fun value(): String = \"ok\"",
                    "fun value(next: kotlin.coroutines.Continuation<String>): Any? = \"ok\"",
                    "value(Lkotlin/coroutines/Continuation;)Ljava/lang/Object;",
                ),
                Mutation(
                    "inline fun value(action: () -> Unit) { action() }",
                    "fun value(action: () -> Unit) { action() }",
                    "value(Lkotlin/jvm/functions/Function0;)V",
                ),
                Mutation(
                    "inline fun value(noinline action: () -> Unit) { action() }",
                    "inline fun value(crossinline action: () -> Unit) { action() }",
                    "value(Lkotlin/jvm/functions/Function0;)V",
                ),
                Mutation(
                    "class Api { var value: String = \"ok\" }",
                    "class Api { var value: String = \"ok\"; private set }",
                    "getValue()Ljava/lang/String;",
                ),
                Mutation(
                    "fun List<String>.value(): Int = size",
                    "fun List<Int>.value(): Int = size",
                    "value(Ljava/util/List;)I",
                ),
                Mutation(
                    "@Deprecated(\"old\") fun value(): String = \"ok\"",
                    "@Deprecated(\"changed\") fun value(): String = \"ok\"",
                    "value()Ljava/lang/String;",
                ),
                Mutation(
                    "typealias Names = List<String>; fun value(): Int = 1",
                    "typealias Names = List<Int>; fun value(): Int = 1",
                    "value()I",
                ),
            )
        for ((number, mutation) in cases.withIndex()) {
            val baseline =
                Files.createTempDirectory("source-contract-$number").resolve("review.json")
            fun source(value: String) = "package gg.grounds.dialogue.fixture\n" + value
            fun assertMethod(classes: Path) {
                val methods =
                    Files.walk(classes).use { paths ->
                        paths
                            .filter { it.toString().endsWith(".class") }
                            .toList()
                            .flatMap { path ->
                                ClassFile.of().parse(Files.readAllBytes(path)).methods().map {
                                    it.methodName().stringValue() + it.methodType().stringValue()
                                }
                            }
                    }
                assertTrue(
                    mutation.method in methods,
                    "mutation=$number retained=${mutation.method} methods=$methods",
                )
            }
            val captured =
                check(
                    source(mutation.before),
                    change = ::assertMethod,
                    contractArguments = listOf("--capture-contract", "all", baseline.toString()),
                )
            assertEquals(0, captured.first, "mutation=$number " + captured.second)
            val compared =
                check(
                    source(mutation.after),
                    change = ::assertMethod,
                    contractArguments = listOf("--compare-contract", "all", baseline.toString()),
                )
            assertNotEquals(0, compared.first, "mutation=$number " + compared.second)
            assertTrue(
                compared.second.contains("SUPPORTED_SOURCE_CONTRACT_CHANGED") ||
                    compared.second.contains("SUPPORTED_SOURCE_CONTRACT_REMOVED"),
                "mutation=$number " + compared.second,
            )
        }
    }

    @Test
    fun failedValidationKeepsAuditButCannotCaptureContract() {
        val baseline = Files.createTempDirectory("source-contract-invalid").resolve("review.json")
        val result =
            check(
                """
                package gg.grounds.dialogue.fixture
                import gg.grounds.dialogue.core.internal.SerialCommandQueue
                import gg.grounds.dialogue.core.InternalDialogueApi
                @OptIn(InternalDialogueApi::class)
                class Api { fun leak(): SerialCommandQueue? = null }
                """
                    .trimIndent(),
                audit = true,
                contractArguments = listOf("--capture-contract", "all", baseline.toString()),
            )
        assertNotEquals(0, result.first)
        assertTrue(result.second.contains("supported=true"), result.second)
        assertTrue(!Files.exists(baseline), result.second)
    }

    @Test
    fun malformedClosedContractsAndDuplicateFieldsCannotPassComparison() {
        val compiled =
            CompilerFixtures.kotlin("package gg.grounds.dialogue.fixture; class Api", "Api")
        val index =
            SupportedSignatureChecker.Index(
                listOf(
                    SupportedSignatureChecker.Artifact(
                        "fixture",
                        jar(compiled.directory),
                        listOf(compiled.directory),
                        emptyList(),
                    )
                )
            )
        assertThrows(IllegalStateException::class.java) { index.contract() }
        assertTrue(index.check().isEmpty())
        assertThrows(IllegalStateException::class.java) { index.check() }
        val document = index.contract()
        val path = Files.createTempDirectory("source-contract-malformed").resolve("review.json")
        SupportedSourceContract.capture(document, path)
        val json = Files.readString(path)
        val mutants =
            listOf(
                json.replace("\"format\":1", "\"format\":2"),
                json.replace("\"format\":1", "\"format\":1,\"format\":1"),
                json.replace("\"format\":1", "\"format\":1,\"unknown\":true"),
                json.replace("[\"class\",", "[\"unrecognized\","),
                json.replace("[\"constructor\",", "[\"constructor\",true,"),
                json.replace(
                    "\"javaVersion\":",
                    "\"compilerVersion\":\"duplicate\",\"javaVersion\":",
                ),
                json.dropLast(3),
                json + "false",
                json.replace("\"format\":1", "\"format\":01"),
                json.replace("\"format\":1", "\"format\":1.0"),
                json.replace("false", "\"false\""),
            )
        for ((i, mutant) in mutants.withIndex()) {
            assertNotEquals(json, mutant, "mutation=$i must alter fixture")
            val invalid = path.parent.resolve("invalid-$i.json")
            Files.writeString(invalid, mutant)
            assertThrows(
                RuntimeException::class.java,
                { SupportedSourceContract.compare(document, invalid) },
                "mutation=$i",
            )
        }
        val duplicate = document.toMutableMap()
        duplicate["declarations"] =
            (document.getValue("declarations") as List<*>) +
                (document.getValue("declarations") as List<*>).first()
        assertThrows(RuntimeException::class.java) {
            SupportedSourceContract.capture(duplicate, path.parent.resolve("duplicate.json"))
        }
        assertTrue(SupportedSourceContract.compare(document, path).isEmpty())
        assertThrows(java.nio.file.FileAlreadyExistsException::class.java) {
            SupportedSourceContract.capture(document, path)
        }
        assertEquals(json, Files.readString(path))
    }

    @Test
    fun contractOptionsRejectWrongModulesAndRepeatedOrMixedOperations() {
        val path = Files.createTempDirectory("source-contract-cli").resolve("review.json")
        for (options in
            listOf(
                listOf("--capture-contract", "core", path.toString()),
                listOf("--compare-contract", "core", path.toString()),
                listOf(
                    "--capture-contract",
                    "all",
                    path.toString(),
                    "--compare-contract",
                    "all",
                    path.toString(),
                ),
                listOf(
                    "--capture-contract",
                    "all",
                    path.toString(),
                    "--capture-contract",
                    "all",
                    path.toString(),
                ),
            )) {
            val result =
                check("package gg.grounds.dialogue.fixture; class Api", contractArguments = options)
            assertNotEquals(0, result.first, result.second)
            assertTrue(!Files.exists(path), result.second)
        }
    }

    @Test
    fun positiveJavaOriginContractsAllowAdditionsAndRejectErasedGenericChanges() {
        val baseline = Files.createTempDirectory("source-contract-java").resolve("review.json")
        val source =
            "package gg.grounds.dialogue.fixture; public class Api { public java.util.List<String> value() { return null; } }"
        val captured =
            check(
                source,
                language = "java",
                contractArguments = listOf("--capture-contract", "all", baseline.toString()),
            )
        assertEquals(0, captured.first, captured.second)
        val additive =
            check(
                source.replace("return null; }", "return null; } public int extra() { return 1; }"),
                language = "java",
                contractArguments = listOf("--compare-contract", "all", baseline.toString()),
            )
        assertEquals(0, additive.first, additive.second)
        val changed =
            check(
                source.replace("List<String>", "List<Integer>"),
                language = "java",
                contractArguments = listOf("--compare-contract", "all", baseline.toString()),
            )
        assertNotEquals(0, changed.first, changed.second)
        assertTrue(changed.second.contains("SUPPORTED_SOURCE_CONTRACT_CHANGED"), changed.second)
    }

    @Test
    fun implementationBodiesAndExcludedDeclarationsDoNotChangeSupportedContracts() {
        val baseline = Files.createTempDirectory("source-contract-body").resolve("review.json")
        val source =
            """
            package gg.grounds.dialogue.fixture
            class Api {
                fun value(): String = run { "old" }
            }
            """
                .trimIndent()
        val captured =
            check(
                source,
                contractArguments = listOf("--capture-contract", "all", baseline.toString()),
            )
        assertEquals(0, captured.first, captured.second)
        val changed =
            source.replace("run { \"old\" }", "run {\n \"new\"\n }") +
                "\ninternal class Hidden\nprivate class Secret"
        val compared =
            check(
                changed,
                contractArguments = listOf("--compare-contract", "all", baseline.toString()),
            )
        assertEquals(0, compared.first, compared.second)
    }

    @Test
    fun nestedJavaVisibilityIsASemanticContract() {
        val baseline =
            Files.createTempDirectory("source-contract-java-nested").resolve("review.json")
        val source =
            "package gg.grounds.dialogue.fixture; public class Api { public static class Nested { private Nested() {} public static String value() { return \"ok\"; } } }"
        val captured =
            check(
                source,
                language = "java",
                contractArguments = listOf("--capture-contract", "all", baseline.toString()),
            )
        assertEquals(0, captured.first, captured.second)
        val changed =
            check(
                source.replace("public static class Nested", "protected static class Nested"),
                language = "java",
                contractArguments = listOf("--compare-contract", "all", baseline.toString()),
            )
        assertNotEquals(0, changed.first, changed.second)
        assertTrue(changed.second.contains("SUPPORTED_SOURCE_CONTRACT_CHANGED"), changed.second)
    }

    @Test
    fun jvmAnnotationRetentionIsASemanticContract() {
        val baseline = Files.createTempDirectory("source-contract-retention").resolve("review.json")
        val annotated = "package gg.grounds.dialogue.fixture; @Deprecated public class Api {}"
        val annotations = baseline.parent.resolve("annotations.json")
        assertEquals(
            0,
            check(
                    annotated,
                    language = "java",
                    contractArguments = listOf("--capture-contract", "all", annotations.toString()),
                )
                .first,
        )
        val moved =
            check(
                annotated,
                language = "java",
                change = { classes ->
                    val path = classes.resolve("gg/grounds/dialogue/fixture/Api.class")
                    val model = ClassFile.of().parse(Files.readAllBytes(path))
                    val bytes =
                        ClassFile.of().transformClass(model) { builder, element ->
                            if (
                                element
                                    is
                                    java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute
                            )
                                builder.with(
                                    java.lang.classfile.attribute
                                        .RuntimeInvisibleAnnotationsAttribute
                                        .of(element.annotations())
                                )
                            else builder.with(element)
                        }
                    Files.write(path, bytes)
                },
                contractArguments = listOf("--compare-contract", "all", annotations.toString()),
            )
        assertNotEquals(0, moved.first, moved.second)
        assertTrue(moved.second.contains("SUPPORTED_SOURCE_CONTRACT_CHANGED"), moved.second)
    }

    @Test
    fun compilerAssociatedInteropAndMultifileContractsUseTheBoundSourceOwners() {
        for (source in
            listOf(
                """
                package gg.grounds.dialogue.fixture
                class Api @JvmOverloads constructor(val text: String = "ok") {
                    companion object {
                        @JvmField val stable: String = "ok"
                        @JvmStatic @JvmOverloads fun value(text: String = "ok"): String = text
                    }
                }
                """
                    .trimIndent(),
                """
                @file:JvmName("ApiFacade")
                @file:JvmMultifileClass
                package gg.grounds.dialogue.fixture
                fun value(text: String = "ok"): String = text
                """
                    .trimIndent(),
            )) {
            val baseline =
                Files.createTempDirectory("source-contract-interop").resolve("review.json")
            val captured =
                check(
                    source,
                    contractArguments = listOf("--capture-contract", "all", baseline.toString()),
                )
            assertEquals(0, captured.first, captured.second)
            assertTrue(
                Files.readString(baseline).contains("\"interop\""),
                Files.readString(baseline),
            )
            val compared =
                check(
                    source,
                    contractArguments = listOf("--compare-contract", "all", baseline.toString()),
                )
            assertEquals(0, compared.first, compared.second)
        }
    }

    @Test
    fun additiveOverloadComparisonDoesNotHideActualCompilerAmbiguity() {
        val source =
            "package gg.grounds.dialogue.fixture; fun pick(text: String?): String = \"old\""
        val added = source + "; fun pick(text: Int?): String = \"new\""
        val baseline = Files.createTempDirectory("source-contract-overload").resolve("review.json")
        val captured =
            check(
                source,
                contractArguments = listOf("--capture-contract", "all", baseline.toString()),
            )
        assertEquals(0, captured.first, captured.second)
        val compared =
            check(
                added,
                contractArguments = listOf("--compare-contract", "all", baseline.toString()),
            )
        assertEquals(0, compared.first, compared.second)
        val client = "import gg.grounds.dialogue.fixture.*; val value = pick(null)"
        val beforeJar = CompilerFixtures.jar(CompilerFixtures.kotlin(source, "Api"))
        val afterJar = CompilerFixtures.jar(CompilerFixtures.kotlin(added, "Api"))
        assertEquals("OK", CompilerFixtures.kotlin(client, jars = listOf(beforeJar)).result)
        val ambiguous = CompilerFixtures.kotlin(client, jars = listOf(afterJar))
        assertNotEquals("OK", ambiguous.result)
        assertTrue(
            ambiguous.diagnostics.contains("OVERLOAD_RESOLUTION_AMBIGUITY"),
            ambiguous.diagnostics,
        )
    }

    @Test
    fun boundJvmNamesDistinguishAdditiveErasedGenericOverloads() {
        val baseline =
            Files.createTempDirectory("source-contract-jvm-overloads").resolve("review.json")
        val source =
            """
            package gg.grounds.dialogue.fixture
            @JvmName("ints") fun count(x: List<Int>): Int = x.size
            """
                .trimIndent()
        val captured =
            check(
                source,
                contractArguments = listOf("--capture-contract", "all", baseline.toString()),
            )
        assertEquals(0, captured.first, captured.second)
        val candidate = source + "\n@JvmName(\"strings\") fun count(x: List<String>): Int = x.size"
        val compared =
            check(
                candidate,
                contractArguments = listOf("--compare-contract", "all", baseline.toString()),
            )
        assertEquals(0, compared.first, compared.second)
    }

    private fun assertAuditAliasPreservesBaseline(symbolic: Boolean) {
        val baseline = Files.createTempDirectory("source-contract-alias").resolve("review.json")
        val source = "package gg.grounds.dialogue.fixture; class Api"
        val captured =
            check(
                source,
                contractArguments = listOf("--capture-contract", "all", baseline.toString()),
            )
        assertEquals(0, captured.first, captured.second)
        val original = Files.readAllBytes(baseline)
        val compared =
            check(
                source,
                audit = true,
                change = { classes ->
                    val alias = classes.parent.resolve("audit.tsv")
                    if (symbolic) Files.createSymbolicLink(alias, baseline)
                    else Files.createLink(alias, baseline)
                },
                contractArguments = listOf("--compare-contract", "all", baseline.toString()),
            )
        org.junit.jupiter.api.Assertions.assertArrayEquals(
            original,
            Files.readAllBytes(baseline),
            compared.second,
        )
        assertNotEquals(0, compared.first, compared.second)
        assertTrue(compared.second.contains("OUTPUT_INPUT_ALIAS"), compared.second)
    }

    @Test
    fun hardLinkedAuditCannotTruncateTheSelectedBaseline() =
        assertAuditAliasPreservesBaseline(false)

    @Test
    fun symlinkedAuditCannotTruncateTheSelectedBaseline() = assertAuditAliasPreservesBaseline(true)

    @Test
    fun artifactReplacementAfterValidationCannotAcquireTheValidatedIdentity() {
        val first =
            CompilerFixtures.kotlin(
                "package gg.grounds.dialogue.fixture; class Api { fun old(): Int = 1 }",
                "Api",
            )
        val second =
            CompilerFixtures.kotlin(
                "package gg.grounds.dialogue.fixture; class Api { fun changed(): Int = 2 }",
                "Api",
            )
        assertEquals("OK", first.result, first.diagnostics)
        assertEquals("OK", second.result, second.diagnostics)
        val firstJar = jar(first.directory)
        val secondJar = jar(second.directory)
        val index =
            SupportedSignatureChecker.Index(
                listOf(
                    SupportedSignatureChecker.Artifact(
                        "fixture",
                        firstJar,
                        listOf(first.directory),
                        emptyList(),
                    )
                )
            )
        assertTrue(index.check().isEmpty())
        Files.copy(secondJar, firstJar, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        val output = first.directory.parent.resolve("replaced-contract.json")
        val error =
            assertThrows(IllegalArgumentException::class.java) {
                SupportedSourceContract.capture(index.contract(), output)
            }
        assertTrue(error.message.orEmpty().contains("ARTIFACT_CHANGED"), error.message)
        assertTrue(!Files.exists(output))
    }

    @Test
    fun deepCompiledSupportedContractsRoundTripOrFailCaptureWithoutAFile() {
        fun roundTripOrRefuse(source: String, language: String): Boolean {
            val path = Files.createTempDirectory("source-contract-depth").resolve("review.json")
            val captured =
                check(
                    source,
                    language = language,
                    contractArguments = listOf("--capture-contract", "all", path.toString()),
                )
            if (captured.first == 0) {
                val compared =
                    check(
                        source,
                        language = language,
                        contractArguments = listOf("--compare-contract", "all", path.toString()),
                    )
                assertEquals(0, compared.first, compared.second)
                return false
            }
            assertTrue(captured.second.contains("CONTRACT_JSON_DEPTH"), captured.second)
            assertTrue(!Files.exists(path), captured.second)
            return true
        }
        val type = "List<".repeat(16) + "String" + ">".repeat(16)
        assertTrue(
            !roundTripOrRefuse(
                "package gg.grounds.dialogue.fixture; fun value(input: $type): $type = input",
                "kotlin",
            )
        )
        val depth = 42
        val declarations =
            (0 until depth).joinToString("\n") { index ->
                val valueType = if (index == depth - 1) "String" else "A${index + 1}"
                "public @interface A$index { $valueType value(); }"
            }
        val annotation =
            (0 until depth).joinToString("") { "@A$it(" } + "\"deep\"" + ")".repeat(depth)
        val source =
            "package gg.grounds.dialogue.fixture; public class Api {\n$declarations\n$annotation public String value() { return \"ok\"; } }"
        assertTrue(
            roundTripOrRefuse(source, "java"),
            "Real javac annotation fixture must cross the structural document bound",
        )
    }

    @Test
    fun malformedProvenanceIsRejectedWhileValidProvenanceRemainsNonsemantic() {
        val compiled =
            CompilerFixtures.kotlin("package gg.grounds.dialogue.fixture; class Api", "Api")
        assertEquals("OK", compiled.result, compiled.diagnostics)
        val index =
            SupportedSignatureChecker.Index(
                listOf(
                    SupportedSignatureChecker.Artifact(
                        "fixture",
                        jar(compiled.directory),
                        listOf(compiled.directory),
                        emptyList(),
                    )
                )
            )
        assertTrue(index.check().isEmpty())
        val document = index.contract()
        val path = Files.createTempDirectory("source-contract-provenance").resolve("review.json")
        SupportedSourceContract.capture(document, path)
        val json = Files.readString(path)
        val provenance = document.getValue("provenance") as Map<*, *>
        val observed = (provenance["metadataVersions"] as List<*>).single() as String
        val mutants =
            listOf(
                json.replace(
                    "\"compilerVersion\":\"${provenance["compilerVersion"]}\"",
                    "\"compilerVersion\":\"\"",
                ),
                json.replace(
                    "\"metadataReaderVersion\":\"${provenance["metadataReaderVersion"]}\"",
                    "\"metadataReaderVersion\":\"   \"",
                ),
                json.replace(
                    "\"javaVersion\":\"${provenance["javaVersion"]}\"",
                    "\"javaVersion\":\"\"",
                ),
                json.replace(
                    "\"metadataVersions\":[\"$observed\"]",
                    "\"metadataVersions\":[\"$observed\",\"$observed\"]",
                ),
                json.replace("\"metadataVersions\":[\"$observed\"]", "\"metadataVersions\":[\"\"]"),
                json.replace("\"file\":\"fixture.jar\"", "\"file\":\"\""),
                json
                    .replace("\"module\":\"fixture\"", "\"module\":\"\"")
                    .replace("[\"fixture\",", "[\"\","),
            )
        for ((number, mutant) in mutants.withIndex()) {
            assertNotEquals(json, mutant, "mutation=$number")
            val invalid = path.parent.resolve("invalid-$number.json")
            Files.writeString(invalid, mutant)
            assertThrows(
                IllegalArgumentException::class.java,
                { SupportedSourceContract.compare(document, invalid) },
                "mutation=$number",
            )
        }
        val changed = document.toMutableMap()
        val changedProvenance =
            provenance.entries.associate { it.key as String to it.value }.toMutableMap()
        changedProvenance["compilerVersion"] = "next-compiler"
        changedProvenance["metadataReaderVersion"] = "next-reader"
        changedProvenance["javaVersion"] = "26.0.0"
        changedProvenance["metadataVersions"] = listOf("next-metadata")
        changedProvenance["artifacts"] =
            (provenance["artifacts"] as List<*>).map { artifact ->
                (artifact as Map<*, *>)
                    .entries
                    .associate { it.key as String to it.value }
                    .toMutableMap()
                    .apply {
                        this["file"] = "next.jar"
                        this["sha256"] = "0".repeat(64)
                    }
            }
        changed["provenance"] = changedProvenance
        assertTrue(SupportedSourceContract.compare(changed, path).isEmpty())
        for (field in listOf("compilerVersion", "metadataReaderVersion", "javaVersion")) {
            val invalidDocument = document.toMutableMap()
            invalidDocument["provenance"] =
                provenance.entries
                    .associate { it.key as String to it.value }
                    .toMutableMap()
                    .apply { this[field] = " " }
            val invalidOutput = path.parent.resolve("capture-$field.json")
            assertThrows(IllegalArgumentException::class.java) {
                SupportedSourceContract.capture(invalidDocument, invalidOutput)
            }
            assertTrue(!Files.exists(invalidOutput))
        }
    }

    @Test
    fun javaOnlyContractAllowsNoObservedKotlinMetadataVersions() {
        val compiled =
            CompilerFixtures.java("package gg.grounds.dialogue.fixture; public class Api {}", "Api")
        assertEquals("OK", compiled.result, compiled.diagnostics)
        val index =
            SupportedSignatureChecker.Index(
                listOf(
                    SupportedSignatureChecker.Artifact(
                        "fixture",
                        jar(compiled.directory),
                        emptyList(),
                        listOf(compiled.directory),
                    )
                )
            )
        assertTrue(index.check().isEmpty())
        val document = index.contract()
        val provenance = document["provenance"] as Map<*, *>
        assertEquals(emptyList<String>(), provenance["metadataVersions"])
        val path = Files.createTempDirectory("source-contract-java-only").resolve("review.json")
        SupportedSourceContract.capture(document, path)
        assertTrue(SupportedSourceContract.compare(document, path).isEmpty())
    }
}
