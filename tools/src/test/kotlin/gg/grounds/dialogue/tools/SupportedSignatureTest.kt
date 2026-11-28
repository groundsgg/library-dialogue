package gg.grounds.dialogue.tools

import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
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
    ): Pair<Int, String> {
        val compiled =
            if (language == "kotlin") CompilerFixtures.kotlin(source, "Api")
            else CompilerFixtures.java(source, "Api")
        assertEquals("OK", compiled.result, compiled.diagnostics)
        change(compiled.directory)
        val command =
            listOf(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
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
            command + if (audit) listOf("--audit", "all", auditFile.toString()) else emptyList()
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
}
