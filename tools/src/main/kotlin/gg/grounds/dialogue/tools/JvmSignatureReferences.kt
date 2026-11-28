package gg.grounds.dialogue.tools

import java.lang.classfile.Annotation
import java.lang.classfile.AnnotationValue
import java.lang.classfile.AttributedElement
import java.lang.classfile.Attributes
import java.lang.classfile.ClassSignature
import java.lang.classfile.MethodModel
import java.lang.classfile.MethodSignature
import java.lang.classfile.Signature

/** Stateless traversal of JVM descriptors, generic signatures and annotation-carried types. */
internal fun annotations(element: AttributedElement): List<Annotation> =
    element
        .findAttribute(Attributes.runtimeVisibleAnnotations())
        .orElse(null)
        ?.annotations()
        .orEmpty() +
        element
            .findAttribute(Attributes.runtimeInvisibleAnnotations())
            .orElse(null)
            ?.annotations()
            .orEmpty()

internal fun signatureReferences(signature: Signature): Set<String> =
    when (signature) {
        is Signature.ClassTypeSig ->
            setOf(signature.classDesc().descriptorString().removePrefix("L").removeSuffix(";")) +
                signature.outerType().map(::signatureReferences).orElse(emptySet()) +
                signature.typeArgs().filterIsInstance<Signature.TypeArg.Bounded>().flatMap {
                    signatureReferences(it.boundType())
                }
        is Signature.ArrayTypeSig -> signatureReferences(signature.componentSignature())
        else -> emptySet()
    }

internal fun boundsReferences(parameters: List<Signature.TypeParam>): Set<String> =
    parameters
        .flatMap { parameter ->
            parameter.classBound().map(::signatureReferences).orElse(emptySet()) +
                parameter.interfaceBounds().flatMap(::signatureReferences)
        }
        .toSet()

internal fun classSignatureReferences(signature: ClassSignature): Set<String> =
    boundsReferences(signature.typeParameters()) +
        signatureReferences(signature.superclassSignature()) +
        signature.superinterfaceSignatures().flatMap(::signatureReferences)

internal fun methodSignatureReferences(signature: MethodSignature): Set<String> =
    boundsReferences(signature.typeParameters()) +
        signature.arguments().flatMap(::signatureReferences) +
        signatureReferences(signature.result()) +
        signature.throwableSignatures().flatMap(::signatureReferences)

internal fun jvmReferences(element: AttributedElement): Set<String> {
    val references = linkedSetOf<String>()
    when (element) {
        is MethodModel -> {
            references.addAll(
                methodSignatureReferences(MethodSignature.of(element.methodTypeSymbol()))
            )
            element.findAttribute(Attributes.signature()).ifPresent {
                references.addAll(methodSignatureReferences(it.asMethodSignature()))
            }
            element.findAttribute(Attributes.exceptions()).ifPresent { value ->
                value.exceptions().forEach { references.add(it.asInternalName()) }
            }
        }
        is java.lang.classfile.FieldModel -> {
            references.addAll(signatureReferences(Signature.of(element.fieldTypeSymbol())))
            element.findAttribute(Attributes.signature()).ifPresent {
                references.addAll(signatureReferences(it.asTypeSignature()))
            }
        }
        else -> Unit
    }
    references.addAll(annotationReferences(element))
    return references
}

internal fun annotationReferences(annotation: Annotation): Set<String> =
    signatureReferences(Signature.parseFrom(annotation.className().stringValue())) +
        annotation.elements().flatMap { annotationValueReferences(it.value()) }

internal fun annotationValueReferences(value: AnnotationValue): Set<String> =
    when (value) {
        is AnnotationValue.OfClass ->
            signatureReferences(Signature.parseFrom(value.className().stringValue()))
        is AnnotationValue.OfEnum ->
            signatureReferences(Signature.parseFrom(value.className().stringValue()))
        is AnnotationValue.OfAnnotation -> annotationReferences(value.annotation())
        is AnnotationValue.OfArray -> value.values().flatMap(::annotationValueReferences).toSet()
        else -> emptySet()
    }

internal fun annotationReferences(element: AttributedElement): Set<String> {
    val typeAnnotations =
        element
            .findAttribute(Attributes.runtimeVisibleTypeAnnotations())
            .orElse(null)
            ?.annotations()
            .orEmpty() +
            element
                .findAttribute(Attributes.runtimeInvisibleTypeAnnotations())
                .orElse(null)
                ?.annotations()
                .orEmpty()
    val parameterAnnotations =
        element
            .findAttribute(Attributes.runtimeVisibleParameterAnnotations())
            .orElse(null)
            ?.parameterAnnotations()
            .orEmpty()
            .flatten() +
            element
                .findAttribute(Attributes.runtimeInvisibleParameterAnnotations())
                .orElse(null)
                ?.parameterAnnotations()
                .orEmpty()
                .flatten()
    val defaults =
        element
            .findAttribute(Attributes.annotationDefault())
            .map { annotationValueReferences(it.defaultValue()) }
            .orElse(emptySet())
    return (annotations(element) + typeAnnotations.map { it.annotation() } + parameterAnnotations)
        .flatMap { annotationReferences(it) }
        .toSet() + defaults
}
