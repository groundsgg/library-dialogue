package gg.grounds.dialogue.tools

import java.lang.classfile.Annotation
import java.lang.classfile.AnnotationValue
import java.lang.classfile.AttributedElement
import java.lang.classfile.Attributes
import java.lang.classfile.ClassFile
import java.lang.classfile.ClassModel
import java.lang.classfile.Instruction
import java.lang.classfile.MethodModel
import java.lang.classfile.MethodSignature
import java.lang.classfile.Signature
import java.lang.classfile.TypeKind
import java.lang.classfile.constantpool.ClassEntry
import java.lang.classfile.instruction.ConstantInstruction
import java.lang.classfile.instruction.FieldInstruction
import java.lang.classfile.instruction.InvokeInstruction
import java.lang.classfile.instruction.LoadInstruction
import java.lang.classfile.instruction.ReturnInstruction
import java.lang.constant.ClassDesc
import java.lang.constant.MethodTypeDesc
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.jar.JarFile
import kotlin.metadata.ClassKind
import kotlin.metadata.KmAnnotation
import kotlin.metadata.KmClass
import kotlin.metadata.KmClassifier
import kotlin.metadata.KmConstructor
import kotlin.metadata.KmDeclarationContainer
import kotlin.metadata.KmFunction
import kotlin.metadata.KmProperty
import kotlin.metadata.KmType
import kotlin.metadata.KmTypeAlias
import kotlin.metadata.KmTypeParameter
import kotlin.metadata.Visibility
import kotlin.metadata.declaresDefaultValue
import kotlin.metadata.isConst
import kotlin.metadata.isNullable
import kotlin.metadata.isSuspend
import kotlin.metadata.jvm.KotlinClassMetadata
import kotlin.metadata.jvm.annotations
import kotlin.metadata.jvm.fieldSignature
import kotlin.metadata.jvm.getterSignature
import kotlin.metadata.jvm.setterSignature
import kotlin.metadata.jvm.signature
import kotlin.metadata.jvm.syntheticMethodForAnnotations
import kotlin.metadata.kind
import kotlin.metadata.visibility

/**
 * A separate source-support policy over actual published bytes. No SDK classes are loaded. The
 * conservative JVM compatibility inventory is deliberately independent of this check.
 */
object SupportedSignatureChecker {
    @JvmStatic
    fun main(args: Array<String>) {
        try {
            val artifacts = linkedMapOf<String, Path>()
            var audit: Path? = null
            var captureContract: Path? = null
            var compareContract: Path? = null
            val kotlinOutputs = linkedMapOf<String, MutableList<Path>>()
            val javaOutputs = linkedMapOf<String, MutableList<Path>>()
            require(args.size % 3 == 0) { "Arguments require option, module and path triples" }
            args.toList().chunked(3).forEach { (option, module, path) ->
                when (option) {
                    "--audit" -> {
                        require(module == "all" && audit == null)
                        audit = Path.of(path)
                    }
                    "--capture-contract",
                    "--compare-contract" -> {
                        require(module == "all") { "Contract option requires module all" }
                        require(captureContract == null && compareContract == null) {
                            "Contract options are mutually exclusive and cannot be repeated"
                        }
                        if (option == "--capture-contract") captureContract = Path.of(path)
                        else compareContract = Path.of(path)
                    }
                    "--artifact" ->
                        require(artifacts.put(module, Path.of(path)) == null) {
                            "Duplicate artifact module: " + module
                        }
                    "--kotlin-output" ->
                        kotlinOutputs.getOrPut(module) { arrayListOf() }.add(Path.of(path))
                    "--java-output" ->
                        javaOutputs.getOrPut(module) { arrayListOf() }.add(Path.of(path))
                    else -> error("Unknown boundary option: " + option)
                }
            }
            require(artifacts.isNotEmpty()) { "No artifact paths supplied" }
            val contractPath = captureContract ?: compareContract
            val inputs = artifacts.values + listOfNotNull(compareContract)
            audit?.let { output ->
                (inputs + listOfNotNull(captureContract)).forEach { input ->
                    require(!aliases(output, input)) {
                        "BOUNDARY_OUTPUT_INPUT_ALIAS output=$output input=$input"
                    }
                }
            }
            captureContract?.let { output ->
                artifacts.values.forEach { input ->
                    require(!aliases(output, input)) {
                        "BOUNDARY_OUTPUT_INPUT_ALIAS output=$output input=$input"
                    }
                }
            }
            val index =
                Index(
                    artifacts.map { (module, jar) ->
                        Artifact(
                            module,
                            jar,
                            kotlinOutputs[module].orEmpty(),
                            javaOutputs[module].orEmpty(),
                        )
                    }
                )
            val issues = index.check()
            audit?.let { path ->
                path.parent?.let(Files::createDirectories)
                Files.write(path, index.audit())
            }
            if (issues.isNotEmpty()) {
                issues.forEach(System.err::println)
                kotlin.system.exitProcess(1)
            }
            if (contractPath != null) {
                val contract = index.contract()
                captureContract?.let {
                    SupportedSourceContract.capture(contract, it)
                    println("SUPPORTED_SOURCE_CONTRACT_CAPTURED path=" + it)
                }
                compareContract?.let {
                    val changes = SupportedSourceContract.compare(contract, it)
                    if (changes.isNotEmpty()) {
                        changes.forEach(System.err::println)
                        kotlin.system.exitProcess(1)
                    }
                    println("SUPPORTED_SOURCE_CONTRACT_OK path=" + it)
                }
            }
            println(
                "SUPPORTED_SIGNATURES_OK modules=" +
                    artifacts.size +
                    " classes=" +
                    index.classCount +
                    " declarations=" +
                    index.declarationCount +
                    " verifiedInterop=" +
                    index.interopCount
            )
        } catch (error: Exception) {
            System.err.println("SUPPORTED_SIGNATURE_CHECK_FAILED (reason=" + error.message + ")")
            kotlin.system.exitProcess(1)
        }
    }

    data class Artifact(
        val module: String,
        val jar: Path,
        val kotlinOutputs: List<Path>,
        val javaOutputs: List<Path>,
    )

    internal data class Key(
        val module: String,
        val owner: String,
        val kind: String,
        val name: String,
        val descriptor: String,
    ) {
        override fun toString(): String =
            module + ":" + owner + ":" + kind + ":" + name + descriptor
    }

    internal data class Owner(
        val artifact: Artifact,
        val model: ClassModel,
        val name: String,
        val metadata: KotlinClassMetadata?,
        val java: Boolean,
    ) {
        val kmClass: KmClass?
            get() = (metadata as? KotlinClassMetadata.Class)?.kmClass

        val container: KmDeclarationContainer?
            get() =
                when (val value = metadata) {
                    is KotlinClassMetadata.Class -> value.kmClass
                    is KotlinClassMetadata.FileFacade -> value.kmPackage
                    is KotlinClassMetadata.MultiFileClassPart -> value.kmPackage
                    else -> null
                }
    }

    internal data class Declaration(
        val key: Key,
        val supported: Boolean,
        val label: String,
        val defaults: List<Boolean> = emptyList(),
        val suspend: Boolean = false,
        val constructor: Boolean = false,
        val visibility: Visibility? = null,
        val parameterNames: List<String> = emptyList(),
        val parameterNonNull: List<Boolean> = emptyList(),
        val sourceOwner: String = key.owner,
    )

    private data class Alias(val owner: Owner, val declaration: KmTypeAlias, val name: String)

    @OptIn(kotlin.metadata.ExperimentalAnnotationsInMetadata::class)
    class Index(private val artifacts: List<Artifact>) {
        private var checked = false
        private var validated = false
        private val artifactDigests = linkedMapOf<String, ByteArray>()
        private val owners = linkedMapOf<String, Owner>()
        private val sourceNames = hashMapOf<String, String>()
        private val aliases = hashMapOf<String, Alias>()
        private val declarations = linkedMapOf<Key, Declaration>()
        private val sourceChecks = arrayListOf<() -> Unit>()
        private val supportCache = hashMapOf<String, Boolean>()
        private val issues = linkedSetOf<String>()
        private val verifiedInterop = linkedMapOf<Key, String>()
        private val verifiedSources = linkedMapOf<Key, Declaration>()
        private val dispatchers = linkedMapOf<Key, Declaration>()
        val classCount: Int
            get() = owners.size

        val declarationCount: Int
            get() = declarations.size

        val interopCount: Int
            get() = verifiedInterop.size

