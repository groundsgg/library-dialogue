package gg.grounds.dialogue.tools

import java.lang.classfile.Instruction
import java.lang.classfile.TypeKind
import java.lang.classfile.instruction.FieldInstruction
import java.lang.classfile.instruction.InvokeInstruction
import java.lang.classfile.instruction.LoadInstruction
import java.lang.classfile.instruction.ReturnInstruction
import java.lang.constant.ClassDesc
import java.lang.constant.MethodTypeDesc

/** Exact instruction identities and pure load/forward/return checks; no policy or mutable state. */
internal fun sameTarget(actual: Instruction?, expected: Instruction): Boolean =
    when {
        actual is InvokeInstruction && expected is InvokeInstruction ->
            actual.opcode() == expected.opcode() &&
                actual.owner().asInternalName() == expected.owner().asInternalName() &&
                actual.name().stringValue() == expected.name().stringValue() &&
                actual.type().stringValue() == expected.type().stringValue() &&
                actual.isInterface() == expected.isInterface()
        actual is FieldInstruction && expected is FieldInstruction ->
            actual.opcode() == expected.opcode() &&
                actual.owner().asInternalName() == expected.owner().asInternalName() &&
                actual.name().stringValue() == expected.name().stringValue() &&
                actual.type().stringValue() == expected.type().stringValue()
        else -> false
    }

internal fun pureLoadsAndReturn(
    instructions: List<Instruction>,
    descriptor: MethodTypeDesc,
    target: Instruction,
): Boolean {
    val parameters = descriptor.parameterList()
    if (
        instructions.size != parameters.size + 2 ||
            !sameTarget(instructions[parameters.size], target)
    )
        return false
    var slot = 0
    parameters.forEachIndexed { index, parameter ->
        val load = instructions[index] as? LoadInstruction ?: return false
        if (load.slot() != slot || load.typeKind() != typeKind(parameter)) return false
        slot += if (parameter.descriptorString() in setOf("J", "D")) 2 else 1
    }
    return (instructions.last() as? ReturnInstruction)?.typeKind() ==
        typeKind(descriptor.returnType())
}

internal fun typeKind(type: ClassDesc): TypeKind =
    when (type.descriptorString().first()) {
        'L',
        '[' -> TypeKind.REFERENCE
        'J' -> TypeKind.LONG
        'D' -> TypeKind.DOUBLE
        'F' -> TypeKind.FLOAT
        'V' -> TypeKind.VOID
        else -> TypeKind.INT
    }

/** Invocation/field kind comes from the resolved target, never the observed wrapper instruction. */
internal fun validInvocation(
    call: InvokeInstruction,
    owner: java.lang.classfile.ClassModel,
    target: java.lang.classfile.MethodModel,
): Boolean {
    val isInterface = owner.flags().flagsMask() and 0x200 != 0
    val opcode =
        when {
            target.flags().flagsMask() and 8 != 0 -> "INVOKESTATIC"
            target.methodName().stringValue() == "<init>" ||
                target.flags().flagsMask() and 2 != 0 -> "INVOKESPECIAL"
            isInterface -> "INVOKEINTERFACE"
            else -> "INVOKEVIRTUAL"
        }
    return call.opcode().name == opcode &&
        call.isInterface() == isInterface &&
        call.owner().asInternalName() == owner.thisClass().asInternalName() &&
        call.name().stringValue() == target.methodName().stringValue() &&
        call.type().stringValue() == target.methodType().stringValue()
}

internal fun validFieldAccess(
    access: FieldInstruction,
    owner: java.lang.classfile.ClassModel,
    target: java.lang.classfile.FieldModel,
): Boolean {
    val operation =
        when (access.opcode().name) {
            "GETFIELD",
            "GETSTATIC" -> "GET"
            "PUTFIELD",
            "PUTSTATIC" -> "PUT"
            else -> return false
        }
    val opcode = operation + if (target.flags().flagsMask() and 8 != 0) "STATIC" else "FIELD"
    return access.opcode().name == opcode &&
        access.owner().asInternalName() == owner.thisClass().asInternalName() &&
        access.name().stringValue() == target.fieldName().stringValue() &&
        access.type().stringValue() == target.fieldType().stringValue()
}
