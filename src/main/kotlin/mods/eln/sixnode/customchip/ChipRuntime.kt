package mods.eln.sixnode.customchip

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

/**
 * Runs one [ChipProgram]: every [STEP] seconds each block computes its output from the outputs all blocks had after the
 * previous step. The order of floating point operations matches the web designer (docs/custom-chip.md), keep it.
 * Nothing is allocated while running.
 */
class ChipRuntime(val program: ChipProgram) {
    private val n = program.blockCount
    private var out = DoubleArray(n)
    private var next = DoubleArray(n)
    /** Remembered logic value of every input (`block * 3 + input`). */
    private val logic = IntArray(n * 3)
    private val latch = IntArray(n)
    private val clock = IntArray(n)
    /** Phase (osc, sin, pila), held value (drz), filter output, or PID integral. */
    private val memory = DoubleArray(n)
    /** Last PID error; NaN = no step yet. */
    private val lastError = DoubleArray(n) { Double.NaN }
    private val queue = Array(n) { i ->
        if (program.types[i] == BlockType.ZPOZDENI) DoubleArray(maxOf(1, Math.floor(program.params[i * 3] * 20 + 0.5).toInt())) else EMPTY
    }
    private val queuePos = IntArray(n)
    private var pending = 0.0

    /** Pin values 0..1 for the program to read; the caller fills in the inputs. */
    val inputs = DoubleArray(4)
    /** Pin values 0..1 after the last step; 0 where the program has no output. */
    val outputs = DoubleArray(4)

    /** Lets [seconds] pass, whatever the step of the simulator is. After a long pause it does not catch up. */
    fun advance(seconds: Double) {
        if (!(seconds > 0)) return
        pending = minOf(pending + seconds, MAX_PENDING)
        while (pending >= STEP - 1e-9) {
            pending -= STEP
            step()
        }
    }

    fun step() {
        for (i in 0 until n) next[i] = guard(block(i))
        val t = out
        out = next
        next = t
        for (i in 0 until n) if (program.types[i] == BlockType.VYSTUP) outputs[program.params[i * 3].toInt()] = out[i]
    }

    private fun value(i: Int, input: Int): Double {
        val source = program.sources[i * 3 + input]
        return if (source < 0) 0.0 else out[source]
    }

    private fun logic(i: Int, input: Int): Int {
        val x = value(i, input)
        val k = i * 3 + input
        if (x <= 0.2) logic[k] = 0
        else if (x >= 0.6) logic[k] = 1
        return logic[k]
    }

    private fun risingEdge(i: Int, input: Int): Boolean {
        val c = logic(i, input)
        val edge = c == 1 && clock[i] == 0
        clock[i] = c
        return edge
    }

    private fun phase(i: Int, f: Double): Double {
        val x = memory[i]
        memory[i] = memory[i] + f * STEP
        if (memory[i] >= 1) memory[i] = memory[i] - Math.floor(memory[i])
        return x
    }

    /** The only input whose missing wire does not mean 0: full frequency. */
    private fun controlledFrequency(i: Int): Double {
        val f = program.params[i * 3]
        return if (program.sources[i * 3] < 0) f else f * clamp(value(i, 0))
    }

    private fun gate(i: Int, type: BlockType): Double {
        var count = 0
        var ones = 0
        for (k in 0..2) if (k == 0 || program.sources[i * 3 + k] >= 0) {
            count++
            ones += logic(i, k)
        }
        val r = when (type) {
            BlockType.AND, BlockType.NAND -> ones == count
            BlockType.OR, BlockType.NOR -> ones > 0
            else -> ones % 2 == 1
        }
        return bit(r != (type == BlockType.NAND || type == BlockType.NOR || type == BlockType.XNOR))
    }