        init {
            artifacts.forEach { artifact ->
                require(Files.isRegularFile(artifact.jar)) { "ARTIFACT_MISSING " + artifact.jar }
                artifactSnapshot(artifact) { jar ->
                    jar.entries()
                        .asSequence()
                        .filter { it.name.endsWith(".class") }
                        .forEach { entry ->
                            val bytes = jar.getInputStream(entry).readAllBytes()
                            val model = ClassFile.of().parse(bytes)
                            val name = model.thisClass().asInternalName()
                            if (!sdk(name)) return@forEach
                            require(entry.name == name + ".class") {
                                "CLASS_ENTRY_MISMATCH artifact=" +
                                    artifact.module +
                                    " owner=" +
                                    name
                            }
                            require(name !in owners) {
                                "DUPLICATE_OWNER artifact=" + artifact.module + " owner=" + name
                            }
                            val kotlinMatches =
                                artifact.kotlinOutputs.filter { matches(it, entry.name, bytes) }
                            val javaMatches =
                                artifact.javaOutputs.filter { matches(it, entry.name, bytes) }
                            require(kotlinMatches.size + javaMatches.size == 1) {
                                "SOURCE_PROVENANCE_INVALID artifact=" +
                                    artifact.module +
                                    " owner=" +
                                    name +
                                    " matchingKotlinOutputs=" +
                                    kotlinMatches.size +
                                    " matchingJavaOutputs=" +
                                    javaMatches.size
                            }
                            val annotations =
                                annotations(model).filter {
                                    it.className().stringValue() == "Lkotlin/Metadata;"
                                }
                            require(annotations.size <= 1) {
                                "METADATA_AMBIGUOUS artifact=" + artifact.module + " owner=" + name
                            }
                            val java = javaMatches.isNotEmpty()
                            require(annotations.isNotEmpty() || java) {
                                "METADATA_REQUIRED artifact=" + artifact.module + " owner=" + name
                            }
                            require(annotations.isEmpty() || !java) {
                                "LANGUAGE_ORIGIN_AMBIGUOUS artifact=" +
                                    artifact.module +
                                    " owner=" +
                                    name
                            }
                            val metadata =
                                annotations.singleOrNull()?.let {
                                    try {
                                        KotlinClassMetadata.readStrict(metadata(it))
                                    } catch (error: Exception) {
                                        throw IllegalArgumentException(
                                            "METADATA_UNREADABLE artifact=" +
                                                artifact.module +
                                                " owner=" +
                                                name +
                                                " cause=" +
                                                error.message,
                                            error,
                                        )
                                    }
                                }
                            require(java || metadata != null) {
                                "METADATA_UNREADABLE artifact=" +
                                    artifact.module +
                                    " owner=" +
                                    name +
                                    " cause=reader_returned_null"
                            }
                            require(
                                metadata == null ||
                                    metadata is KotlinClassMetadata.Class ||
                                    metadata is KotlinClassMetadata.FileFacade ||
                                    metadata is KotlinClassMetadata.MultiFileClassPart ||
                                    metadata is KotlinClassMetadata.MultiFileClassFacade ||
                                    metadata is KotlinClassMetadata.SyntheticClass
                            ) {
                                "METADATA_KIND_UNSUPPORTED artifact=" +
                                    artifact.module +
                                    " owner=" +
                                    name
                            }
                            owners[name] = Owner(artifact, model, name, metadata, java)
                        }
                }
            }
            owners.values
                .filter { it.java }
                .forEach { owner ->
                    javaSourceName(owner)?.let { name ->
                        require(sourceNames.put(name, owner.name) == null) {
                            "SOURCE_OWNER_AMBIGUOUS " + name
                        }
                    }
                }
            owners.values.forEach { owner ->
                owner.kmClass?.let { km ->
                    require(sourceNames.put(km.name, owner.name) == null) {
                        "SOURCE_OWNER_AMBIGUOUS " + km.name
                    }
                }
                owner.container?.typeAliases?.forEach { alias ->
                    val prefix =
                        owner.kmClass?.name?.plus(".")
                            ?: (owner.name.substringBeforeLast('/') + "/")
                    val name = prefix + alias.name
                    require(aliases.put(name, Alias(owner, alias, name)) == null) {
                        "SOURCE_ALIAS_AMBIGUOUS " + name
                    }
                }
            }
        }

        private fun artifactSnapshot(artifact: Artifact, read: (JarFile) -> Unit) {
            val bytes = Files.readAllBytes(artifact.jar)
            require(artifactDigests.put(artifact.module, sha(bytes)) == null) {
                "ARTIFACT_MODULE_DUPLICATE module=${artifact.module}"
            }
            val snapshot = Files.createTempFile("dialogue-signature-artifact-", ".jar")
            try {
                Files.write(snapshot, bytes)
                JarFile(snapshot.toFile()).use(read)
            } finally {
                Files.deleteIfExists(snapshot)
            }
        }

        internal fun contract(): Map<String, Any?> {
            check(validated) { "CONTRACT_REQUIRES_SUCCESSFUL_CHECK" }
            artifacts.forEach { artifact ->
                require(
                    MessageDigest.isEqual(
                        artifactDigests.getValue(artifact.module),
                        sha(Files.readAllBytes(artifact.jar)),
                    )
                ) {
                    "ARTIFACT_CHANGED_AFTER_VALIDATION module=${artifact.module} path=${artifact.jar}"
                }
            }
            return SupportedSourceContract.create(
                artifacts,
                artifactDigests.mapValues { (_, digest) ->
                    digest.joinToString("") { byte -> "%02x".format(byte) }
                },
                owners.values,
                owners.keys.filter { supported(it) }.toSet(),
                declarations,
                aliases.values
                    .filter { supported(it.owner.name) && accessible(it.declaration.visibility) }
                    .map { it.name }
                    .toSet(),
                verifiedSources.filter { (key, declaration) ->
                    key in verifiedInterop && key !in dispatchers && declaration.supported
                },
            )
        }

        fun audit(): List<String> =
            declarations.values.map {
                it.key.toString() +
                    "\tsupported=" +
                    it.supported +
                    "\tsource=" +
                    it.label +
                    "\tvisibility=" +
                    it.visibility
            } +
                verifiedInterop.map { (key, role) ->
                    key.toString() +
                        "\tsupported=" +
                        (verifiedSources[key]?.supported == true && key !in dispatchers) +
                        "\tsourceSupported=" +
                        verifiedSources[key]?.supported +
                        "\trole=" +
                        role
                }

        fun check(): List<String> {
            check(!checked) { "INDEX_CHECK_ALREADY_RUN" }
            checked = true
            validateMultifileAssociations()
            owners.values.forEach { validateReferences(it) }
            owners.values.forEach { source(it) }
            sourceChecks.forEach { it() }
            owners.values.filter { supported(it.name) }.forEach { defaultDispatchers(it) }
            owners.values.filter { supported(it.name) }.forEach { overloadInterop(it) }
            owners.values
                .filter { supported(it.name) }
                .forEach { owner ->
                    checkHeader(owner)
                    if (owner.java) {
                        owner.model
                            .fields()
                            .filter { visible(it.flags().flagsMask()) }
                            .forEach { field ->
                                checkMember(
                                    owner,
                                    fieldKey(
                                        owner,
                                        field.fieldName().stringValue(),
                                        field.fieldType().stringValue(),
                                    ),
                                    field,
                                )
                            }
                        owner.model
                            .methods()
                            .filter { visible(it.flags().flagsMask()) }
                            .forEach { method ->
                                checkMember(
                                    owner,
                                    methodKey(
                                        owner,
                                        method.methodName().stringValue(),
                                        method.methodType().stringValue(),
                                    ),
                                    method,
                                )
                            }
                    } else {
                        interop(owner)
                        owner.model
                            .methods()
                            .filter { visible(it.flags().flagsMask()) }
                            .forEach { method ->
                                val key =
                                    methodKey(
                                        owner,
                                        method.methodName().stringValue(),
                                        method.methodType().stringValue(),
                                    )
                                if (key in declarations || key in verifiedInterop) return@forEach
                                val refs = jvmReferences(method).filter { unsupported(it) }
                                if (refs.isNotEmpty()) {
                                    if (!privateForwarder(owner, method)) {
                                        fail(
                                            owner,
                                            key.toString(),
                                            "unassociated JVM declaration",
                                            refs.first(),
                                            "AMBIGUOUS_GENERATED_ROLE",
                                        )
                                    }
                                }
                            }
                        owner.model
                            .fields()
                            .filter { visible(it.flags().flagsMask()) }
                            .forEach { field ->
                                val key =
                                    fieldKey(
                                        owner,
                                        field.fieldName().stringValue(),
                                        field.fieldType().stringValue(),
                                    )
                                if (key !in declarations && key !in verifiedInterop) {
                                    jvmReferences(field)
                                        .filter { unsupported(it) }
                                        .forEach {
                                            fail(
                                                owner,
                                                key.toString(),
                                                "unassociated JVM field",
                                                it,
                                                "AMBIGUOUS_GENERATED_ROLE",
                                            )
                                        }
                                }
                            }
                    }
                }
            validated = issues.isEmpty()
            return issues.toList()
        }

