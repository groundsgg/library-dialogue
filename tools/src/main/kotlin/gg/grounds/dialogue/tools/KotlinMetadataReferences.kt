package gg.grounds.dialogue.tools

import kotlin.metadata.KmAnnotation
import kotlin.metadata.KmAnnotationArgument

/** Source metadata can retain annotation-carried types erased from the JVM signature attributes. */
internal fun kotlinAnnotationReferences(annotation: KmAnnotation): Set<String> =
    setOf(annotation.className) +
        annotation.arguments.values.flatMap(::kotlinAnnotationValueReferences)

internal fun kotlinAnnotationValueReferences(value: KmAnnotationArgument): Set<String> =
    when (value) {
        is KmAnnotationArgument.KClassValue -> setOf(value.className)
        is KmAnnotationArgument.ArrayKClassValue -> setOf(value.className)
        is KmAnnotationArgument.EnumValue -> setOf(value.enumClassName)
        is KmAnnotationArgument.AnnotationValue -> kotlinAnnotationReferences(value.annotation)
        is KmAnnotationArgument.ArrayValue ->
            value.elements.flatMap(::kotlinAnnotationValueReferences).toSet()
        else -> emptySet()
    }
