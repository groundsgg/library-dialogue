package gg.grounds.dialogue.tools

import gg.grounds.dialogue.tools.SupportedSignatureChecker.Artifact
import gg.grounds.dialogue.tools.SupportedSignatureChecker.Declaration
import gg.grounds.dialogue.tools.SupportedSignatureChecker.Key
import gg.grounds.dialogue.tools.SupportedSignatureChecker.Owner
import java.lang.classfile.Annotation
import java.lang.classfile.AnnotationValue
import java.lang.classfile.AttributedElement
import java.lang.classfile.Attributes
import java.lang.classfile.ClassModel
import java.lang.classfile.FieldModel
import java.lang.classfile.MethodModel
import java.lang.classfile.TypeAnnotation
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import kotlin.metadata.*
import kotlin.metadata.jvm.*

/** A closed, conservative source contract over Index's already validated compiler associations. */
@Suppress("DEPRECATION", "DEPRECATION_ERROR")
@OptIn(
    ExperimentalAnnotationsInMetadata::class,
    ExperimentalContextReceivers::class,
    kotlin.ExperimentalContextParameters::class,
    kotlin.contracts.ExperimentalContracts::class,
)
internal object SupportedSourceContract {
    private const val FORMAT = 1L
    private const val POLICY = "supported-kotlin-source-v1"
    private const val MAX_BYTES = 32L * 1024 * 1024
    private const val MAX_DEPTH = 128

