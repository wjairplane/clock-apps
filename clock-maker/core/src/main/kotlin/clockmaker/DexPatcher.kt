package clockmaker

import org.jf.dexlib2.Opcodes
import org.jf.dexlib2.dexbacked.DexBackedDexFile
import org.jf.dexlib2.iface.instruction.Instruction
import org.jf.dexlib2.iface.instruction.ReferenceInstruction
import org.jf.dexlib2.iface.instruction.formats.Instruction21c
import org.jf.dexlib2.iface.instruction.formats.Instruction31c
import org.jf.dexlib2.iface.reference.StringReference
import org.jf.dexlib2.iface.value.EncodedValue
import org.jf.dexlib2.iface.value.StringEncodedValue
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21c
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction31c
import org.jf.dexlib2.immutable.reference.ImmutableStringReference
import org.jf.dexlib2.immutable.value.ImmutableStringEncodedValue
import org.jf.dexlib2.rewriter.DexRewriter
import org.jf.dexlib2.rewriter.Rewriter
import org.jf.dexlib2.rewriter.RewriterModule
import org.jf.dexlib2.rewriter.Rewriters
import org.jf.dexlib2.writer.io.MemoryDataStore
import org.jf.dexlib2.writer.pool.DexPool

/** Rewrites string constants (const-string, annotation/static string values) in a dex file. */
object DexPatcher {
    /** Returns the rewritten dex, or null when no string needs to change. */
    fun patch(dex: ByteArray, names: Names): ByteArray? {
        val version = String(dex, 4, 3).toIntOrNull() ?: 35
        val opcodes = Opcodes.forDexVersion(version)
        val file = DexBackedDexFile(opcodes, dex)
        var any = false
        val section = file.stringSection
        for (i in 0 until section.size) if (names.map(section[i]) != null) { any = true; break }
        if (!any) return null

        val module = object : RewriterModule() {
            override fun getInstructionRewriter(rewriters: Rewriters): Rewriter<Instruction> = Rewriter { insn ->
                if (insn is ReferenceInstruction && insn.reference is StringReference) {
                    val old = (insn.reference as StringReference).string
                    val new = names.map(old)
                    if (new != null) {
                        val ref = ImmutableStringReference(new)
                        when (insn) {
                            is Instruction21c -> return@Rewriter ImmutableInstruction21c(insn.opcode, insn.registerA, ref)
                            is Instruction31c -> return@Rewriter ImmutableInstruction31c(insn.opcode, insn.registerA, ref)
                        }
                    }
                }
                insn
            }

            override fun getEncodedValueRewriter(rewriters: Rewriters): Rewriter<EncodedValue> = Rewriter { v ->
                if (v is StringEncodedValue) names.map(v.value)?.let { return@Rewriter ImmutableStringEncodedValue(it) }
                // other value kinds (arrays, annotations) are rewritten by the default rewriter
                org.jf.dexlib2.rewriter.EncodedValueRewriter(rewriters).rewrite(v)
            }
        }
        val rewritten = DexRewriter(module).dexFileRewriter.rewrite(file)
        val store = MemoryDataStore()
        DexPool.writeTo(store, rewritten)
        return store.data
    }
}
