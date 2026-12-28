package app.undertone.link

import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction35c
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.dexlib2.dexbacked.DexBackedMethod
import com.android.tools.smali.dexlib2.dexbacked.instruction.DexBackedInstruction
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.immutable.ImmutableClassDef
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference
import com.android.tools.smali.dexlib2.writer.io.MemoryDataStore
import com.android.tools.smali.dexlib2.writer.pool.DexPool

/**
 * Finds the places where an app reads its microphone and points them at the stand-ins in `app.undertone.guest.Mic`.
 *
 * Only the few classes that touch the microphone are rewritten. They go into a new code file placed in front of the
 * app's own, and Android uses the first copy of a class it finds, so everything the app shipped with stays as it was.
 */
class Rewrite {
    /** How many microphone reads were found. */
    var reads = 0; private set
    /** The app checks its own copy with Google Play and refuses to run once changed. */
    var guarded = false; private set
    private val changed = LinkedHashMap<String, ClassDef>()

    fun look(dex: ByteArray) {
        val file = DexBackedDexFile(null, dex)
        if (file.typeReferences.any { it.type.startsWith("Lcom/pairip/") }) guarded = true
        val recorders = file.classes.filter { it.superclass == RECORDER }.map { it.type }.toHashSet() + RECORDER
        val wanted = file.methodSection.withIndex().filter { (_, m) -> isTarget(m, recorders) }.map { it.index }.toHashSet()
        if (wanted.isEmpty()) return
        for (c in file.classes) {
            if (c.type in changed || c.methods.none { m -> calls(m, wanted) }) continue
            // Many apps ask about unrelated features; only questions about the fast microphone route matter.
            val fast = c.methods.any { m -> m.implementation?.instructions?.any { (it as? ReferenceInstruction)?.reference.let { r -> r is StringReference && r.string.startsWith("android.hardware.audio.") } } == true }
            var hits = 0
            fun redirect(m: Method): Method {
                val code = m.implementation ?: return m
                val body = MutableMethodImplementation(code); var touched = false
                for ((i, ins) in body.instructions.withIndex()) {
                    val r = (ins as? ReferenceInstruction)?.reference as? MethodReference ?: continue
                    if (!isTarget(r, recorders) || (r.name == "hasSystemFeature" && !fast)) continue
                    // A virtual call passes the object first, just as a static call passes its first argument, so the registers stay the same.
                    val to = ImmutableMethodReference(MIC, r.name, listOf(if (r.name == "hasSystemFeature") PACKAGES else RECORDER) + r.parameterTypes, r.returnType)
                    val new = when {
                        ins is BuilderInstruction35c && ins.opcode == Opcode.INVOKE_VIRTUAL -> BuilderInstruction35c(Opcode.INVOKE_STATIC, ins.registerCount, ins.registerC, ins.registerD, ins.registerE, ins.registerF, ins.registerG, to)
                        ins is BuilderInstruction3rc && ins.opcode == Opcode.INVOKE_VIRTUAL_RANGE -> BuilderInstruction3rc(Opcode.INVOKE_STATIC_RANGE, ins.startRegister, ins.registerCount, to)
                        else -> continue
                    }
                    body.replaceInstruction(i, new); touched = true; hits++; if (r.name == "read") reads++
                }
                return if (!touched) m else ImmutableMethod(m.definingClass, m.name, m.parameters, m.returnType, m.accessFlags, m.annotations, m.hiddenApiRestrictions, body)
            }
            val direct = c.directMethods.map(::redirect); val virtual = c.virtualMethods.map(::redirect)
            if (hits > 0) changed[c.type] = ImmutableClassDef(c.type, c.accessFlags, c.superclass, c.interfaces, c.sourceFile, c.annotations, c.staticFields, c.instanceFields, direct, virtual)
        }
    }

    /** The new code file: the rewritten classes and the stand-ins from [guest]. */
    fun write(guest: ByteArray, api: Int): ByteArray {
        val pool = DexPool(Opcodes.forApi(api.coerceIn(26, 28))) // the oldest format that holds everything these classes may use
        DexBackedDexFile(null, guest).classes.forEach(pool::internClass)
        changed.values.forEach(pool::internClass)
        return MemoryDataStore().also(pool::writeTo).data
    }

    private fun calls(m: DexBackedMethod, wanted: Set<Int>): Boolean = m.implementation?.instructions?.any { i ->
        (i.opcode == Opcode.INVOKE_VIRTUAL || i.opcode == Opcode.INVOKE_VIRTUAL_RANGE) && i is DexBackedInstruction && i.dexFile.dataBuffer.readUshort(i.instructionStart + 2) in wanted
    } == true
    private fun isTarget(m: MethodReference, recorders: Set<String>) = when (m.name) {
        "read", "startRecording" -> m.definingClass in recorders
        "hasSystemFeature" -> m.definingClass == PACKAGES
        else -> false
    }
    private companion object { const val MIC = "Lapp/undertone/guest/Mic;"; const val RECORDER = "Landroid/media/AudioRecord;"; const val PACKAGES = "Landroid/content/pm/PackageManager;" }
}