        private fun matches(root: Path, entry: String, bytes: ByteArray): Boolean {
            val path = root.resolve(entry)
            return Files.isRegularFile(path) &&
                MessageDigest.isEqual(sha(Files.readAllBytes(path)), sha(bytes))
        }

        private fun outer(owner: Owner): String? {
            val entries =
                owner.model
                    .findAttribute(Attributes.innerClasses())
                    .orElse(null)
                    ?.classes()
                    .orEmpty()
                    .filter { it.innerClass().asInternalName() == owner.name }
            require(entries.size <= 1) { "ENCLOSING_OWNER_AMBIGUOUS " + owner.name }
            return entries.singleOrNull()?.outerClass()?.orElse(null)?.asInternalName()
        }

        private fun javaSourceName(owner: Owner, visiting: Set<String> = emptySet()): String? {
            require(owner.name !in visiting) { "JAVA_SOURCE_OWNER_CYCLE " + owner.name }
            if (owner.model.findAttribute(Attributes.enclosingMethod()).isPresent) return null
            val entries =
                owner.model
                    .findAttribute(Attributes.innerClasses())
                    .orElse(null)
                    ?.classes()
                    .orEmpty()
                    .filter { it.innerClass().asInternalName() == owner.name }
            require(entries.size <= 1) { "JAVA_SOURCE_OWNER_AMBIGUOUS " + owner.name }
            val entry = entries.singleOrNull() ?: return owner.name
            val parentName = entry.outerClass().orElse(null)?.asInternalName() ?: return null
            val simpleName = entry.innerName().orElse(null)?.stringValue() ?: return null
            val parent = owners[parentName] ?: error("JAVA_SOURCE_OUTER_MISSING " + owner.name)
            require(parent.java && parent.artifact == owner.artifact && simpleName.isNotEmpty()) {
                "JAVA_SOURCE_OUTER_PROVENANCE_INVALID " + owner.name
            }
            return javaSourceName(parent, visiting + owner.name)?.plus(".")?.plus(simpleName)
        }

        private fun validateMultifileAssociations() {
            val associated = hashMapOf<String, String>()
            owners.values.forEach { facade ->
                val metadata =
                    facade.metadata as? KotlinClassMetadata.MultiFileClassFacade ?: return@forEach
                require(
                    metadata.partClassNames.isNotEmpty() &&
                        metadata.partClassNames.distinct().size == metadata.partClassNames.size
                ) {
                    "MULTIFILE_PART_LIST_AMBIGUOUS facade=" + facade.name
                }
                metadata.partClassNames.forEach { name ->
                    val part =
                        owners[name]
                            ?: error(
                                "MULTIFILE_PART_MISSING facade=" + facade.name + " part=" + name
                            )
                    val partMetadata =
                        part.metadata as? KotlinClassMetadata.MultiFileClassPart
                            ?: error("MULTIFILE_PART_KIND_INVALID " + name)
                    require(
                        part.artifact == facade.artifact &&
                            partMetadata.facadeClassName == facade.name &&
                            associated.put(name, facade.name) == null
                    ) {
                        "MULTIFILE_PART_ASSOCIATION_INVALID facade=" + facade.name + " part=" + name
                    }
                }
            }
            owners.values.forEach { part ->
                val metadata =
                    part.metadata as? KotlinClassMetadata.MultiFileClassPart ?: return@forEach
                require(associated[part.name] == metadata.facadeClassName) {
                    "MULTIFILE_FACADE_ASSOCIATION_INVALID part=" +
                        part.name +
                        " facade=" +
                        metadata.facadeClassName
                }
            }
        }

        private fun sourceAnnotations(
            owner: Owner,
            member: String,
            path: String,
            values: List<KmAnnotation>,
            exposed: Boolean,
        ) {
            values.flatMap(::kotlinAnnotationReferences).forEach {
                reference(owner, member, path, sourceName(it), exposed)
            }
        }

        private fun annotationCarrier(
            owner: Owner,
            name: String,
            descriptor: String,
            values: List<KmAnnotation>,
            exposed: Boolean,
            label: String,
            required: Boolean,
            getter: MethodModel? = null,
        ) {
            val candidates =
                owners.values
                    .filter { physical ->
                        physical == owner ||
                            (owner.kmClass?.kind == ClassKind.INTERFACE &&
                                physical.metadata is KotlinClassMetadata.SyntheticClass &&
                                outer(physical) == owner.name &&
                                physical.artifact == owner.artifact)
                    }
                    .flatMap { physical ->
                        physical.model
                            .methods()
                            .filter {
                                it.methodName().stringValue() == name &&
                                    it.methodType().stringValue() == descriptor
                            }
                            .map { physical to it }
                    }
            if (candidates.isEmpty() && !required) return
            require(candidates.size == 1) {
                "SOURCE_ANNOTATION_CARRIER_AMBIGUOUS " + owner.name + ":" + label
            }
            val (physical, method) = candidates.single()
            if (!visible(method.flags().flagsMask()) && !exposed) return
            val generic = method.findAttribute(Attributes.signature()).orElse(null)
            val getterGeneric =
                getter?.findAttribute(Attributes.signature())?.orElse(null)?.asMethodSignature()
            val expectedGeneric =
                if (getterGeneric == null) MethodSignature.of(method.methodTypeSymbol())
                else
                    MethodSignature.of(
                        getterGeneric.typeParameters(),
                        emptyList(),
                        Signature.of(ClassDesc.ofDescriptor("V")),
                        *getterGeneric.arguments().toTypedArray(),
                    )
            require(
                (generic == null ||
                    generic.asMethodSignature().signatureString() ==
                        expectedGeneric.signatureString()) &&
                    method
                        .findAttribute(Attributes.exceptions())
                        .orElse(null)
                        ?.exceptions()
                        .orEmpty()
                        .isEmpty() &&
                    method.findAttribute(Attributes.annotationDefault()).isEmpty
            ) {
                "SOURCE_ANNOTATION_CARRIER_ATTRIBUTES_INVALID " + physical.name + ":" + label
            }
            val instructions =
                method.code().orElse(null)?.elementList().orEmpty().filterIsInstance<Instruction>()
            val key = methodKey(physical, name, descriptor)
            val allowed =
                values.flatMap(::kotlinAnnotationReferences).map(::sourceName).toSet() +
                    methodSignatureReferences(MethodSignature.of(method.methodTypeSymbol()))
            require(
                method.flags().flagsMask() in setOf(0x1009, 0x100c) &&
                    instructions.size == 1 &&
                    (instructions.single() as? ReturnInstruction)?.typeKind() == TypeKind.VOID &&
                    method.methodTypeSymbol().returnType().descriptorString() == "V"
            ) {
                "SOURCE_ANNOTATION_CARRIER_ROLE_INVALID " + key
            }
            (jvmReferences(method) - allowed).filter(::unsupported).forEach {
                fail(physical, key.toString(), "annotation carrier-only reference", it)
            }
            bind(physical, key, Declaration(key, exposed, label + " annotation carrier"))
        }

        private fun supported(name: String, visiting: Set<String> = emptySet()): Boolean {
            supportCache[name]?.let {
                return it
            }
            val owner = owners[name] ?: error("SDK_REFERENCE_MISSING owner=" + name)
            require(name !in visiting) { "ENCLOSING_CYCLE owner=" + name }
            var result =
                !implementationPackage(name) &&
                    annotations(owner.model).none { it.className().stringValue() == MARKER }
            if (owner.model.findAttribute(Attributes.enclosingMethod()).isPresent) result = false
            outer(owner)?.let { result = result && supported(it, visiting + name) }
            result =
                result &&
                    when (val metadata = owner.metadata) {
                        is KotlinClassMetadata.Class -> accessible(metadata.kmClass.visibility)
                        is KotlinClassMetadata.SyntheticClass -> false
                        is KotlinClassMetadata.MultiFileClassPart -> {
                            val facade =
                                owners[metadata.facadeClassName]
                                    ?: error("MULTIFILE_FACADE_MISSING " + name)
                            val parts =
                                facade.metadata as? KotlinClassMetadata.MultiFileClassFacade
                                    ?: error("MULTIFILE_FACADE_KIND_INVALID " + name)
                            require(name in parts.partClassNames) {
                                "MULTIFILE_ASSOCIATION_INVALID " + name
                            }
                            supported(facade.name, visiting + name)
                        }
                        is KotlinClassMetadata.MultiFileClassFacade,
                        is KotlinClassMetadata.FileFacade -> true
                        null -> {
                            val entry =
                                owner.model
                                    .findAttribute(Attributes.innerClasses())
                                    .orElse(null)
                                    ?.classes()
                                    .orEmpty()
                                    .singleOrNull { it.innerClass().asInternalName() == name }
                            visible(entry?.flagsMask() ?: owner.model.flags().flagsMask())
                        }
                        else -> false
                    }
            supportCache[name] = result
            return result
        }

