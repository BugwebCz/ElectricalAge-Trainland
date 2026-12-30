package mods.eln.sixnode.customchip

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** Why a design cannot run. [text] is an I18N key with `%1$` for [arg]. */
class ChipProgramException(val text: String, val arg: String = "") : Exception(text.replace("%1$", arg))

/** Block kinds of the TrainLand "Fabrik" chip designer. Names, inputs and limits are the file format: do not rename. */
internal enum class BlockType(val inputs: List<String>, val params: List<Param> = emptyList(), val hasOutput: Boolean = true) {
    VSTUP(emptyList(), listOf(Param("pin", 0.0, 0.0, 3.0, true))),
    VYSTUP(listOf("a"), listOf(Param("pin", 0.0, 0.0, 3.0, true)), false),
    KONST(emptyList(), listOf(Param("hodnota", 1.0, 0.0, 1.0))),
    AND(listOf("a", "b", "c")),
    OR(listOf("a", "b", "c")),
    NAND(listOf("a", "b", "c")),
    NOR(listOf("a", "b", "c")),
    XOR(listOf("a", "b", "c")),
    XNOR(listOf("a", "b", "c")),
    NOT(listOf("a")),
    PAL(listOf("a", "b", "c"), listOf(Param("tabulka", 128.0, 0.0, 255.0, true))),
    RS(listOf("s", "r")),
    D(listOf("d", "clk", "r")),
    JK(listOf("j", "clk", "k")),
    SCHMITT(listOf("a"), listOf(Param("dole", 0.3, 0.0, 1.0), Param("nahore", 0.7, 0.0, 1.0))),
    OSC(emptyList(), listOf(Param("f", 1.0, 0.0, 5.0))),
    SIN(listOf("f"), listOf(Param("f", 1.0, 0.0, 5.0), Param("min", 0.0, 0.0, 1.0), Param("max", 1.0, 0.0, 1.0))),
    PILA(listOf("f"), listOf(Param("f", 1.0, 0.0, 5.0), Param("min", 0.0, 0.0, 1.0), Param("max", 1.0, 0.0, 1.0))),
    OPAMP(listOf("p", "n"), listOf(Param("zisk", 1000.0, 0.0, 1000.0))),
    ZESIL(listOf("a"), listOf(Param("zisk", 1.0, -100.0, 100.0))),
    VCA(listOf("a", "g"), listOf(Param("zisk", 1.0, -100.0, 100.0))),
    SOUCET(listOf("a", "b", "c"), listOf(Param("ka", 1.0, -10.0, 10.0), Param("kb", 1.0, -10.0, 10.0), Param("kc", 1.0, -10.0, 10.0))),
    PID(listOf("cil", "mer"), listOf(Param("kp", 1.0, 0.0, 100.0), Param("ki", 0.0, 0.0, 100.0), Param("kd", 0.0, 0.0, 100.0))),
    FILTR(listOf("a"), listOf(Param("f", 1.0, 0.0, 5.0))),
    DRZ(listOf("a", "clk")),
    ZPOZDENI(listOf("a"), listOf(Param("s", 1.0, 0.05, 60.0)));

    class Param(val name: String, val default: Double, val min: Double, val max: Double, val integer: Boolean = false)

    val typeName = name.lowercase()

    companion object {
        val byName = values().associateBy { it.typeName }
    }
}

/**
 * A checked chip design, immutable and shared by all chips with the same one. No Minecraft classes here, so it can be tested
 * on its own. The meaning of the blocks is described in docs/custom-chip.md.
 */
