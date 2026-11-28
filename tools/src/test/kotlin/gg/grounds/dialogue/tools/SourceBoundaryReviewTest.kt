package gg.grounds.dialogue.tools

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SourceBoundaryReviewTest {
    private fun compileFiles(sources: Map<String, String>, java: Path? = null): Path {
        val folder = Files.createTempDirectory("dialogue-source-boundary")
        val files = sources.map { (name, source) ->
            folder.resolve(name).also { Files.writeString(it, source) }
        }
        val classes = folder.resolve("kotlin")
        val output = ByteArrayOutputStream()
        val jars = listOfNotNull(CompilerFixtures.core, CompilerFixtures.stdlib, java)
        val args =
            listOf(
                "-no-stdlib",
                "-no-reflect",
                "-jvm-target",
                "25",
                "-classpath",
                jars.joinToString(File.pathSeparator),
                "-d",
                classes.toString(),
            ) + files.map(Path::toString)
        val result = K2JVMCompiler().exec(PrintStream(output), *args.toTypedArray())
        assertEquals("OK", result.name, output.toString())
        return classes
    }

    private fun check(
        classes: Path,
        javaClasses: Path? = null,
        extra: Path? = null,
    ): Pair<Int, String> {
        fun jar(directory: Path, roots: List<Path>): Path {
            val path = directory.resolve("fixture.jar")
            JarOutputStream(Files.newOutputStream(path)).use { out ->
                roots.forEach { root ->
                    Files.walk(root).use { files ->
                        files.filter(Files::isRegularFile).sorted().forEach { file ->
                            out.putNextEntry(
                                JarEntry(root.relativize(file).toString().replace('\\', '/'))
                            )
                            Files.copy(file, out)
                            out.closeEntry()
                        }
                    }
                }
            }
            return path
        }
        val args =
            mutableListOf(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp",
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
                jar(classes.parent, listOfNotNull(classes, javaClasses)).toString(),
                "--kotlin-output",
                "fixture",
                classes.toString(),
            )
        javaClasses?.let { args += listOf("--java-output", "fixture", it.toString()) }
        extra?.let {
            args +=
                listOf(
                    "--artifact",
                    "other",
                    jar(it.parent, listOf(it)).toString(),
                    "--kotlin-output",
                    "other",
                    it.toString(),
                )
        }
        val process = ProcessBuilder(args).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        return process.waitFor() to output
    }

    @Test
    fun sourcePropertyAnnotationChecksInterfaceAndClassDeclarations() {
        for (declaration in
            listOf(
                "interface Api { @Tag(Secret::class) val value: String }",
                "class Api { @Tag(Secret::class) val value: String = \"ok\" }",
            )) {
            val source =
                """
                package gg.grounds.dialogue.fixture
                import kotlin.reflect.KClass
                @Target(AnnotationTarget.PROPERTY)
                @Retention(AnnotationRetention.BINARY)
                annotation class Tag(val type: KClass<*>)
                internal class Secret
                $declaration
            """
                    .trimIndent()
            val result = check(compileFiles(mapOf("Api.kt" to source)))
            assertNotEquals(0, result.first, result.second)
            assertTrue(
                result.second.contains("Secret") && result.second.contains("value"),
                result.second,
            )
            val internal =
                check(
                    compileFiles(
                        mapOf(
                            "Api.kt" to
                                source
                                    .replace("val value", "internal val value")
                                    .replace("interface Api", "class Api")
                                    .replace(
                                        "internal val value: String }",
                                        "internal val value: String = \"ok\" }",
                                    )
                        )
                    )
                )
            assertEquals(0, internal.first, internal.second)
        }
    }

    @Test
    fun genericReceiverAndPrivatePropertyAnnotationCarriersRemainSupported() {
        val source =
            """
            package gg.grounds.dialogue.fixture
            import kotlin.reflect.KClass
            @Target(AnnotationTarget.PROPERTY) @Retention(AnnotationRetention.BINARY)
            annotation class Tag(val type: KClass<*>)
            internal class Secret
            @Tag(String::class) val <T> List<T>.value: String get() = "ok"
            class Api { @Tag(Secret::class) private val value: String = "private" }
            """
                .trimIndent()
        val result = check(compileFiles(mapOf("Api.kt" to source)))
        assertEquals(0, result.first, result.second)
    }

    @Test
    fun annotatedAliasCarrierUsesActualAliasVisibility() {
        for (visibility in listOf("public", "internal")) {
            val source =
                """
                package gg.grounds.dialogue.fixture
                import kotlin.reflect.KClass
                @Target(AnnotationTarget.TYPEALIAS)
                @Retention(AnnotationRetention.BINARY)
                annotation class Tag(val type: KClass<*>)
                internal class Secret
                @Tag(Secret::class) $visibility typealias PublicName = String
            """
                    .trimIndent()
            val result = check(compileFiles(mapOf("Api.kt" to source)))
            if (visibility == "public") {
                assertNotEquals(0, result.first, result.second)
                assertTrue(result.second.contains("Secret"), result.second)
            } else assertEquals(0, result.first, result.second)
        }
    }

    @Test
    fun internalAliasAnnotationCarrierCannotAcquireAnUnsupportedGenericBound() {
        val source =
            """
            package gg.grounds.dialogue.fixture
            import kotlin.reflect.KClass
            @Target(AnnotationTarget.TYPEALIAS) @Retention(AnnotationRetention.BINARY)
            annotation class Tag(val type: KClass<*>)
            internal class Secret
            @Tag(Secret::class) internal typealias PublicName = String
            """
                .trimIndent()
        val classes = compileFiles(mapOf("Api.kt" to source))
        val authentic = check(classes)
        assertEquals(0, authentic.first, authentic.second)
        val file = classes.resolve("gg/grounds/dialogue/fixture/ApiKt.class")
        val model = java.lang.classfile.ClassFile.of().parse(Files.readAllBytes(file))
        val mutated =
            java.lang.classfile.ClassFile.of().build(model.thisClass().asSymbol()) { builder ->
                model.forEach { element ->
                    if (element is java.lang.classfile.MethodModel)
                        builder.withMethod(
                            element.methodName(),
                            element.methodType(),
                            element.flags().flagsMask(),
                        ) { method ->
                            element.forEach { method.with(it) }
                            method.with(
                                java.lang.classfile.attribute.SignatureAttribute.of(
                                    java.lang.classfile.MethodSignature.parseFrom(
                                        "<T:Lgg/grounds/dialogue/fixture/Secret;>()V"
                                    )
                                )
                            )
                        }
                    else builder.with(element)
                }
            }
        Files.write(file, mutated)
        val invalid = check(classes)
        assertNotEquals(0, invalid.first, invalid.second)
        assertTrue(invalid.second.contains("ANNOTATION_CARRIER"), invalid.second)
    }

    @Test
    fun javaNestedSourceIdentityPreservesEffectiveOuterVisibility() {
        for (visibility in listOf("public", "")) {
            val java =
                CompilerFixtures.java(
                    "package gg.grounds.dialogue.fixture; $visibility class Outer { public static final class PublicNested {} }",
                    "Outer",
                )
            assertEquals("OK", java.result, java.diagnostics)
            val kotlin =
                compileFiles(
                    mapOf(
                        "Api.kt" to
                            "package gg.grounds.dialogue.fixture; @Suppress(\"EXPOSED_FUNCTION_RETURN_TYPE\", \"EXPOSED_PARAMETER_TYPE\") class Api { fun echo(value: Outer.PublicNested): Outer.PublicNested = value }"
                    ),
                    java.directory,
                )
            val result = check(kotlin, java.directory)
            if (visibility == "public") assertEquals(0, result.first, result.second)
            else {
                assertNotEquals(0, result.first, result.second)
                assertTrue(result.second.contains("Outer"), result.second)
            }
        }
    }

    private fun multifile(): Path =
        compileFiles(
            mapOf(
                "Values.kt" to
                    "@file:JvmMultifileClass\n@file:JvmName(\"Facade\")\npackage gg.grounds.dialogue.fixture\nfun value() = \"ok\"",
                "Aliases.kt" to
                    "@file:JvmMultifileClass\n@file:JvmName(\"Facade\")\npackage gg.grounds.dialogue.fixture\ntypealias Name = String",
            )
        )

    @Test
    fun multifileFacadeRequiresEveryAliasPartInTheSameArtifact() {
        val classes = multifile()
        val good = check(classes)
        assertEquals(0, good.first, good.second)
        val alias = classes.resolve("gg/grounds/dialogue/fixture/Facade__AliasesKt.class")
        val bytes = Files.readAllBytes(alias)
        Files.delete(alias)
        val missing = check(classes)
        assertNotEquals(0, missing.first, missing.second)
        assertTrue(
            missing.second.contains("MULTIFILE") && missing.second.contains("Aliases"),
            missing.second,
        )
        val other = Files.createTempDirectory("dialogue-other-part").resolve("classes")
        val moved = other.resolve("gg/grounds/dialogue/fixture/Facade__AliasesKt.class")
        Files.createDirectories(moved.parent)
        Files.write(moved, bytes)
        val cross = check(classes, extra = other)
        assertNotEquals(0, cross.first, cross.second)
        assertTrue(cross.second.contains("MULTIFILE"), cross.second)
    }

    private fun rewriteMetadataStrings(file: Path, field: String, values: List<String>) {
        val model = java.lang.classfile.ClassFile.of().parse(Files.readAllBytes(file))
        val changed =
            java.lang.classfile.ClassFile.of().build(model.thisClass().asSymbol()) { builder ->
                model.forEach { element ->
                    if (
                        element is java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute
                    ) {
                        builder.with(
                            java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute.of(
                                element.annotations().map { annotation ->
                                    if (annotation.className().stringValue() != "Lkotlin/Metadata;")
                                        annotation
                                    else
                                        java.lang.classfile.Annotation.of(
                                            annotation.className(),
                                            annotation.elements().map { entry ->
                                                if (entry.name().stringValue() != field) entry
                                                else if (field == "xs")
                                                    java.lang.classfile.AnnotationElement.ofString(
                                                        field,
                                                        values.single(),
                                                    )
                                                else
                                                    java.lang.classfile.AnnotationElement.ofArray(
                                                        field,
                                                        *values
                                                            .map {
                                                                java.lang.classfile.AnnotationValue
                                                                    .ofString(it)
                                                            }
                                                            .toTypedArray(),
                                                    )
                                            },
                                        )
                                }
                            )
                        )
                    } else builder.with(element)
                }
            }
        Files.write(file, changed)
    }

    @Test
    fun multifileFacadeRejectsDuplicatePartsAndWrongBackReferences() {
        for (mode in listOf("duplicate", "backref")) {
            val classes = multifile()
            val prefix = "gg/grounds/dialogue/fixture/"
            if (mode == "duplicate")
                rewriteMetadataStrings(
                    classes.resolve(prefix + "Facade.class"),
                    "d1",
                    listOf(
                        prefix + "Facade__ValuesKt",
                        prefix + "Facade__ValuesKt",
                        prefix + "Facade__AliasesKt",
                    ),
                )
            else
                rewriteMetadataStrings(
                    classes.resolve(prefix + "Facade__AliasesKt.class"),
                    "xs",
                    listOf(prefix + "OtherFacade"),
                )
            val result = check(classes)
            assertNotEquals(0, result.first, result.second)
            assertTrue(result.second.contains("MULTIFILE"), result.second)
        }
    }

    @Test
    fun companionForwarderMustUseTheTargetsActualInvocationKind() {
        val classes =
            compileFiles(
                mapOf(
                    "Api.kt" to
                        "package gg.grounds.dialogue.fixture; internal class Secret; class Api { companion object { @JvmStatic internal fun getThing(): Secret? = null } }"
                )
            )
        val authentic = check(classes)
        assertEquals(0, authentic.first, authentic.second)
        val file = classes.resolve("gg/grounds/dialogue/fixture/Api.class")
        val model = java.lang.classfile.ClassFile.of().parse(Files.readAllBytes(file))
        var changed = 0
        val mutated =
            java.lang.classfile.ClassFile.of().build(model.thisClass().asSymbol()) { builder ->
                model.forEach { element ->
                    if (
                        element is java.lang.classfile.MethodModel &&
                            element.flags().flagsMask() and 8 != 0
                    ) {
                        builder.withMethod(
                            element.methodName(),
                            element.methodType(),
                            element.flags().flagsMask(),
                        ) { method ->
                            element.forEach { attribute ->
                                if (attribute !is java.lang.classfile.CodeModel)
                                    method.with(attribute)
                            }
                            method.withCode { code ->
                                element.code().orElseThrow().forEach { instruction ->
                                    if (
                                        instruction is
                                            java.lang.classfile.instruction.InvokeInstruction &&
                                            instruction.opcode() ==
                                                java.lang.classfile.Opcode.INVOKEVIRTUAL
                                    ) {
                                        code.with(
                                            java.lang.classfile.instruction.InvokeInstruction.of(
                                                java.lang.classfile.Opcode.INVOKESTATIC,
                                                instruction.method(),
                                            )
                                        )
                                        changed++
                                    } else code.with(instruction)
                                }
                            }
                        }
                    } else builder.with(element)
                }
            }
        assertEquals(1, changed)
        Files.write(file, mutated)
        val invalid = check(classes)
        assertNotEquals(0, invalid.first, invalid.second)
        assertTrue(invalid.second.contains("Secret"), invalid.second)
    }
}