    fun create(
        artifacts: List<Artifact>,
        artifactDigests: Map<String, String>,
        owners: Collection<Owner>,
        supportedOwners: Set<String>,
        declarations: Map<Key, Declaration>,
        supportedAliases: Set<String>,
        interop: Map<Key, Declaration>,
    ): Map<String, Any?> {
        val records = arrayListOf<Map<String, Any?>>()
        fun add(
            owner: Owner,
            kind: String,
            name: String,
            signature: List<String>,
            bindings: List<Key>,
            contract: Any?,
        ) {
            val id =
                listOf(
                    owner.artifact.module,
                    owner.kmClass?.name ?: owner.name,
                    kind,
                    name,
                    signature,
                )
            records.add(
                obj(
                    "id" to id,
                    "jvm" to
                        bindings
                            .sortedBy { it.toString() }
                            .map { key ->
                                val physical = owners.single { it.name == key.owner }
                                val member: AttributedElement =
                                    if (key.kind == "method")
                                        physical.model.methods().single {
                                            it.methodName().stringValue() == key.name &&
                                                it.methodType().stringValue() == key.descriptor
                                        }
                                    else
                                        physical.model.fields().single {
                                            it.fieldName().stringValue() == key.name &&
                                                it.fieldType().stringValue() == key.descriptor
                                        }
                                jvm(key, member)
                            },
                    "contract" to contract,
                )
            )
        }
        fun bound(owner: Owner, kind: String, name: String, descriptor: String): List<Key> {
            val values =
                declarations.values.filter {
                    it.sourceOwner == owner.name &&
                        it.key.module == owner.artifact.module &&
                        it.key.kind == kind &&
                        it.key.name == name &&
                        it.key.descriptor == descriptor
                }
            require(values.size == 1) {
                "CONTRACT_ASSOCIATION_INVALID owner=${owner.name} member=$name$descriptor matches=${values.size}"
            }
            return values.filter { it.supported }.map { it.key }
        }
        fun scope(owner: Owner, local: List<KmTypeParameter>): Map<Int, String> {
            val result = linkedMapOf<Int, String>()
            // Outer parameter references are scoped by their actual declaring source owner.
            val chain =
                generateSequence(owner.name) { name ->
                        name.substringBeforeLast('$', "").takeIf { it.isNotEmpty() }
                    }
                    .toList()
                    .asReversed()
            chain.forEach { name ->
                owners
                    .singleOrNull { it.name == name }
                    ?.kmClass
                    ?.let { km ->
                        km.typeParameters.forEachIndexed { i, parameter ->
                            result[parameter.id] = "${km.name}#$i"
                        }
                    }
            }
            local.forEachIndexed { i, parameter -> result[parameter.id] = "local#$i" }
            return result
        }
        owners
            .filter { it.name in supportedOwners }
            .forEach { owner ->
                if (owner.java) {
                    add(
                        owner,
                        "java-class",
                        owner.name,
                        emptyList(),
                        emptyList(),
                        node("java-class", header(owner.model)),
                    )
                    owner.model
                        .methods()
                        .filter { it.flags().flagsMask() and 5 != 0 }
                        .forEach { method ->
                            val key =
                                Key(
                                    owner.artifact.module,
                                    owner.name,
                                    "method",
                                    method.methodName().stringValue(),
                                    method.methodType().stringValue(),
                                )
                            add(
                                owner,
                                "java-method",
                                key.name,
                                listOf(key.name, key.descriptor),
                                listOf(key),
                                node("java-member"),
                            )
                        }
                    owner.model
                        .fields()
                        .filter { it.flags().flagsMask() and 5 != 0 }
                        .forEach { field ->
                            val key =
                                Key(
                                    owner.artifact.module,
                                    owner.name,
                                    "field",
                                    field.fieldName().stringValue(),
                                    field.fieldType().stringValue(),
                                )
                            add(
                                owner,
                                "java-field",
                                key.name,
                                listOf(key.name, key.descriptor),
                                listOf(key),
                                node("java-member"),
                            )
                        }
                    return@forEach
                }
                val container = owner.container ?: return@forEach
                owner.kmClass?.let { km ->
                    require(km.compilerPluginMetadata.isEmpty()) {
                        "CONTRACT_PLUGIN_METADATA_UNSUPPORTED owner=${owner.name}"
                    }
                    val s = scope(owner, emptyList())
                    add(
                        owner,
                        "class",
                        km.name,
                        emptyList(),
                        emptyList(),
                        node(
                            "class",
                            km.visibility.name,
                            km.modality.name,
                            km.kind.name,
                            flags(
                                "inner" to km.isInner,
                                "data" to km.isData,
                                "external" to km.isExternal,
                                "expect" to km.isExpect,
                                "value" to km.isValue,
                                "fun-interface" to km.isFunInterface,
                            ),
                            parameters(km.typeParameters, s),
                            km.supertypes.map { type(it, s) },
                            km.contextReceiverTypes.map { type(it, s) },
                            km.inlineClassUnderlyingPropertyName,
                            km.inlineClassUnderlyingType?.let { type(it, s) },
                            anns(km.annotations),
                            requirements(km.versionRequirements),
                            header(owner.model),
                        ),
                    )
                    km.kmEnumEntries.forEach { entry ->
                        add(
                            owner,
                            "enum-entry",
                            entry.name,
                            emptyList(),
                            emptyList(),
                            node("enum-entry", anns(entry.annotations)),
                        )
                    }
                    km.constructors
                        .filter { it.visibility in setOf(Visibility.PUBLIC, Visibility.PROTECTED) }
                        .forEach { c ->
                            require(c.compilerPluginMetadata.isEmpty()) {
                                "CONTRACT_PLUGIN_METADATA_UNSUPPORTED owner=${owner.name}"
                            }
                            val keys =
                                if (km.kind == ClassKind.ANNOTATION_CLASS) emptyList()
                                else
                                    c.signature
                                        ?.let { bound(owner, "method", it.name, it.descriptor) }
                                        .orEmpty()
                            require(keys.isNotEmpty() || km.kind == ClassKind.ANNOTATION_CLASS) {
                                "CONTRACT_CONSTRUCTOR_ASSOCIATION_MISSING owner=${owner.name}"
                            }
                            add(
                                owner,
                                "constructor",
                                "<init>",
                                c.signature?.let { listOf(it.name, it.descriptor) }
                                    ?: listOf(
                                        "<init>",
                                        canonical(c.valueParameters.map { type(it.type, s) }),
                                    ),
                                keys,
                                node(
                                    "constructor",
                                    c.visibility.name,
                                    flags(
                                        "secondary" to c.isSecondary,
                                        "unstable-names" to c.hasNonStableParameterNames,
                                    ),
                                    c.valueParameters.map { parameter(it, s) },
                                    anns(c.annotations),
                                    requirements(c.versionRequirements),
                                ),
                            )
                        }
                }
                container.functions.forEach { f ->
                    val signature =
                        f.signature
                            ?: error(
                                "CONTRACT_FUNCTION_ASSOCIATION_MISSING ${owner.name}:${f.name}"
                            )
                    val keys = bound(owner, "method", signature.name, signature.descriptor)
                    if (keys.isEmpty()) return@forEach
                    require(f.compilerPluginMetadata.isEmpty() && f.contract == null) {
                        "CONTRACT_FUNCTION_METADATA_UNSUPPORTED ${owner.name}:${f.name}"
                    }
                    val s = scope(owner, f.typeParameters)
                    add(
                        owner,
                        "function",
                        f.name,
                        listOf(signature.name, signature.descriptor),
                        keys,
                        node(
                            "function",
                            f.visibility.name,
                            f.modality.name,
                            flags(
                                "operator" to f.isOperator,
                                "infix" to f.isInfix,
                                "inline" to f.isInline,
                                "tailrec" to f.isTailrec,
                                "external" to f.isExternal,
                                "suspend" to f.isSuspend,
                                "expect" to f.isExpect,
                                "unstable-names" to f.hasNonStableParameterNames,
                            ),
                            parameters(f.typeParameters, s),
                            f.receiverParameterType?.let { type(it, s) },
                            anns(f.extensionReceiverParameterAnnotations),
                            f.contextParameters.map { parameter(it, s) },
                            f.contextReceiverTypes.map { type(it, s) },
                            f.valueParameters.map { parameter(it, s) },
                            type(f.returnType, s),
                            anns(f.annotations),
                            requirements(f.versionRequirements),
                        ),
                    )
                }
                container.properties.forEach { p ->
                    val keys =
                        (p.getterSignature
                            ?.let { bound(owner, "method", it.name, it.descriptor) }
                            .orEmpty() +
                            p.setterSignature
                                ?.let { bound(owner, "method", it.name, it.descriptor) }
                                .orEmpty() +
                            p.fieldSignature
                                ?.let { bound(owner, "field", it.name, it.descriptor) }
                                .orEmpty())
                    if (keys.isEmpty()) return@forEach
                    require(p.compilerPluginMetadata.isEmpty()) {
                        "CONTRACT_PLUGIN_METADATA_UNSUPPORTED owner=${owner.name}"
                    }
                    val s = scope(owner, p.typeParameters)
                    fun accessor(
                        a: KmPropertyAccessorAttributes?,
                        signature: JvmMethodSignature?,
                    ): Any? =
                        a?.takeIf {
                                signature != null &&
                                    keys.any { k ->
                                        k.kind == "method" &&
                                            k.name == signature.name &&
                                            k.descriptor == signature.descriptor
                                    }
                            }
                            ?.let {
                                node(
                                    "accessor",
                                    it.visibility.name,
                                    it.modality.name,
                                    flags("inline" to it.isInline, "external" to it.isExternal),
                                    anns(it.annotations),
                                )
                            }
                    add(
                        owner,
                        "property",
                        p.name,
                        listOf(canonical(p.receiverParameterType?.let { type(it, s) })),
                        keys,
                        node(
                            "property",
                            p.visibility.name,
                            p.modality.name,
                            flags(
                                "var" to p.isVar,
                                "const" to p.isConst,
                                "lateinit" to p.isLateinit,
                                "external" to p.isExternal,
                                "expect" to p.isExpect,
                            ),
                            parameters(p.typeParameters, s),
                            p.receiverParameterType?.let { type(it, s) },
                            anns(p.extensionReceiverParameterAnnotations),
                            p.contextParameters.map { parameter(it, s) },
                            p.contextReceiverTypes.map { type(it, s) },
                            type(p.returnType, s),
                            accessor(p.getter, p.getterSignature),
                            accessor(p.setter, p.setterSignature),
                            p.setterParameter
                                ?.takeIf {
                                    p.setterSignature?.let { sg ->
                                        keys.any {
                                            it.name == sg.name && it.descriptor == sg.descriptor
                                        }
                                    } == true
                                }
                                ?.let { parameter(it, s) },
                            anns(p.annotations),
                            anns(p.backingFieldAnnotations),
                            anns(p.delegateFieldAnnotations),
                            requirements(p.versionRequirements),
                        ),
                    )
                }
                container.typeAliases.forEach { a ->
                    val prefix =
                        owner.kmClass?.name?.plus(".")
                            ?: (owner.name.substringBeforeLast('/') + "/")
                    if (prefix + a.name !in supportedAliases) return@forEach
                    require(a.compilerPluginMetadata.isEmpty()) {
                        "CONTRACT_PLUGIN_METADATA_UNSUPPORTED owner=${owner.name}"
                    }
                    val s = scope(owner, a.typeParameters)
                    add(
                        owner,
                        "typealias",
                        a.name,
                        emptyList(),
                        emptyList(),
                        node(
                            "typealias",
                            a.visibility.name,
                            parameters(a.typeParameters, s),
                            type(a.underlyingType, s),
                            type(a.expandedType, s),
                            anns(a.annotations),
                            requirements(a.versionRequirements),
                        ),
                    )
                }
            }
        interop.forEach { (key, source) ->
            val owner = owners.single { it.name == key.owner }
            add(
                owner,
                "interop",
                key.name,
                listOf(key.name, key.descriptor),
                listOf(key),
                node("interop", source.key.toString()),
            )
        }
        require(records.map { canonical(it["id"]) }.distinct().size == records.size) {
            "CONTRACT_DECLARATION_AMBIGUOUS"
        }
        return obj(
            "format" to FORMAT,
            "policy" to POLICY,
            "provenance" to
                obj(
                    "compilerVersion" to
                        System.getProperty("boundary.compilerVersion").also {
                            require(!it.isNullOrBlank()) { "CONTRACT_COMPILER_VERSION_REQUIRED" }
                        },
                    "metadataReaderVersion" to
                        KotlinClassMetadata::class
                            .java
                            .protectionDomain
                            .codeSource
                            .location
                            .path
                            .substringAfterLast('/')
                            .removePrefix("kotlin-metadata-jvm-")
                            .removeSuffix(".jar"),
                    "metadataVersions" to
                        owners.mapNotNull { it.metadata?.version?.toString() }.distinct().sorted(),
                    "javaVersion" to System.getProperty("java.version"),
                    "artifacts" to
                        artifacts
                            .sortedBy { it.module }
                            .map {
                                obj(
                                    "module" to it.module,
                                    "file" to it.jar.fileName.toString(),
                                    "sha256" to artifactDigests.getValue(it.module),
                                )
                            },
                ),
            "declarations" to records.sortedBy { canonical(it["id"]) },
        )
    }