        private fun validateReferences(owner: Owner) {
            // Constant-pool SDK references must resolve even when they belong to private
            // implementation bodies.
            owner.model.constantPool().forEach { entry ->
                if (entry is ClassEntry) {
                    val name = entry.asInternalName()
                    val refs =
                        if (name.startsWith("[")) signatureReferences(Signature.parseFrom(name))
                        else setOf(name)
                    refs.filter(::sdk).forEach {
                        require(it in owners) {
                            "SDK_REFERENCE_MISSING artifact=" +
                                owner.artifact.module +
                                " owner=" +
                                owner.name +
                                " type=" +
                                it
                        }
                    }
                }
            }
            outer(owner)?.let {
                require(it in owners || !sdk(it)) {
                    "SDK_ENCLOSING_MISSING " + owner.name + " outer=" + it
                }
            }
        }

        private fun source(owner: Owner) {
            val ownerSupported = supported(owner.name)
            val container = owner.container ?: return
            owner.kmClass?.let { km ->
                km.companionObject?.let { companionName ->
                    val targetName =
                        sourceNames[km.name + "." + companionName]
                            ?: error(
                                "COMPANION_SOURCE_OWNER_MISSING " + owner.name + ":" + companionName
                            )
                    val companion = owners.getValue(targetName)
                    require(
                        companion.kmClass?.kind == ClassKind.COMPANION_OBJECT &&
                            outer(companion) == owner.name
                    ) {
                        "COMPANION_SOURCE_OWNER_AMBIGUOUS " + owner.name
                    }
                    val descriptor = "L" + companion.name + ";"
                    val field =
                        owner.model.fields().singleOrNull {
                            it.fieldName().stringValue() == companionName &&
                                it.fieldType().stringValue() == descriptor
                        }
                            ?: error(
                                "COMPANION_SINGLETON_FIELD_MISSING " +
                                    owner.name +
                                    ":" +
                                    companionName
                            )
                    val private =
                        companion.kmClass!!.visibility in
                            setOf(Visibility.PRIVATE, Visibility.PRIVATE_TO_THIS)
                    require(field.flags().flagsMask() and 0x1f == if (private) 0x1a else 0x19) {
                        "COMPANION_SINGLETON_FLAGS_INVALID " + owner.name
                    }
                    val key = fieldKey(owner, companionName, descriptor)
                    bind(
                        owner,
                        key,
                        Declaration(
                            key,
                            ownerSupported && supported(companion.name),
                            "metadata companion singleton",
                            visibility = companion.kmClass!!.visibility,
                        ),
                    )
                }
                sourceChecks.add {
                    sourceAnnotations(
                        owner,
                        owner.name,
                        "class declaration annotation",
                        km.annotations,
                        ownerSupported,
                    )
                    km.typeParameters.forEach {
                        parameter(owner, owner.name, "class bound", it, ownerSupported)
                    }
                    km.supertypes.forEach {
                        type(owner, owner.name, "source supertype", it, ownerSupported)
                    }
                    km.sealedSubclasses.forEach {
                        reference(
                            owner,
                            owner.name,
                            "source permitted subtype",
                            sourceName(it),
                            ownerSupported,
                        )
                    }
                }
                km.constructors.forEach { constructor(owner, it, ownerSupported) }
            }
            container.functions.forEach { function(owner, it, ownerSupported) }
            container.properties.forEach { property(owner, it, ownerSupported) }
            container.typeAliases.forEach { alias ->
                val exposedAlias = ownerSupported && accessible(alias.visibility)
                if (alias.annotations.isNotEmpty())
                    annotationCarrier(
                        owner,
                        alias.name + "$" + "annotations",
                        "()V",
                        alias.annotations,
                        exposedAlias,
                        "typealias " + alias.name,
                        false,
                    )
                sourceChecks.add {
                    sourceAnnotations(
                        owner,
                        "typealias " + alias.name,
                        "alias declaration annotation",
                        alias.annotations,
                        exposedAlias,
                    )
                    val exposed = ownerSupported && accessible(alias.visibility)
                    type(
                        owner,
                        "typealias " + alias.name,
                        "underlying type",
                        alias.underlyingType,
                        exposed,
                    )
                    type(
                        owner,
                        "typealias " + alias.name,
                        "expanded type",
                        alias.expandedType,
                        exposed,
                    )
                    alias.typeParameters.forEach {
                        parameter(owner, alias.name, "alias bound", it, exposed)
                    }
                }
            }
        }

        private fun bind(
            owner: Owner,
            key: Key,
            declaration: Declaration,
            optional: Boolean = false,
        ) {
            val found =
                when (key.kind) {
                    "method" ->
                        owner.model.methods().count {
                            it.methodName().stringValue() == key.name &&
                                it.methodType().stringValue() == key.descriptor
                        }
                    else ->
                        owner.model.fields().count {
                            it.fieldName().stringValue() == key.name &&
                                it.fieldType().stringValue() == key.descriptor
                        }
                }
            if (optional && found == 0) return
            require(found == 1) {
                "DECLARATION_JVM_ASSOCIATION_INVALID symbol=" + key + " matches=" + found
            }
            require(declarations.put(key, declaration) == null) {
                "DECLARATION_JVM_ASSOCIATION_AMBIGUOUS symbol=" + key
            }
            if (declaration.supported)
                sourceChecks.add {
                    val member =
                        if (key.kind == "method")
                            owner.model.methods().single {
                                it.methodName().stringValue() == key.name &&
                                    it.methodType().stringValue() == key.descriptor
                            }
                        else
                            owner.model.fields().single {
                                it.fieldName().stringValue() == key.name &&
                                    it.fieldType().stringValue() == key.descriptor
                            }
                    checkMember(owner, key, member)
                }
        }

        private fun constructor(owner: Owner, value: KmConstructor, ownerSupported: Boolean) {
            val exposed = ownerSupported && accessible(value.visibility)
            val signature = value.signature
            val label = "constructor"
            sourceChecks.add {
                sourceAnnotations(
                    owner,
                    label,
                    "constructor declaration annotation",
                    value.annotations,
                    exposed,
                )
                value.valueParameters.forEach {
                    sourceAnnotations(
                        owner,
                        label,
                        "constructor parameter annotation " + it.name,
                        it.annotations,
                        exposed,
                    )
                    it.annotationParameterDefaultValue?.let { default ->
                        kotlinAnnotationValueReferences(default).forEach {
                            reference(
                                owner,
                                label,
                                "annotation parameter default",
                                sourceName(it),
                                exposed,
                            )
                        }
                    }
                    type(owner, label, "parameter " + it.name, it.type, exposed)
                    it.varargElementType?.let { t ->
                        type(owner, label, "vararg " + it.name, t, exposed)
                    }
                }
            }
            if (owner.kmClass?.kind == ClassKind.ANNOTATION_CLASS) return
            require(signature != null) { "CONSTRUCTOR_JVM_SIGNATURE_MISSING " + owner.name }
            val key = methodKey(owner, signature.name, signature.descriptor)
            bind(
                owner,
                key,
                Declaration(
                    key,
                    exposed,
                    label,
                    value.valueParameters.map { it.declaresDefaultValue },
                    constructor = true,
                    visibility = value.visibility,
                    parameterNames = value.valueParameters.map { it.name },
                    parameterNonNull =
                        value.valueParameters.map {
                            !it.type.isNullable && it.type.classifier is KmClassifier.Class
                        },
                ),
            )
        }