class ChipProgram private constructor(
    internal val types: Array<BlockType>,
    /** Source block of input `block * 3 + input`, -1 = not wired. */
    internal val sources: IntArray,
    /** Parameters `block * 3 + parameter`. */
    internal val params: DoubleArray,
    /** What each of the four pins does. */
    private val pins: Array<Pin>
) {
    enum class Pin { NONE, INPUT, OUTPUT }

    val blockCount: Int get() = types.size

    fun pin(index: Int): Pin = pins[index]

    companion object {
        const val VERSION = 1
        const val MAX_BLOCKS = 64
        const val MAX_WIRES = 128
        /** Characters. A full design has about 15 000; NBT strings end at 65 535 bytes. */
        const val MAX_LENGTH = 60000
        private const val MAX_DEPTH = 8
        private const val MAX_ID = 32

        /** Parses and checks a design; anything wrong with it ends as a [ChipProgramException]. */
        @Throws(ChipProgramException::class)
        fun parse(json: String): ChipProgram {
            if (json.length > MAX_LENGTH) throw ChipProgramException("Program is too large")
            checkDepth(json)
            try {
                return read(JsonParser().parse(json).asJsonObject)
            } catch (e: ChipProgramException) {
                throw e
            } catch (e: RuntimeException) { // syntax, or a value of another type than expected
                throw ChipProgramException("Program is damaged")
            }
        }

        /** The parser is recursive: a few thousand brackets would overflow the stack of the server thread. */
        private fun checkDepth(json: String) {
            var depth = 0
            var string = false
            var i = 0
            while (i < json.length) {
                when (json[i]) {
                    '\\' -> i++
                    '"' -> string = !string
                    '{', '[' -> if (!string && ++depth > MAX_DEPTH) throw ChipProgramException("Program is damaged")
                    '}', ']' -> if (!string) depth--
                }
                i++
            }
        }

        private fun read(root: JsonObject): ChipProgram {
            if (root.has("v") && number(root["v"]) != VERSION.toDouble()) throw ChipProgramException("Program is for a newer version of the mod")
            if (root.has("druh") && root["druh"].asString != "eln") throw ChipProgramException("Program is not for this chip")
            val blocks = root["bloky"].asJsonArray
            if (blocks.size() > MAX_BLOCKS) throw ChipProgramException("Program has too many blocks")
            val index = HashMap<String, Int>()
            val pins = Array(4) { Pin.NONE }
            val params = DoubleArray(blocks.size() * 3)
            val types = Array(blocks.size()) { i ->
                val block = blocks[i].asJsonObject
                val id = block["id"].asString
                if (id.isEmpty() || id.length > MAX_ID || '.' in id || index.put(id, i) != null) throw ChipProgramException("Program is damaged")
                val name = block["typ"].asString
                val type = BlockType.byName[name] ?: throw ChipProgramException("Unknown block %1$", name.take(MAX_ID))
                readParams(block["par"]?.takeUnless { it.isJsonNull }?.asJsonObject, id, type, params, i * 3)
                if (type == BlockType.VSTUP || type == BlockType.VYSTUP) {
                    val pin = params[i * 3].toInt()
                    if (pins[pin] != Pin.NONE) throw ChipProgramException("Two blocks use the same pin")
                    pins[pin] = if (type == BlockType.VSTUP) Pin.INPUT else Pin.OUTPUT
                }
                type
            }
            return ChipProgram(types, readWires(root["spoje"], index, types), params, pins)
        }

        private fun readParams(par: JsonObject?, id: String, type: BlockType, out: DoubleArray, offset: Int) {
            par?.entrySet()?.forEach { (name, _) ->
                if (type.params.none { it.name == name }) throw ChipProgramException("Wrong value in block %1$", id)
            }
            type.params.forEachIndexed { k, p ->
                val v = if (par != null && par.has(p.name)) number(par[p.name]) else p.default
                // written this way so that NaN fails too
                if (!(v >= p.min && v <= p.max) || (p.integer && v != Math.floor(v))) throw ChipProgramException("Wrong value in block %1$", id)
                out[offset + k] = v
            }
            if (type == BlockType.SCHMITT && out[offset] >= out[offset + 1]) throw ChipProgramException("Wrong value in block %1$", id)
        }

        private fun readWires(wires: JsonElement?, index: Map<String, Int>, types: Array<BlockType>): IntArray {
            val sources = IntArray(types.size * 3) { -1 }
            if (wires == null || wires.isJsonNull) return sources
            val list = wires.asJsonArray
            if (list.size() > MAX_WIRES) throw ChipProgramException("Program has too many wires")
            for (wire in list) {
                val (from, fromPort) = port(wire.asJsonObject["z"].asString)
                val (to, toPort) = port(wire.asJsonObject["do"].asString)
                val source = index[from]
                val target = index[to]
                if (source == null || target == null || fromPort != "out" || !types[source].hasOutput) throw ChipProgramException("Wire leads nowhere")
                val input = types[target].inputs.indexOf(toPort)
                if (input < 0) throw ChipProgramException("Wire leads nowhere")
                if (sources[target * 3 + input] >= 0) throw ChipProgramException("Two wires lead to the same input")
                sources[target * 3 + input] = source
            }
            return sources
        }

        private fun port(s: String): Pair<String, String> = Pair(s.substringBefore('.', ""), s.substringAfter('.', ""))

        private fun number(e: JsonElement): Double {
            if (!e.isJsonPrimitive || !e.asJsonPrimitive.isNumber) throw ChipProgramException("Program is damaged")
            return e.asDouble
        }
    }
}