    fun capture(document: Map<String, Any?>, path: Path) {
        validate(document)
        val json = canonical(document) + "\n"
        require(json.toByteArray(StandardCharsets.UTF_8).size <= MAX_BYTES) { "CONTRACT_TOO_LARGE" }
        path.parent?.let(Files::createDirectories)
        Files.writeString(path, json, StandardCharsets.UTF_8, CREATE_NEW)
    }

    fun compare(document: Map<String, Any?>, path: Path): List<String> {
        validate(document)
        require(Files.isRegularFile(path, NOFOLLOW_LINKS) && Files.size(path) <= MAX_BYTES) {
            "CONTRACT_FILE_INVALID path=$path"
        }
        val text =
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(Files.readAllBytes(path)))
                .toString()
        val baseline = StrictJson(text).read()
        validate(baseline)
        val current =
            (document.getValue("declarations") as List<*>).associate { record ->
                val r = record as Map<*, *>
                canonical(r["id"]) to r
            }
        return ((baseline as Map<*, *>)["declarations"] as List<*>).mapNotNull { record ->
            val old = record as Map<*, *>
            val id = canonical(old["id"])
            when (current[id]) {
                null -> "SUPPORTED_SOURCE_CONTRACT_REMOVED declaration=$id"
                old -> null
                else -> "SUPPORTED_SOURCE_CONTRACT_CHANGED declaration=$id"
            }
        }
    }

    private fun flags(vararg values: Pair<String, Boolean>) =
        values.filter { it.second }.map { it.first }.sorted()

    private fun obj(vararg fields: Pair<String, Any?>): Map<String, Any?> = linkedMapOf(*fields)

    private fun node(tag: String, vararg values: Any?): List<Any?> = listOf(tag) + values.toList()

    private fun requirements(values: List<KmVersionRequirement>) =
        values
            .map {
                node(
                    "requirement",
                    it.kind.name,
                    it.level.name,
                    it.version.toString(),
                    it.errorCode?.toLong(),
                    it.message,
                )
            }
            .sortedBy(::canonical)

    private fun parameters(values: List<KmTypeParameter>, scope: Map<Int, String>) = values.map {
        node(
            "type-parameter",
            it.name,
            scope.getValue(it.id),
            it.variance.name,
            it.isReified,
            it.upperBounds.map { bound -> type(bound, scope) },
            anns(it.annotations),
        )
    }

    private fun parameter(p: KmValueParameter, scope: Map<Int, String>): Any =
        node(
            "parameter",
            p.name,
            type(p.type, scope),
            p.varargElementType?.let { type(it, scope) },
            p.declaresDefaultValue,
            p.isNoinline,
            p.isCrossinline,
            anns(p.annotations),
            p.annotationParameterDefaultValue?.let(::annotationValue),
        )

    private fun type(t: KmType, scope: Map<Int, String>): Any {
        val classifier =
            when (val c = t.classifier) {
                is KmClassifier.Class -> node("class-name", c.name)
                is KmClassifier.TypeAlias -> node("alias-name", c.name)
                is KmClassifier.TypeParameter ->
                    node(
                        "parameter-name",
                        scope[c.id] ?: error("CONTRACT_TYPE_PARAMETER_UNBOUND id=${c.id}"),
                    )
            }
        return node(
            "type",
            classifier,
            t.isNullable,
            t.isDefinitelyNonNull,
            t.isSuspend,
            t.isRaw,
            t.arguments.map {
                node("projection", it.variance?.name, it.type?.let { value -> type(value, scope) })
            },
            t.outerType?.let { type(it, scope) },
            t.abbreviatedType?.let { type(it, scope) },
            t.flexibleTypeUpperBound?.let {
                node("flexible", it.typeFlexibilityId, type(it.type, scope))
            },
            anns(t.annotations),
        )
    }

    private fun anns(values: List<KmAnnotation>) =
        values
            .map {
                node(
                    "annotation",
                    it.className,
                    it.arguments.toSortedMap().map { (name, value) ->
                        node("argument", name, annotationValue(value))
                    },
                )
            }
            .sortedBy(::canonical)

    private fun annotationValue(v: KmAnnotationArgument): Any =
        when (v) {
            is KmAnnotationArgument.LiteralValue<*> ->
                node("literal", v.javaClass.simpleName, v.value.toString())
            is KmAnnotationArgument.KClassValue -> node("class-literal", v.className, 0L)
            is KmAnnotationArgument.ArrayKClassValue ->
                node("class-literal", v.className, v.arrayDimensionCount.toLong())
            is KmAnnotationArgument.EnumValue ->
                node("enum-literal", v.enumClassName, v.enumEntryName)
            is KmAnnotationArgument.AnnotationValue ->
                node("nested-annotation", anns(listOf(v.annotation)).single())
            is KmAnnotationArgument.ArrayValue ->
                node("array-literal", v.elements.map(::annotationValue))
        }

    private fun jvmAnnotation(a: Annotation): Any =
        node(
            "annotation",
            a.className().stringValue(),
            a.elements()
                .sortedBy { it.name().stringValue() }
                .map { node("argument", it.name().stringValue(), jvmAnnotationValue(it.value())) },
        )

    private fun jvmAnnotationValue(v: AnnotationValue): Any =
        when (v) {
            is AnnotationValue.OfConstant ->
                node(
                    "literal",
                    v.tag().toChar().toString(),
                    v.constant().constantValue().toString(),
                )
            is AnnotationValue.OfClass -> node("class-literal", v.className().stringValue(), 0L)
            is AnnotationValue.OfEnum ->
                node("enum-literal", v.className().stringValue(), v.constantName().stringValue())
            is AnnotationValue.OfAnnotation ->
                node("nested-annotation", jvmAnnotation(v.annotation()))
            is AnnotationValue.OfArray ->
                node("array-literal", v.values().map(::jvmAnnotationValue))
        }

    private fun jvmAnnotations(value: AttributedElement): List<Any> {
        fun sites(visible: Boolean, values: List<Annotation>) =
            values
                .filter {
                    it.className().stringValue() !in
                        setOf("Lkotlin/Metadata;", "Lkotlin/jvm/internal/SourceDebugExtension;")
                }
                .map { node("site-annotation", visible, jvmAnnotation(it)) }
        return (sites(
                true,
                value
                    .findAttribute(Attributes.runtimeVisibleAnnotations())
                    .orElse(null)
                    ?.annotations()
                    .orEmpty(),
            ) +
                sites(
                    false,
                    value
                        .findAttribute(Attributes.runtimeInvisibleAnnotations())
                        .orElse(null)
                        ?.annotations()
                        .orEmpty(),
                ))
            .sortedBy(::canonical)
    }

    private fun typeAnnotations(value: AttributedElement): List<Any> {
        val annotations =
            value
                .findAttribute(Attributes.runtimeVisibleTypeAnnotations())
                .orElse(null)
                ?.annotations()
                .orEmpty()
                .map { true to it } +
                value
                    .findAttribute(Attributes.runtimeInvisibleTypeAnnotations())
                    .orElse(null)
                    ?.annotations()
                    .orEmpty()
                    .map { false to it }
        return annotations
            .map { (visible, annotation) ->
                val target = annotation.targetInfo()
                val indexes =
                    when (target) {
                        is TypeAnnotation.TypeParameterTarget -> listOf(target.typeParameterIndex())
                        is TypeAnnotation.SupertypeTarget -> listOf(target.supertypeIndex())
                        is TypeAnnotation.TypeParameterBoundTarget ->
                            listOf(target.typeParameterIndex(), target.boundIndex())
                        is TypeAnnotation.EmptyTarget -> emptyList()
                        is TypeAnnotation.FormalParameterTarget ->
                            listOf(target.formalParameterIndex())
                        is TypeAnnotation.ThrowsTarget -> listOf(target.throwsTargetIndex())
                        else ->
                            error(
                                "CONTRACT_TYPE_ANNOTATION_TARGET_UNSUPPORTED target=${target.targetType()}"
                            )
                    }
                node(
                    "type-annotation",
                    target.targetType().name,
                    indexes.map(Int::toLong),
                    annotation.targetPath().map {
                        node("type-path", it.typePathKind().name, it.typeArgumentIndex().toLong())
                    },
                    jvmAnnotation(annotation.annotation()),
                    visible,
                )
            }
            .sortedBy(::canonical)
    }

    private fun header(model: ClassModel): Any {
        val inner =
            model
                .findAttribute(Attributes.innerClasses())
                .orElse(null)
                ?.classes()
                .orEmpty()
                .singleOrNull {
                    it.innerClass().asInternalName() == model.thisClass().asInternalName()
                }
        return node(
            "header",
            model.thisClass().asInternalName(),
            model.flags().flagsMask().toLong(),
            model.superclass().map { it.asInternalName() }.orElse(null),
            model.interfaces().map { it.asInternalName() },
            model.findAttribute(Attributes.signature()).orElse(null)?.signature()?.stringValue(),
            jvmAnnotations(model),
            typeAnnotations(model),
            model
                .findAttribute(Attributes.permittedSubclasses())
                .orElse(null)
                ?.permittedSubclasses()
                .orEmpty()
                .map { it.asInternalName() }
                .sorted(),
            inner?.let {
                node(
                    "enclosing",
                    it.outerClass().map { outer -> outer.asInternalName() }.orElse(null),
                    it.innerName().map { name -> name.stringValue() }.orElse(null),
                    it.flagsMask().toLong(),
                )
            },
        )
    }

    private fun jvm(key: Key, member: AttributedElement): Any {
        val visibleParameters =
            member
                .findAttribute(Attributes.runtimeVisibleParameterAnnotations())
                .orElse(null)
                ?.parameterAnnotations()
                .orEmpty()
        val invisibleParameters =
            member
                .findAttribute(Attributes.runtimeInvisibleParameterAnnotations())
                .orElse(null)
                ?.parameterAnnotations()
                .orEmpty()
        val parameters =
            (0 until maxOf(visibleParameters.size, invisibleParameters.size)).map { index ->
                (visibleParameters.getOrNull(index).orEmpty().map {
                        node("site-annotation", true, jvmAnnotation(it))
                    } +
                        invisibleParameters.getOrNull(index).orEmpty().map {
                            node("site-annotation", false, jvmAnnotation(it))
                        })
                    .sortedBy(::canonical)
            }
        val names =
            (member as? MethodModel)
                ?.findAttribute(Attributes.methodParameters())
                ?.orElse(null)
                ?.parameters()
                .orEmpty()
                .map {
                    node(
                        "jvm-parameter",
                        it.name().map { name -> name.stringValue() }.orElse(null),
                        it.flagsMask().toLong(),
                    )
                }
        val mask =
            when (member) {
                is MethodModel -> member.flags().flagsMask()
                is FieldModel -> member.flags().flagsMask()
                else -> error("CONTRACT_MEMBER_KIND_UNSUPPORTED")
            }
        return node(
            "jvm",
            key.owner,
            key.kind,
            key.name,
            key.descriptor,
            mask.toLong(),
            member.findAttribute(Attributes.signature()).orElse(null)?.signature()?.stringValue(),
            jvmAnnotations(member),
            parameters,
            typeAnnotations(member),
            member
                .findAttribute(Attributes.annotationDefault())
                .orElse(null)
                ?.defaultValue()
                ?.let(::jvmAnnotationValue),
            names,
            member
                .findAttribute(Attributes.exceptions())
                .orElse(null)
                ?.exceptions()
                .orEmpty()
                .map { it.asInternalName() }
                .sorted(),
            (member as? FieldModel)
                ?.findAttribute(Attributes.constantValue())
                ?.orElse(null)
                ?.constant()
                ?.constantValue()
                ?.toString(),
        )
    }

    private fun validate(value: Any?) {
        depth(value, 0)
        val root = fields(value, setOf("format", "policy", "provenance", "declarations"))
        require(root["format"] == FORMAT && root["policy"] == POLICY) {
            "CONTRACT_FORMAT_UNSUPPORTED"
        }
        val provenance =
            fields(
                root["provenance"],
                setOf(
                    "compilerVersion",
                    "metadataReaderVersion",
                    "metadataVersions",
                    "javaVersion",
                    "artifacts",
                ),
            )
        listOf("compilerVersion", "metadataReaderVersion", "javaVersion").forEach {
            identity(provenance[it])
        }
        val versions = list(provenance["metadataVersions"]).map(::identity)
        require(versions.distinct().size == versions.size) {
            "CONTRACT_METADATA_VERSIONS_DUPLICATE"
        }
        val modules = arrayListOf<String>()
        list(provenance["artifacts"]).forEach { artifact ->
            val a = fields(artifact, setOf("module", "file", "sha256"))
            modules.add(identity(a["module"]))
            identity(a["file"])
            require(Regex("[0-9a-f]{64}").matches(string(a["sha256"]))) {
                "CONTRACT_ARTIFACT_HASH_INVALID"
            }
        }
        require(modules.isNotEmpty() && modules.distinct().size == modules.size) {
            "CONTRACT_ARTIFACTS_INVALID"
        }
        val ids = hashSetOf<String>()
        val jvmIds = hashSetOf<String>()
        val records = list(root["declarations"])
        require(records.isNotEmpty()) { "CONTRACT_DECLARATIONS_EMPTY" }
        records.forEach { record ->
            val r = fields(record, setOf("id", "jvm", "contract"))
            val id = list(r["id"])
            require(
                id.size == 5 &&
                    id.take(4).all { it is String && it.isNotBlank() } &&
                    id[4] is List<*> &&
                    (id[4] as List<*>).all { it is String && it.isNotBlank() } &&
                    id[0] in modules &&
                    (id[1] as String).isNotEmpty() &&
                    (id[3] as String).isNotEmpty()
            ) {
                "CONTRACT_ID_INVALID"
            }
            val discriminator = list(id[4])
            val expectedSize =
                when (id[2]) {
                    "constructor",
                    "function",
                    "java-method",
                    "java-field",
                    "interop" -> 2
                    "property" -> 1
                    else -> 0
                }
            require(discriminator.size == expectedSize) { "CONTRACT_OVERLOAD_ID_INVALID" }
            require(ids.add(canonical(id))) { "CONTRACT_DECLARATION_DUPLICATE id=${canonical(id)}" }
            val expectedTag =
                when (id[2]) {
                    "java-method",
                    "java-field" -> "java-member"
                    "class",
                    "constructor",
                    "function",
                    "property",
                    "typealias",
                    "enum-entry",
                    "java-class",
                    "interop" -> id[2] as String
                    else -> error("CONTRACT_DECLARATION_KIND_UNKNOWN kind=${id[2]}")
                }
            semantic(r["contract"], setOf(expectedTag))
            list(r["jvm"]).forEach { binding ->
                semantic(binding, setOf("jvm"))
                val key = list(binding).take(5)
                require(jvmIds.add(canonical(listOf(id[0]) + key))) {
                    "CONTRACT_JVM_ASSOCIATION_DUPLICATE"
                }
            }
        }
    }

    private fun depth(value: Any?, level: Int) {
        require(level <= MAX_DEPTH) { "CONTRACT_JSON_DEPTH" }
        when (value) {
            is Map<*, *> -> value.values.forEach { depth(it, level + 1) }
            is List<*> -> value.forEach { depth(it, level + 1) }
        }
    }

    private fun identity(value: Any?): String =
        string(value).also {
            require(it.isNotBlank()) { "CONTRACT_IDENTITY_BLANK" }
        }

    private fun fields(value: Any?, expected: Set<String>): Map<*, *> {
        require(value is Map<*, *> && value.keys == expected) {
            "CONTRACT_FIELDS_INVALID expected=$expected actual=${(value as? Map<*, *>)?.keys}"
        }
        return value
    }

    private fun string(value: Any?): String {
        require(value is String) { "CONTRACT_STRING_REQUIRED" }
        return value
    }

    private fun list(value: Any?): List<*> {
        require(value is List<*>) { "CONTRACT_ARRAY_REQUIRED" }
        return value
    }

    private fun strings(value: Any?) {
        list(value).forEach(::string)
    }

    private fun semantic(value: Any?, allowed: Set<String>) {
        val v = list(value)
        val tag = v.firstOrNull() as? String ?: error("CONTRACT_TAG_REQUIRED")
        require(tag in allowed) { "CONTRACT_TAG_INVALID tag=$tag allowed=$allowed" }
        fun arity(size: Int) {
            require(v.size == size) { "CONTRACT_TUPLE_INVALID tag=$tag" }
        }
        fun s(i: Int, nullable: Boolean = false) {
            if (!nullable || v[i] != null) string(v[i])
        }
        fun b(i: Int) {
            require(v[i] is Boolean) { "CONTRACT_BOOLEAN_REQUIRED tag=$tag index=$i" }
        }
        fun n(i: Int, nullable: Boolean = false) {
            require((nullable && v[i] == null) || (v[i] is Long && v[i] as Long >= 0)) {
                "CONTRACT_NUMBER_INVALID tag=$tag index=$i"
            }
        }
        fun e(i: Int, values: Set<String>) {
            s(i)
            require(v[i] in values) { "CONTRACT_ENUM_INVALID tag=$tag index=$i" }
        }
        fun child(i: Int, childTag: String, nullable: Boolean = false) {
            if (!nullable || v[i] != null) semantic(v[i], setOf(childTag))
        }
        fun children(i: Int, childTag: String) {
            list(v[i]).forEach { semantic(it, setOf(childTag)) }
        }
        fun ss(i: Int) = strings(v[i])
        fun flags(i: Int, allowedFlags: Set<String>) {
            ss(i)
            val flags = list(v[i])
            require(flags.distinct().size == flags.size && flags.all { it in allowedFlags }) {
                "CONTRACT_FLAGS_INVALID tag=$tag"
            }
        }
        fun visibility(i: Int) = e(i, Visibility.entries.map { it.name }.toSet())
        fun modality(i: Int) = e(i, Modality.entries.map { it.name }.toSet())
        when (tag) {
            "class" -> {
                arity(13)
                visibility(1)
                modality(2)
                e(3, ClassKind.entries.map { it.name }.toSet())
                flags(4, setOf("inner", "data", "external", "expect", "value", "fun-interface"))
                children(5, "type-parameter")
                children(6, "type")
                children(7, "type")
                s(8, true)
                child(9, "type", true)
                children(10, "annotation")
                children(11, "requirement")
                child(12, "header")
            }
            "constructor" -> {
                arity(6)
                visibility(1)
                flags(2, setOf("secondary", "unstable-names"))
                children(3, "parameter")
                children(4, "annotation")
                children(5, "requirement")
            }
            "function" -> {
                arity(13)
                visibility(1)
                modality(2)
                flags(
                    3,
                    setOf(
                        "operator",
                        "infix",
                        "inline",
                        "tailrec",
                        "external",
                        "suspend",
                        "expect",
                        "unstable-names",
                    ),
                )
                children(4, "type-parameter")
                child(5, "type", true)
                children(6, "annotation")
                children(7, "parameter")
                children(8, "type")
                children(9, "parameter")
                child(10, "type")
                children(11, "annotation")
                children(12, "requirement")
            }
            "property" -> {
                arity(17)
                visibility(1)
                modality(2)
                flags(3, setOf("var", "const", "lateinit", "external", "expect"))
                children(4, "type-parameter")
                child(5, "type", true)
                children(6, "annotation")
                children(7, "parameter")
                children(8, "type")
                child(9, "type")
                child(10, "accessor", true)
                child(11, "accessor", true)
                child(12, "parameter", true)
                children(13, "annotation")
                children(14, "annotation")
                children(15, "annotation")
                children(16, "requirement")
            }
            "accessor" -> {
                arity(5)
                visibility(1)
                modality(2)
                flags(3, setOf("inline", "external"))
                children(4, "annotation")
            }
            "typealias" -> {
                arity(7)
                visibility(1)
                children(2, "type-parameter")
                child(3, "type")
                child(4, "type")
                children(5, "annotation")
                children(6, "requirement")
            }
            "enum-entry" -> {
                arity(2)
                children(1, "annotation")
            }
            "java-class" -> {
                arity(2)
                child(1, "header")
            }
            "java-member" -> arity(1)
            "interop" -> {
                arity(2)
                s(1)
            }
            "type-parameter" -> {
                arity(7)
                s(1)
                s(2)
                e(3, KmVariance.entries.map { it.name }.toSet())
                b(4)
                children(5, "type")
                children(6, "annotation")
            }
            "parameter" -> {
                arity(9)
                s(1)
                child(2, "type")
                child(3, "type", true)
                b(4)
                b(5)
                b(6)
                children(7, "annotation")
                if (v[8] != null) semantic(v[8], annotationValueTags)
            }
            "type" -> {
                arity(11)
                semantic(v[1], setOf("class-name", "alias-name", "parameter-name"))
                (2..5).forEach(::b)
                children(6, "projection")
                child(7, "type", true)
                child(8, "type", true)
                child(9, "flexible", true)
                children(10, "annotation")
            }
            "class-name",
            "alias-name",
            "parameter-name" -> {
                arity(2)
                s(1)
            }
            "projection" -> {
                arity(3)
                if (v[1] != null) e(1, KmVariance.entries.map { it.name }.toSet())
                child(2, "type", true)
                require((v[1] == null) == (v[2] == null)) { "CONTRACT_PROJECTION_INVALID" }
            }
            "flexible" -> {
                arity(3)
                s(1, true)
                child(2, "type")
            }
            "requirement" -> {
                arity(6)
                e(1, KmVersionRequirementVersionKind.entries.map { it.name }.toSet())
                e(2, KmVersionRequirementLevel.entries.map { it.name }.toSet())
                s(3)
                n(4, true)
                s(5, true)
            }
            "annotation" -> {
                arity(3)
                s(1)
                children(2, "argument")
                val names = list(v[2]).map { list(it)[1] }
                require(names.distinct().size == names.size) {
                    "CONTRACT_ANNOTATION_ARGUMENT_DUPLICATE"
                }
            }
            "argument" -> {
                arity(3)
                s(1)
                semantic(v[2], annotationValueTags)
            }
            "literal" -> {
                arity(3)
                e(
                    1,
                    setOf(
                        "B",
                        "C",
                        "D",
                        "F",
                        "I",
                        "J",
                        "S",
                        "Z",
                        "s",
                        "ByteValue",
                        "CharValue",
                        "ShortValue",
                        "IntValue",
                        "LongValue",
                        "FloatValue",
                        "DoubleValue",
                        "BooleanValue",
                        "UByteValue",
                        "UShortValue",
                        "UIntValue",
                        "ULongValue",
                        "StringValue",
                    ),
                )
                s(2)
            }
            "class-literal" -> {
                arity(3)
                s(1)
                n(2)
            }
            "enum-literal" -> {
                arity(3)
                s(1)
                s(2)
            }
            "nested-annotation" -> {
                arity(2)
                child(1, "annotation")
            }
            "array-literal" -> {
                arity(2)
                list(v[1]).forEach { semantic(it, annotationValueTags) }
            }
            "jvm" -> {
                arity(14)
                s(1)
                e(2, setOf("method", "field"))
                s(3)
                s(4)
                n(5)
                s(6, true)
                children(7, "site-annotation")
                list(v[8]).forEach { annotations ->
                    list(annotations).forEach { semantic(it, setOf("site-annotation")) }
                }
                children(9, "type-annotation")
                if (v[10] != null) semantic(v[10], annotationValueTags)
                children(11, "jvm-parameter")
                ss(12)
                s(13, true)
            }
            "jvm-parameter" -> {
                arity(3)
                s(1, true)
                n(2)
            }
            "header" -> {
                arity(10)
                s(1)
                n(2)
                s(3, true)
                ss(4)
                s(5, true)
                children(6, "site-annotation")
                children(7, "type-annotation")
                ss(8)
                child(9, "enclosing", true)
            }
            "enclosing" -> {
                arity(4)
                s(1, true)
                s(2, true)
                n(3)
            }
            "site-annotation" -> {
                arity(3)
                b(1)
                child(2, "annotation")
            }
            "type-annotation" -> {
                arity(6)
                e(1, TypeAnnotation.TargetType.entries.map { it.name }.toSet())
                list(v[2]).forEach {
                    require(it is Long && it >= 0) { "CONTRACT_TYPE_ANNOTATION_INDEX_INVALID" }
                }
                children(3, "type-path")
                child(4, "annotation")
                b(5)
            }
            "type-path" -> {
                arity(3)
                e(1, TypeAnnotation.TypePathComponent.Kind.entries.map { it.name }.toSet())
                n(2)
            }
            else -> error("CONTRACT_TAG_UNKNOWN tag=$tag")
        }
    }

    private val annotationValueTags =
        setOf("literal", "class-literal", "enum-literal", "nested-annotation", "array-literal")

    private fun canonical(value: Any?): String =
        when (value) {
            null -> "null"
            is Boolean,
            is Long -> value.toString()
            is String ->
                buildString {
                    append('"')
                    value.forEach { c ->
                        when (c) {
                            '"' -> append("\\\"")
                            '\\' -> append("\\\\")
                            '\n' -> append("\\n")
                            '\r' -> append("\\r")
                            '\t' -> append("\\t")
                            else ->
                                if (c.code < 32 || c.isSurrogate()) append("\\u%04x".format(c.code))
                                else append(c)
                        }
                    }
                    append('"')
                }
            is List<*> -> value.joinToString(",", "[", "]", transform = ::canonical)
            is Map<*, *> ->
                value.entries
                    .sortedBy { it.key as String }
                    .joinToString(",", "{", "}") { canonical(it.key) + ":" + canonical(it.value) }
            else -> error("CONTRACT_VALUE_UNSUPPORTED type=${value.javaClass.name}")
        }

    /** Integer-only JSON for this closed document; duplicate keys and trailing input are errors. */
    private class StrictJson(private val text: String) {
        private var position = 0

        fun read(): Any? {
            val value = value(0)
            whitespace()
            require(position == text.length) { "CONTRACT_JSON_TRAILING" }
            return value
        }

        private fun whitespace() {
            while (position < text.length && text[position] in " \r\n\t") position++
        }

        private fun take(c: Char): Boolean {
            whitespace()
            return if (position < text.length && text[position] == c) {
                position++
                true
            } else false
        }

        private fun value(depth: Int): Any? {
            require(depth <= MAX_DEPTH) { "CONTRACT_JSON_DEPTH" }
            whitespace()
            require(position < text.length) { "CONTRACT_JSON_TRUNCATED" }
            return when (text[position]) {
                '{' -> {
                    position++
                    val map = linkedMapOf<String, Any?>()
                    if (!take('}')) {
                        do {
                            whitespace()
                            val key = quoted()
                            require(take(':')) { "CONTRACT_JSON_COLON" }
                            require(!map.containsKey(key)) { "CONTRACT_JSON_DUPLICATE key=$key" }
                            map[key] = value(depth + 1)
                        } while (take(','))
                        require(take('}')) { "CONTRACT_JSON_OBJECT" }
                    }
                    map
                }
                '[' -> {
                    position++
                    val values = arrayListOf<Any?>()
                    if (!take(']')) {
                        do {
                            values.add(value(depth + 1))
                        } while (take(','))
                        require(take(']')) { "CONTRACT_JSON_ARRAY" }
                    }
                    values
                }
                '"' -> quoted()
                't' -> keyword("true", true)
                'f' -> keyword("false", false)
                'n' -> keyword("null", null)
                else -> {
                    val start = position
                    if (text[position] == '-') position++
                    require(position < text.length && text[position] in '0'..'9') {
                        "CONTRACT_JSON_NUMBER"
                    }
                    if (text[position] == '0') position++
                    else while (position < text.length && text[position] in '0'..'9') position++
                    text.substring(start, position).toLongOrNull() ?: error("CONTRACT_JSON_NUMBER")
                }
            }
        }

        private fun keyword(word: String, value: Any?): Any? {
            require(text.startsWith(word, position)) { "CONTRACT_JSON_LITERAL" }
            position += word.length
            return value
        }

        private fun quoted(): String {
            require(position < text.length && text[position++] == '"') { "CONTRACT_JSON_STRING" }
            return buildString {
                while (true) {
                    require(position < text.length) { "CONTRACT_JSON_STRING_TRUNCATED" }
                    val c = text[position++]
                    if (c == '"') break
                    require(c.code >= 32) { "CONTRACT_JSON_CONTROL" }
                    if (c != '\\') append(c)
                    else {
                        require(position < text.length) { "CONTRACT_JSON_ESCAPE" }
                        when (val escaped = text[position++]) {
                            '"',
                            '\\',
                            '/' -> append(escaped)
                            'b' -> append('\b')
                            'f' -> append('\u000c')
                            'n' -> append('\n')
                            'r' -> append('\r')
                            't' -> append('\t')
                            'u' -> {
                                require(position + 4 <= text.length) { "CONTRACT_JSON_UNICODE" }
                                val hex = text.substring(position, position + 4)
                                require(hex.all { it in "0123456789abcdefABCDEF" }) {
                                    "CONTRACT_JSON_UNICODE"
                                }
                                append(hex.toInt(16).toChar())
                                position += 4
                            }
                            else -> error("CONTRACT_JSON_ESCAPE")
                        }
                    }
                }
            }
        }
    }
}