        @OptIn(kotlin.ExperimentalContextParameters::class)
        private fun function(owner: Owner, value: KmFunction, ownerSupported: Boolean) {
            val exposed = ownerSupported && accessible(value.visibility)
            val signature =
                value.signature
                    ?: error("FUNCTION_JVM_SIGNATURE_MISSING " + owner.name + ":" + value.name)
            val key = methodKey(owner, signature.name, signature.descriptor)
            val member = key.toString()
            sourceChecks.add {
                sourceAnnotations(
                    owner,
                    member,
                    "function declaration annotation",
                    value.annotations + value.extensionReceiverParameterAnnotations,
                    exposed,
                )
                type(owner, member, "return", value.returnType, exposed)
                value.receiverParameterType?.let { type(owner, member, "receiver", it, exposed) }
                value.contextParameters.forEach {
                    sourceAnnotations(
                        owner,
                        member,
                        "context parameter annotation " + it.name,
                        it.annotations,
                        exposed,
                    )
                    type(owner, member, "context " + it.name, it.type, exposed)
                }
                value.valueParameters.forEach {
                    sourceAnnotations(
                        owner,
                        member,
                        "value parameter annotation " + it.name,
                        it.annotations,
                        exposed,
                    )
                    type(owner, member, "parameter " + it.name, it.type, exposed)
                    it.varargElementType?.let { t ->
                        type(owner, member, "vararg " + it.name, t, exposed)
                    }
                }
                value.typeParameters.forEach {
                    parameter(owner, member, "function bound", it, exposed)
                }
            }
            bind(
                owner,
                key,
                Declaration(
                    key,
                    exposed,
                    value.name,
                    value.valueParameters.map { it.declaresDefaultValue },
                    value.isSuspend,
                    visibility = value.visibility,
                    parameterNames = value.valueParameters.map { it.name },
                    parameterNonNull =
                        value.valueParameters.map {
                            !it.type.isNullable && it.type.classifier is KmClassifier.Class
                        },
                ),
            )
        }

        @OptIn(kotlin.ExperimentalContextParameters::class)
        private fun property(owner: Owner, value: KmProperty, ownerSupported: Boolean) {
            val visibleProperty = ownerSupported && accessible(value.visibility)
            val getter = visibleProperty && accessible(value.getter.visibility)
            val setter = visibleProperty && value.setter?.let { accessible(it.visibility) } == true
            value.syntheticMethodForAnnotations?.let { signature ->
                val getterMethod =
                    value.getterSignature?.let { getterSignature ->
                        owner.model.methods().singleOrNull {
                            it.methodName().stringValue() == getterSignature.name &&
                                it.methodType().stringValue() == getterSignature.descriptor
                        }
                    }
                annotationCarrier(
                    owner,
                    signature.name,
                    signature.descriptor,
                    value.annotations + value.extensionReceiverParameterAnnotations,
                    getter || setter,
                    value.name,
                    true,
                    getterMethod,
                )
            }
            sourceChecks.add {
                sourceAnnotations(
                    owner,
                    value.name,
                    "property declaration annotation",
                    value.annotations + value.extensionReceiverParameterAnnotations,
                    getter || setter,
                )
                sourceAnnotations(
                    owner,
                    value.name,
                    "getter declaration annotation",
                    value.getter.annotations,
                    getter,
                )
                value.setter?.let {
                    sourceAnnotations(
                        owner,
                        value.name,
                        "setter declaration annotation",
                        it.annotations,
                        setter,
                    )
                }
                val exposed = getter || setter
                type(owner, value.name, "property type", value.returnType, exposed)
                value.receiverParameterType?.let {
                    type(owner, value.name, "property receiver", it, exposed)
                }
                value.contextParameters.forEach {
                    sourceAnnotations(
                        owner,
                        value.name,
                        "property context annotation " + it.name,
                        it.annotations,
                        exposed,
                    )
                    type(owner, value.name, "property context " + it.name, it.type, exposed)
                }
                value.typeParameters.forEach {
                    parameter(owner, value.name, "property bound", it, exposed)
                }
                value.setterParameter?.let {
                    sourceAnnotations(
                        owner,
                        value.name,
                        "setter parameter annotation",
                        it.annotations,
                        setter,
                    )
                    type(owner, value.name, "setter parameter", it.type, setter)
                }
            }
            value.getterSignature?.let {
                val key = methodKey(owner, it.name, it.descriptor)
                bind(
                    owner,
                    key,
                    Declaration(
                        key,
                        getter,
                        value.name + " getter",
                        visibility = value.getter.visibility,
                    ),
                )
            }
            value.setterSignature?.let {
                val key = methodKey(owner, it.name, it.descriptor)
                bind(
                    owner,
                    key,
                    Declaration(
                        key,
                        setter,
                        value.name + " setter",
                        visibility = value.setter?.visibility,
                    ),
                )
            }
            value.fieldSignature?.let { signature ->
                val physical =
                    if (
                        owner.model.fields().any {
                            it.fieldName().stringValue() == signature.name &&
                                it.fieldType().stringValue() == signature.descriptor
                        }
                    )
                        owner
                    else {
                        val parent = outer(owner)?.let(owners::get)
                        require(
                            owner.kmClass?.kind == ClassKind.COMPANION_OBJECT && parent != null
                        ) {
                            "PROPERTY_FIELD_ASSOCIATION_MISSING " + owner.name + ":" + value.name
                        }
                        val field =
                            parent.model.fields().singleOrNull {
                                it.fieldName().stringValue() == signature.name &&
                                    it.fieldType().stringValue() == signature.descriptor
                            }
                                ?: error(
                                    "COMPANION_FIELD_ASSOCIATION_MISSING " +
                                        owner.name +
                                        ":" +
                                        value.name
                                )
                        val explicitField =
                            annotations(field).any {
                                it.className().stringValue() == "Lkotlin/jvm/JvmField;"
                            }
                        val constant =
                            value.isConst &&
                                field.flags().flagsMask() and 24 == 24 &&
                                field.findAttribute(Attributes.constantValue()).isPresent
                        val privateBackingField =
                            !visible(field.flags().flagsMask()) &&
                                field.flags().flagsMask() and 8 != 0
                        require(explicitField || constant || privateBackingField) {
                            "COMPANION_FIELD_ROLE_AMBIGUOUS " + owner.name + ":" + value.name
                        }
                        parent
                    }
                val key = fieldKey(physical, signature.name, signature.descriptor)
                val field =
                    physical.model.fields().single {
                        it.fieldName().stringValue() == signature.name &&
                            it.fieldType().stringValue() == signature.descriptor
                    }
                bind(
                    physical,
                    key,
                    Declaration(
                        key,
                        visibleProperty && visible(field.flags().flagsMask()),
                        value.name + " field",
                        visibility = value.visibility,
                        sourceOwner = owner.name,
                    ),
                )
            }
        }

        @OptIn(kotlin.metadata.ExperimentalAnnotationsInMetadata::class)
        private fun type(
            owner: Owner,
            member: String,
            path: String,
            type: KmType,
            exposed: Boolean,
            visiting: Set<String> = emptySet(),
        ) {
            type.annotations.flatMap(::kotlinAnnotationReferences).forEach {
                reference(
                    owner,
                    member,
                    path + " metadata type annotation",
                    sourceName(it),
                    exposed,
                )
            }
            when (val classifier = type.classifier) {
                is KmClassifier.Class ->
                    reference(owner, member, path, sourceName(classifier.name), exposed)
                is KmClassifier.TypeAlias -> {
                    val alias = aliases[classifier.name]
                    if (alias == null)
                        require(!sdk(classifier.name)) { "SDK_ALIAS_MISSING " + classifier.name }
                    else {
                        require(classifier.name !in visiting) { "ALIAS_CYCLE " + classifier.name }
                        if (
                            exposed &&
                                (!supported(alias.owner.name) ||
                                    !accessible(alias.declaration.visibility))
                        ) {
                            fail(owner, member, path + " alias", alias.name)
                        }
                        type(
                            owner,
                            member,
                            path + " alias expansion",
                            alias.declaration.expandedType,
                            exposed,
                            visiting + classifier.name,
                        )
                    }
                }
                is KmClassifier.TypeParameter -> Unit
            }
            type.arguments.forEachIndexed { index, projection ->
                projection.type?.let {
                    type(owner, member, path + " argument[" + index + "]", it, exposed, visiting)
                }
            }
            type.outerType?.let { type(owner, member, path + " outer", it, exposed, visiting) }
            type.abbreviatedType?.let {
                type(owner, member, path + " abbreviation", it, exposed, visiting)
            }
            type.flexibleTypeUpperBound?.type?.let {
                type(owner, member, path + " flexible bound", it, exposed, visiting)
            }
        }

        @OptIn(kotlin.metadata.ExperimentalAnnotationsInMetadata::class)
        private fun parameter(
            owner: Owner,
            member: String,
            path: String,
            parameter: KmTypeParameter,
            exposed: Boolean,
        ) {
            parameter.annotations.flatMap(::kotlinAnnotationReferences).forEach {
                reference(
                    owner,
                    member,
                    path + " metadata type parameter annotation",
                    sourceName(it),
                    exposed,
                )
            }
            parameter.upperBounds.forEach {
                type(owner, member, path + " " + parameter.name, it, exposed)
            }
        }