    private fun block(i: Int): Double {
        val p = program.params
        val p0 = i * 3
        when (val type = program.types[i]) {
            BlockType.VSTUP -> return clamp(inputs[p[p0].toInt()])
            BlockType.VYSTUP -> return clamp(value(i, 0))
            BlockType.KONST -> return p[p0]
            BlockType.AND, BlockType.OR, BlockType.NAND, BlockType.NOR, BlockType.XOR, BlockType.XNOR -> return gate(i, type)
            BlockType.NOT -> return 1.0 - logic(i, 0)
            BlockType.PAL -> return ((p[p0].toInt() shr (logic(i, 0) * 4 + logic(i, 1) * 2 + logic(i, 2))) and 1).toDouble()
            BlockType.RS -> {
                val s = logic(i, 0)
                val r = logic(i, 1)
                if (r == 1) latch[i] = 0 else if (s == 1) latch[i] = 1
                return latch[i].toDouble()
            }
            BlockType.D -> {
                val d = logic(i, 0)
                val edge = risingEdge(i, 1)
                val r = logic(i, 2)
                if (r == 1) latch[i] = 0 else if (edge) latch[i] = d
                return latch[i].toDouble()
            }
            BlockType.JK -> {
                val j = logic(i, 0)
                val edge = risingEdge(i, 1)
                val k = logic(i, 2)
                if (edge) latch[i] = if (j == 1 && k == 1) 1 - latch[i] else if (j == 1) 1 else if (k == 1) 0 else latch[i]
                return latch[i].toDouble()
            }
            BlockType.SCHMITT -> {
                val a = value(i, 0)
                if (a >= p[p0 + 1]) latch[i] = 1 else if (a <= p[p0]) latch[i] = 0
                return latch[i].toDouble()
            }
            BlockType.OSC -> return bit(phase(i, p[p0]) < 0.5)
            BlockType.SIN -> return p[p0 + 1] + (p[p0 + 2] - p[p0 + 1]) * (0.5 + 0.5 * Math.sin(2 * Math.PI * phase(i, controlledFrequency(i))))
            BlockType.PILA -> return p[p0 + 1] + (p[p0 + 2] - p[p0 + 1]) * phase(i, controlledFrequency(i))
            BlockType.OPAMP -> return (value(i, 0) - value(i, 1)) * p[p0]
            BlockType.ZESIL -> return value(i, 0) * p[p0]
            BlockType.VCA -> return value(i, 0) * value(i, 1) * p[p0]
            BlockType.SOUCET -> return p[p0] * value(i, 0) + p[p0 + 1] * value(i, 1) + p[p0 + 2] * value(i, 2)
            BlockType.PID -> {
                val e = value(i, 0) - value(i, 1)
                val d = if (lastError[i].isNaN()) 0.0 else (e - lastError[i]) / STEP
                lastError[i] = e
                memory[i] = minOf(1.0, maxOf(-1.0, memory[i] + p[p0 + 1] * e * STEP))
                return p[p0] * e + memory[i] + p[p0 + 2] * d
            }
            BlockType.FILTR -> {
                memory[i] = memory[i] + (value(i, 0) - memory[i]) * (1 - Math.exp(-2 * Math.PI * p[p0] * STEP))
                return memory[i]
            }
            BlockType.DRZ -> {
                val a = value(i, 0)
                if (risingEdge(i, 1)) memory[i] = a
                return memory[i]
            }
            BlockType.ZPOZDENI -> {
                val q = queue[i]
                q[queuePos[i]] = value(i, 0)
                queuePos[i] = (queuePos[i] + 1) % q.size
                return q[queuePos[i]]
            }
        }
    }

    /** The whole state (flip-flops, integrals, phases, delays), for the world save. */
    fun save(): ByteArray {
        val bytes = ByteArrayOutputStream()
        val s = DataOutputStream(bytes)
        s.writeByte(STATE_VERSION)
        s.writeInt(n)
        s.writeDouble(pending)
        for (x in outputs) s.writeDouble(x)
        for (i in 0 until n) {
            s.writeDouble(out[i])
            s.writeByte(logic[i * 3] or (logic[i * 3 + 1] shl 1) or (logic[i * 3 + 2] shl 2) or (latch[i] shl 3) or (clock[i] shl 4))
            s.writeDouble(memory[i])
            s.writeDouble(lastError[i])
            // runs of equal values: a 60 s delay has 1200 of them and mostly carries a logic signal
            val q = queue[i]
            s.writeInt(queuePos[i])
            var k = 0
            while (k < q.size) {
                var end = k + 1
                while (end < q.size && q[end].toRawBits() == q[k].toRawBits()) end++
                s.writeInt(end - k)
                s.writeDouble(q[k])
                k = end
            }
        }
        return bytes.toByteArray()
    }

    /** Restores [save]; a state that does not belong to this program is ignored and false returned (the chip starts from zero). */
    fun load(state: ByteArray): Boolean {
        try {
            val s = DataInputStream(ByteArrayInputStream(state))
            if (s.readByte().toInt() != STATE_VERSION || s.readInt() != n) return false
            pending = minOf(finite(s.readDouble()), MAX_PENDING)
            for (i in outputs.indices) outputs[i] = clamp(s.readDouble())
            for (i in 0 until n) {
                out[i] = guard(s.readDouble())
                val bits = s.readByte().toInt()
                for (k in 0..2) logic[i * 3 + k] = (bits shr k) and 1
                latch[i] = (bits shr 3) and 1
                clock[i] = (bits shr 4) and 1
                memory[i] = guard(s.readDouble())
                val e = s.readDouble()
                lastError[i] = if (e.isNaN()) e else guard(e)
                val q = queue[i]
                val pos = s.readInt()
                if (pos < 0 || pos > 0 && pos >= q.size) throw IOException("queue")
                queuePos[i] = pos
                var k = 0
                while (k < q.size) {
                    val run = s.readInt()
                    if (run <= 0 || run > q.size - k) throw IOException("queue")
                    q.fill(guard(s.readDouble()), k, k + run)
                    k += run
                }
            }
            return true
        } catch (e: IOException) {
            reset()
            return false
        }
    }

    private fun reset() {
        pending = 0.0
        outputs.fill(0.0)
        out.fill(0.0)
        logic.fill(0)
        latch.fill(0)
        clock.fill(0)
        memory.fill(0.0)
        lastError.fill(Double.NaN)
        queue.forEach { it.fill(0.0) }
        queuePos.fill(0)
    }

    companion object {
        const val STEP = 0.05
        private const val MAX_PENDING = 4 * STEP
        private const val LIMIT = 1e6
        private const val STATE_VERSION = 1
        private val EMPTY = DoubleArray(0)

        private fun bit(b: Boolean) = if (b) 1.0 else 0.0
        private fun finite(x: Double) = if (x.isNaN() || x.isInfinite()) 0.0 else x
        /** 0..1, NaN = 0. */
        private fun clamp(x: Double) = if (x > 1) 1.0 else if (x > 0) x else 0.0
        private fun guard(x: Double) = finite(x).coerceIn(-LIMIT, LIMIT)
    }
}