        private fun reference(
            owner: Owner,
            member: String,
            path: String,
            reference: String,
            exposed: Boolean,
        ) {
            if (!sdk(reference)) return
            require(reference in owners) {
                "SDK_REFERENCE_MISSING artifact=" +
                    owner.artifact.module +
                    " owner=" +
                    owner.name +
                    " member=" +
                    member +
                    " path=" +
                    path +
                    " type=" +
                    reference
            }
            if (exposed && !supported(reference)) fail(owner, member, path, reference)
        }

        private fun sourceName(name: String): String = sourceNames[name] ?: name

        private fun checkHeader(owner: Owner) {
            val refs = linkedSetOf<String>()
            owner.model.superclass().ifPresent { refs.add(it.asInternalName()) }
            owner.model.interfaces().forEach { refs.add(it.asInternalName()) }
            owner.model.findAttribute(Attributes.signature()).ifPresent {
                val signature = it.asClassSignature()
                refs.addAll(classSignatureReferences(signature))
            }
            owner.model.findAttribute(Attributes.permittedSubclasses()).ifPresent { value ->
                value.permittedSubclasses().forEach { refs.add(it.asInternalName()) }
            }
            outer(owner)?.let(refs::add)
            refs.forEach {
                reference(owner, owner.name, "JVM class/supertype/bound/permitted/outer", it, true)
            }
            annotationReferences(owner.model).forEach {
                reference(owner, owner.name, "class annotation", it, true)
            }
            owner.model.findAttribute(Attributes.record()).ifPresent { record ->
                record.components().forEach { component ->
                    val names =
                        signatureReferences(
                            Signature.parseFrom(component.descriptor().stringValue())
                        ) +
                            component
                                .findAttribute(Attributes.signature())
                                .map { signatureReferences(it.asTypeSignature()) }
                                .orElse(emptySet())
                    names.forEach {
                        reference(
                            owner,
                            component.name().stringValue(),
                            "record component",
                            it,
                            true,
                        )
                    }
                    annotationReferences(component).forEach {
                        reference(
                            owner,
                            component.name().stringValue(),
                            "record annotation",
                            it,
                            true,
                        )
                    }
                }
            }
        }

        private fun checkMember(owner: Owner, key: Key, member: AttributedElement) {
            jvmReferences(member).forEach {
                reference(
                    owner,
                    key.toString(),
                    "JVM descriptor/generic/throws/annotation",
                    it,
                    true,
                )
            }
        }

        private fun interop(owner: Owner) {
            owner.model.methods().forEach { method ->
                val key =
                    methodKey(
                        owner,
                        method.methodName().stringValue(),
                        method.methodType().stringValue(),
                    )
                if (key in declarations || key in verifiedInterop) return@forEach
                val calls =
                    method
                        .code()
                        .orElse(null)
                        ?.elementList()
                        .orEmpty()
                        .filterIsInstance<InvokeInstruction>()
                val targets =
                    calls
                        .mapNotNull { invocation ->
                            val target =
                                owners[invocation.owner().asInternalName()]
                                    ?: return@mapNotNull null
                            val calledKey =
                                methodKey(
                                    target,
                                    invocation.name().stringValue(),
                                    invocation.type().stringValue(),
                                )
                            val source =
                                declarations[calledKey]
                                    ?: verifiedSources[calledKey]
                                    ?: return@mapNotNull null
                            calledKey to source
                        }
                        .distinct()
                if (targets.size != 1) return@forEach
                val (calledKey, source) = targets.single()
                val targetOwner = owners.getValue(calledKey.owner)
                val actualTarget =
                    targetOwner.model.methods().single {
                        it.methodName().stringValue() == calledKey.name &&
                            it.methodType().stringValue() == calledKey.descriptor
                    }
                val originalOwner = owners.getValue(source.key.owner)
                val originalTarget =
                    originalOwner.model.methods().single {
                        it.methodName().stringValue() == source.key.name &&
                            it.methodType().stringValue() == source.key.descriptor
                    }
                if (
                    annotations(originalTarget).any {
                        it.className().stringValue() == "Lkotlin/jvm/JvmStatic;"
                    } &&
                        pureCompanionForwarder(
                            owner,
                            method,
                            targetOwner,
                            source.copy(key = calledKey),
                        ) &&
                        forwardingAttributes(owner, key, method, actualTarget, emptyList())
                ) {
                    verifiedInterop[key] = "verified @JvmStatic companion forwarding"
                    verifiedSources[key] = source
                    if (source.supported) checkMember(owner, key, method)
                }
            }
        }

        private fun parameterSlots(parameters: List<ClassDesc>, first: Int): List<Int> {
            var slot = first
            return parameters.map { value ->
                slot.also { slot += if (value.descriptorString() in setOf("J", "D")) 2 else 1 }
            }
        }

        private fun defaultDispatchers(owner: Owner) {
            val targets =
                declarations.values.filter {
                    it.supported &&
                        it.key.owner == owner.name &&
                        it.key.kind == "method" &&
                        it.defaults.any { value -> value }
                }
            for (target in targets) {
                val original =
                    owner.model.methods().single {
                        it.methodName().stringValue() == target.key.name &&
                            it.methodType().stringValue() == target.key.descriptor
                    }
                if (
                    annotations(original).none {
                        it.className().stringValue() == "Lkotlin/jvm/JvmOverloads;"
                    }
                )
                    continue
                val originalType = original.methodTypeSymbol()
                val receiver =
                    if (!target.constructor && original.flags().flagsMask() and 8 == 0)
                        listOf(ClassDesc.ofDescriptor("L" + owner.name + ";"))
                    else emptyList()
                val fullArguments = receiver + originalType.parameterList()
                val maskCount = (target.defaults.size + 31) / 32
                val marker =
                    ClassDesc.ofDescriptor(
                        if (target.constructor) "Lkotlin/jvm/internal/DefaultConstructorMarker;"
                        else "Ljava/lang/Object;"
                    )
                val expected =
                    MethodTypeDesc.of(
                        originalType.returnType(),
                        fullArguments +
                            List(maskCount) { ClassDesc.ofDescriptor("I") } +
                            listOf(marker),
                    )
                for (method in
                    owner.model.methods().filter {
                        it.methodType().stringValue() == expected.descriptorString() &&
                            it.flags().flagsMask() and 0x1000 != 0
                    }) {
                    if ((method.flags().flagsMask() and 8 != 0) == target.constructor) continue
                    val code = method.code().orElse(null) ?: continue
                    val instructions = code.elementList().filterIsInstance<Instruction>()
                    val calls =
                        instructions.filterIsInstance<InvokeInstruction>().filter {
                            it.owner().asInternalName() == owner.name &&
                                it.name().stringValue() == target.key.name &&
                                it.type().stringValue() == target.key.descriptor
                        }
                    if (calls.size != 1) continue
                    val invocation = calls.single()
                    if (!validInvocation(invocation, owner.model, original)) continue
                    val tailArguments =
                        if (target.constructor)
                            listOf(ClassDesc.ofDescriptor("L" + owner.name + ";")) + fullArguments
                        else fullArguments
                    val tailType = MethodTypeDesc.of(originalType.returnType(), tailArguments)
                    val tailLength = tailArguments.size + 2
                    val tailStart = instructions.size - tailLength
                    if (
                        tailStart < 0 ||
                            !pureLoadsAndReturn(instructions.drop(tailStart), tailType, invocation)
                    )
                        continue
                    val key =
                        methodKey(
                            owner,
                            method.methodName().stringValue(),
                            method.methodType().stringValue(),
                        )
                    // This maps a supported source declaration only, so it grants no
                    // unsupported-type
                    // exemption. Its complete JVM signature/annotations are always checked.
                    checkMember(owner, key, method)
                    dispatchers[key] = target
                    verifiedInterop[key] =
                        "verified supported @JvmOverloads source defaults, exact dispatcher descriptor and source-target invocation"
                    verifiedSources[key] = target
                }
            }
        }

        private fun overloadMappings(target: Declaration): Map<String, List<Int>> {
            val descriptor = MethodTypeDesc.ofDescriptor(target.key.descriptor)
            val retained = descriptor.parameterList().indices.toMutableList()
            val offset = retained.size - target.defaults.size - if (target.suspend) 1 else 0
            require(offset >= 0) { "DEFAULT_PARAMETER_ASSOCIATION_INVALID " + target.key }
            val result = linkedMapOf<String, List<Int>>()
            for (index in target.defaults.indices.reversed()) {
                if (!target.defaults[index]) continue
                retained.remove(offset + index)
                result[
                    MethodTypeDesc.of(
                            descriptor.returnType(),
                            retained.map { descriptor.parameterType(it) },
                        )
                        .descriptorString()] = retained.toList()
            }
            return result
        }

        private fun overloadInterop(owner: Owner) {
            for (method in owner.model.methods()) {
                val key =
                    methodKey(
                        owner,
                        method.methodName().stringValue(),
                        method.methodType().stringValue(),
                    )
                if (key in declarations || key in dispatchers) continue
                val calls =
                    method
                        .code()
                        .orElse(null)
                        ?.elementList()
                        .orEmpty()
                        .filterIsInstance<InvokeInstruction>()
                val dispatchCalls = calls.mapNotNull { invocation ->
                    val dispatcherKey =
                        methodKey(
                            owner,
                            invocation.name().stringValue(),
                            invocation.type().stringValue(),
                        )
                    if (invocation.owner().asInternalName() != owner.name) null
                    else dispatchers[dispatcherKey]?.let { Triple(invocation, dispatcherKey, it) }
                }
                if (dispatchCalls.size != 1) continue
                val (invocation, dispatcherKey, source) = dispatchCalls.single()
                val dispatcher =
                    owner.model.methods().single {
                        it.methodName().stringValue() == dispatcherKey.name &&
                            it.methodType().stringValue() == dispatcherKey.descriptor
                    }
                if (!validInvocation(invocation, owner.model, dispatcher)) continue
                if (method.methodName().stringValue() != source.key.name) continue
                val original =
                    owner.model.methods().single {
                        it.methodName().stringValue() == source.key.name &&
                            it.methodType().stringValue() == source.key.descriptor
                    }
                if (
                    annotations(original).none {
                        it.className().stringValue() == "Lkotlin/jvm/JvmOverloads;"
                    }
                )
                    continue
                val kept = overloadMappings(source)[key.descriptor] ?: continue
                if (!overloadBody(owner, method, original, source, kept, invocation)) continue
                if (!forwardingAttributes(owner, key, method, original, emptyList(), kept)) continue
                verifiedInterop[key] =
                    "verified @JvmOverloads retained parameter names/nullability, default-mask/null-marker dispatcher chain"
                verifiedSources[key] = source
                if (source.supported) checkMember(owner, key, method)
            }
        }

        private fun overloadBody(
            owner: Owner,
            method: MethodModel,
            original: MethodModel,
            source: Declaration,
            kept: List<Int>,
            target: InvokeInstruction,
        ): Boolean {
            val instructions =
                method.code().orElse(null)?.elementList().orEmpty().filterIsInstance<Instruction>()
            var cursor = 0
            val first = if (method.flags().flagsMask() and 8 == 0) 1 else 0
            val slots = parameterSlots(method.methodTypeSymbol().parameterList(), first)
            val full = original.methodTypeSymbol().parameterList()
            val offset = full.size - source.defaults.size - if (source.suspend) 1 else 0
            // The only external calls admitted before the dispatch are exact compiler null checks
            // tied to a retained source value parameter's index, name and non-null metadata type.
            for ((shortIndex, fullIndex) in kept.withIndex()) {
                val valueIndex = fullIndex - offset
                if (
                    valueIndex !in source.parameterNames.indices ||
                        !source.parameterNonNull[valueIndex] ||
                        typeKind(full[fullIndex]) != TypeKind.REFERENCE
                )
                    continue
                val load = instructions.getOrNull(cursor) as? LoadInstruction
                val name = instructions.getOrNull(cursor + 1) as? ConstantInstruction
                val call = instructions.getOrNull(cursor + 2) as? InvokeInstruction
                if (
                    load?.slot() != slots[shortIndex] ||
                        load.typeKind() != TypeKind.REFERENCE ||
                        (name?.constantValue() as Any?) != source.parameterNames[valueIndex] ||
                        call?.opcode()?.name != "INVOKESTATIC" ||
                        call.isInterface() ||
                        call.owner().asInternalName() != "kotlin/jvm/internal/Intrinsics" ||
                        call.name().stringValue() != "checkNotNullParameter" ||
                        call.type().stringValue() != "(Ljava/lang/Object;Ljava/lang/String;)V"
                )
                    return false
                cursor += 3
            }
            if (source.constructor || original.flags().flagsMask() and 8 == 0) {
                val receiver = instructions.getOrNull(cursor++) as? LoadInstruction ?: return false
                if (receiver.slot() != 0 || receiver.typeKind() != TypeKind.REFERENCE) return false
            }
            for (index in full.indices) {
                val retained = kept.indexOf(index)
                if (retained >= 0) {
                    val load = instructions.getOrNull(cursor++) as? LoadInstruction ?: return false
                    if (load.slot() != slots[retained] || load.typeKind() != typeKind(full[index]))
                        return false
                } else {
                    val placeholder =
                        instructions.getOrNull(cursor++) as? ConstantInstruction ?: return false
                    val expected =
                        when (typeKind(full[index])) {
                            TypeKind.REFERENCE -> null
                            TypeKind.LONG -> 0L
                            TypeKind.DOUBLE -> 0.0
                            TypeKind.FLOAT -> 0.0f
                            else -> 0
                        }
                    if (expected == null) {
                        if (placeholder.opcode().name != "ACONST_NULL") return false
                    } else if (placeholder.constantValue() != expected) return false
                }
            }
            for (mask in 0 until (source.defaults.size + 31) / 32) {
                var expected = 0
                source.defaults.indices
                    .filter { it / 32 == mask && offset + it !in kept }
                    .forEach { expected = expected or (1 shl (it % 32)) }
                if (
                    ((instructions.getOrNull(cursor++) as? ConstantInstruction)?.constantValue()
                        as Any?) != expected
                )
                    return false
            }
            val marker = instructions.getOrNull(cursor++) as? ConstantInstruction ?: return false
            if (
                marker.opcode().name != "ACONST_NULL" ||
                    !sameTarget(instructions.getOrNull(cursor++), target)
            )
                return false
            val returned = instructions.getOrNull(cursor++) as? ReturnInstruction ?: return false
            return returned.typeKind() == typeKind(method.methodTypeSymbol().returnType()) &&
                cursor == instructions.size
        }

        private fun pureCompanionForwarder(
            owner: Owner,
            method: MethodModel,
            companion: Owner,
            target: Declaration,
        ): Boolean {
            if (
                companion.kmClass?.kind != ClassKind.COMPANION_OBJECT ||
                    outer(companion) != owner.name ||
                    method.flags().flagsMask() and 8 == 0 ||
                    method.methodName().stringValue() != target.key.name ||
                    method.methodType().stringValue() != target.key.descriptor
            )
                return false
            val code =
                method.code().orElse(null)?.elementList().orEmpty().filterIsInstance<Instruction>()
            val singleton = code.firstOrNull() as? FieldInstruction ?: return false
            val expectedName = owner.kmClass?.companionObject ?: return false
            if (
                singleton.opcode().name != "GETSTATIC" ||
                    singleton.owner().asInternalName() != owner.name ||
                    singleton.name().stringValue() != expectedName ||
                    singleton.type().stringValue() != "L" + companion.name + ";"
            )
                return false
            val invocation =
                code.filterIsInstance<InvokeInstruction>().singleOrNull() ?: return false
            if (
                invocation.owner().asInternalName() != companion.name ||
                    invocation.name().stringValue() != target.key.name ||
                    invocation.type().stringValue() != target.key.descriptor
            )
                return false
            val physicalTarget =
                companion.model.methods().singleOrNull {
                    it.methodName().stringValue() == target.key.name &&
                        it.methodType().stringValue() == target.key.descriptor
                } ?: return false
            return validInvocation(invocation, companion.model, physicalTarget) &&
                pureLoadsAndReturn(code.drop(1), method.methodTypeSymbol(), invocation)
        }

        private fun privateForwarder(owner: Owner, method: MethodModel): Boolean {
            val key =
                methodKey(
                    owner,
                    method.methodName().stringValue(),
                    method.methodType().stringValue(),
                )
            val code = method.code().orElse(null) ?: return false
            // Flags corroborate a lowering; they never grant an exemption without its exact target,
            // source visibility, receiver/descriptor, signature attributes and instruction proof.
            if (method.flags().flagsMask() and 0x1008 != 0x1008) return false
            val instructions = code.elementList().filterIsInstance<Instruction>()
            val calls = instructions.filterIsInstance<InvokeInstruction>()
            val fields = instructions.filterIsInstance<FieldInstruction>()
            if (calls.size == 1 && fields.isEmpty()) {
                val invocation = calls.single()
                val targetOwner = owners[invocation.owner().asInternalName()] ?: return false
                val target =
                    declarations[
                        methodKey(
                            targetOwner,
                            invocation.name().stringValue(),
                            invocation.type().stringValue(),
                        )] ?: return false
                if (
                    target.supported ||
                        target.constructor ||
                        target.visibility !in setOf(Visibility.PRIVATE, Visibility.PRIVATE_TO_THIS)
                )
                    return false
                val original =
                    targetOwner.model.methods().single {
                        it.methodName().stringValue() == target.key.name &&
                            it.methodType().stringValue() == target.key.descriptor
                    }
                if (!validInvocation(invocation, targetOwner.model, original)) return false
                val descriptor = MethodTypeDesc.ofDescriptor(target.key.descriptor)
                val receiver =
                    if (original.flags().flagsMask() and 8 == 0)
                        listOf(ClassDesc.ofDescriptor("L" + targetOwner.name + ";"))
                    else emptyList()
                val expected =
                    MethodTypeDesc.of(
                        descriptor.returnType(),
                        receiver + descriptor.parameterList(),
                    )
                if (
                    key.descriptor != expected.descriptorString() ||
                        !pureLoadsAndReturn(instructions, expected, invocation)
                )
                    return false
                if (!forwardingAttributes(owner, key, method, original, receiver)) return false
                verifiedInterop[key] =
                    "verified private metadata target, exact receiver and pure load/invoke/return instructions"
                return true
            }
            if (calls.isEmpty() && fields.size == 1) {
                val instruction = fields.single()
                val targetOwner = owners[instruction.owner().asInternalName()] ?: return false
                val target =
                    declarations[
                        fieldKey(
                            targetOwner,
                            instruction.name().stringValue(),
                            instruction.type().stringValue(),
                        )] ?: return false
                if (
                    target.supported ||
                        target.visibility !in setOf(Visibility.PRIVATE, Visibility.PRIVATE_TO_THIS)
                )
                    return false
                val field =
                    targetOwner.model.fields().single {
                        it.fieldName().stringValue() == target.key.name &&
                            it.fieldType().stringValue() == target.key.descriptor
                    }
                if (!validFieldAccess(instruction, targetOwner.model, field)) return false
                val receiver =
                    if (field.flags().flagsMask() and 8 == 0)
                        listOf(ClassDesc.ofDescriptor("L" + targetOwner.name + ";"))
                    else emptyList()
                val type = ClassDesc.ofDescriptor(target.key.descriptor)
                val get = instruction.opcode().name in setOf("GETFIELD", "GETSTATIC")
                val set = instruction.opcode().name in setOf("PUTFIELD", "PUTSTATIC")
                if (!get && !set) return false
                val expected =
                    MethodTypeDesc.of(
                        if (get) type else ClassDesc.ofDescriptor("V"),
                        receiver + if (get) emptyList() else listOf(type),
                    )
                if (
                    key.descriptor != expected.descriptorString() ||
                        !pureLoadsAndReturn(instructions, expected, instruction)
                )
                    return false
                if (!forwardingAttributes(owner, key, method, field, receiver)) return false
                verifiedInterop[key] =
                    "verified private metadata backing field and pure load/field/return instructions"
                return true
            }
            return false
        }

        private fun forwardingAttributes(
            owner: Owner,
            key: Key,
            wrapper: MethodModel,
            target: AttributedElement,
            receiver: List<ClassDesc>,
            keptParameters: List<Int>? = null,
        ): Boolean {
            // A compiler-only wrapper may not introduce an unsupported generic bound, exception or
            // annotation value absent from the exact private declaration it forwards.
            val extraAnnotations = annotationReferences(wrapper) - annotationReferences(target)
            if (extraAnnotations.any(::unsupported)) {
                extraAnnotations.filter(::unsupported).forEach {
                    fail(owner, key.toString(), "wrapper-only annotation", it)
                }
                return false
            }
            val wrapperExceptions =
                wrapper
                    .findAttribute(Attributes.exceptions())
                    .orElse(null)
                    ?.exceptions()
                    .orEmpty()
                    .map { it.asInternalName() }
                    .toSet()
            val targetExceptions =
                target
                    .findAttribute(Attributes.exceptions())
                    .orElse(null)
                    ?.exceptions()
                    .orEmpty()
                    .map { it.asInternalName() }
                    .toSet()
            if ((wrapperExceptions - targetExceptions).any(::unsupported)) {
                (wrapperExceptions - targetExceptions).filter(::unsupported).forEach {
                    fail(owner, key.toString(), "wrapper-only declared exception", it)
                }
                return false
            }
            val actual = wrapper.findAttribute(Attributes.signature()).orElse(null) ?: return true
            val expected =
                when (target) {
                    is MethodModel -> {
                        val original =
                            target
                                .findAttribute(Attributes.signature())
                                .map { it.asMethodSignature() }
                                .orElse(MethodSignature.of(target.methodTypeSymbol()))
                        MethodSignature.of(
                            original.typeParameters(),
                            original.throwableSignatures(),
                            original.result(),
                            *(receiver.map(Signature::of) +
                                    original.arguments().filterIndexed { index, _ ->
                                        keptParameters == null || index in keptParameters
                                    })
                                .toTypedArray(),
                        )
                    }
                    is java.lang.classfile.FieldModel -> {
                        val field =
                            target
                                .findAttribute(Attributes.signature())
                                .map { it.asTypeSignature() }
                                .orElse(Signature.of(target.fieldTypeSymbol()))
                        val get = wrapper.methodTypeSymbol().returnType().descriptorString() != "V"
                        MethodSignature.of(
                            if (get) field else Signature.of(ClassDesc.ofDescriptor("V")),
                            *(receiver.map(Signature::of) + if (get) emptyList() else listOf(field))
                                .toTypedArray(),
                        )
                    }
                    else -> return false
                }
            if (actual.asMethodSignature().signatureString() != expected.signatureString()) {
                (methodSignatureReferences(actual.asMethodSignature()) -
                        methodSignatureReferences(expected))
                    .filter(::unsupported)
                    .forEach { fail(owner, key.toString(), "wrapper-only generic signature", it) }
                return false
            }
            return true
        }

        private fun unsupported(name: String): Boolean = sdk(name) && !supported(name)

        private fun fail(
            owner: Owner,
            member: String,
            path: String,
            type: String,
            reason: String = "SUPPORTED_SIGNATURE_LEAK",
        ) {
            issues.add(
                reason +
                    " (artifact=" +
                    owner.artifact.module +
                    ", jar=" +
                    owner.artifact.jar +
                    ", owner=" +
                    owner.name +
                    ", member=" +
                    member +
                    ", path=" +
                    path +
                    ", unsupported=" +
                    type +
                    ")"
            )
        }

        private fun methodKey(owner: Owner, name: String, descriptor: String) =
            Key(owner.artifact.module, owner.name, "method", name, descriptor)

        private fun fieldKey(owner: Owner, name: String, descriptor: String) =
            Key(owner.artifact.module, owner.name, "field", name, descriptor)
    }

    private fun resolved(path: Path): Path {
        val absolute = path.toAbsolutePath().normalize()
        if (Files.exists(absolute, java.nio.file.LinkOption.NOFOLLOW_LINKS))
            return absolute.toRealPath()
        return absolute.parent?.let { resolved(it).resolve(absolute.fileName) } ?: absolute
    }

    private fun aliases(output: Path, input: Path): Boolean =
        resolved(output) == resolved(input) ||
            (Files.exists(output) && Files.exists(input) && Files.isSameFile(output, input))

    private fun sha(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun sdk(name: String): Boolean =
        name.split('/').let { it.size > 3 && it.take(3) == listOf("gg", "grounds", "dialogue") }

    private fun implementationPackage(name: String): Boolean =
        "internal" in name.substringBeforeLast('/').split('/')

    private fun visible(flags: Int): Boolean = flags and 5 != 0

    private fun accessible(visibility: Visibility): Boolean =
        visibility == Visibility.PUBLIC || visibility == Visibility.PROTECTED

    private const val MARKER = "Lgg/grounds/dialogue/core/InternalDialogueApi;"

    private fun metadata(annotation: Annotation): Metadata {
        val values =
            annotation.elements().associate {
                it.name().stringValue() to annotationValue(it.value())
            }
        return Proxy.newProxyInstance(
            Metadata::class.java.classLoader,
            arrayOf(Metadata::class.java),
        ) { _, method, _ ->
            val value = values[method.name] ?: method.defaultValue
            when (method.returnType) {
                IntArray::class.java ->
                    (value as? List<*>)?.map { it as Int }?.toIntArray() ?: value
                Array<String>::class.java ->
                    (value as? List<*>)?.map { it as String }?.toTypedArray() ?: value
                else -> value
            }
        } as Metadata
    }

    private fun annotationValue(value: AnnotationValue): Any =
        when (value) {
            is AnnotationValue.OfInt -> value.intValue()
            is AnnotationValue.OfString -> value.stringValue()
            is AnnotationValue.OfArray -> value.values().map(::annotationValue)
            else -> error("METADATA_ANNOTATION_VALUE_INVALID " + value)
        }
}
