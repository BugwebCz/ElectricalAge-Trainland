package mods.eln.sixnode.customchip

import com.google.gson.JsonParser
import net.minecraft.nbt.NBTTagCompound
import net.minecraft.nbt.NBTTagList
import net.minecraft.nbt.NBTTagString
import java.lang.management.ManagementFactory
import kotlin.math.abs
import kotlin.test.*

class ChipTest {
    @Test
    fun maskMatchesFabrikPaletteAndLegacyLore() {
        val nbt = NBTTagCompound()
        assertEquals(ChipMask.GREEN, ChipMask.of(nbt))
        val display = NBTTagCompound()
        val lore = NBTTagList()
        display.setTag("Lore", lore)
        nbt.setTag("display", display)
        for (line in listOf("§7Maska: modra", "§7Mask: blue", "§7Maska: niebieska")) {
            lore.appendTag(NBTTagString(line))
            assertEquals(ChipMask.BLUE, ChipMask.of(nbt))
        }
        for ((id, rgb) in mapOf("zelena" to 0x0f5e3a, "modra" to 0x123f8c, "cervena" to 0x931b22,
            "cerna" to 0x1b1d21, "bila" to 0xe6e8e4, "zluta" to 0xc99a12, "fialova" to 0x4b2385)) {
            nbt.setString("tlfabrik_maska", id)
            assertEquals(rgb, ChipMask.of(nbt).rgb)
        }
    }

    private fun run(blocks: String, wires: String = "") = ChipRuntime(ChipProgram.parse("""{"v":1,"druh":"eln","bloky":[$blocks],"spoje":[$wires]}"""))
    private fun block(id: String, type: String, par: String = "") = """{"id":"$id","typ":"$type","par":{$par}}"""
    private fun wire(from: String, to: String) = """{"z":"$from.out","do":"$to"}"""
    private fun error(json: String) = assertFailsWith<ChipProgramException> { ChipProgram.parse(json) }.text
    private fun blockError(blocks: String, wires: String = "") = error("""{"bloky":[$blocks],"spoje":[$wires]}""")

    /** src/test/resources/customchip/eln-vektory.json is a copy of TLFabrik/webtest, made by the web designer's simulator. */
    @Test
    fun matchesVectorsOfTheWebDesigner() {
        val vectors = JsonParser().parse(javaClass.getResource("/customchip/eln-vektory.json")!!.readText()).asJsonArray
        val used = HashSet<String>()
        var steps = 0
        for (v in vectors) {
            val o = v.asJsonObject
            val name = o["nazev"].asString
            o["navrh"].asJsonObject["bloky"].asJsonArray.forEach { used += it.asJsonObject["typ"].asString }
            var chip = ChipRuntime(ChipProgram.parse(o["navrh"].toString()))
            o["kroky"].asJsonArray.forEachIndexed { k, s ->
                val inp = s.asJsonObject["vstupy"].asJsonArray
                val exp = s.asJsonObject["vystupy"].asJsonArray
                for (i in 0..3) chip.inputs[i] = inp[i].asDouble
                chip.step()
                for (i in 0..3) assertTrue(abs(exp[i].asDouble - chip.outputs[i]) <= 1e-6, "$name, step $k, pin $i: ${exp[i]} != ${chip.outputs[i]}")
                steps++
                // a world save and load in the middle must not be visible
                if (k % 7 == 3) chip = ChipRuntime(chip.program).also { assertTrue(it.load(chip.save())) }
            }
        }
        println("ChipTest: ${vectors.size()} vectors, $steps steps")
        assertEquals(BlockType.byName.keys, used, "every block type has a vector")
    }

    @Test
    fun stepDoesNotDependOnTheSimulator() {
        fun signal(dt: Double, calls: Int): List<Double> {
            val chip = run(block("o", "pila", "\"f\":1") + "," + block("v", "vystup", "\"pin\":0"), wire("o", "v.a"))
            repeat(calls) { chip.advance(dt) }
            return chip.outputs.toList()
        }
        val expected = signal(0.05, 30)
        for ((dt, calls) in listOf(0.1 to 15, 0.025 to 60, 0.005 to 300)) signal(dt, calls).zip(expected).forEach { (a, b) -> assertEquals(b, a, 1e-9) }
        val chip = run(block("k", "konst") + "," + block("v", "vystup"), wire("k", "v.a"))
        chip.advance(Double.NaN)
        chip.advance(1e300)
        assertEquals(1.0, chip.outputs[0])
    }

    @Test
    fun badDesignsAreRefusedWithAReason() {
        val damaged = "Program is damaged"
        for (json in listOf("", "null", "[]", "{", "{}", "\u0000", "{\"bloky\":5}", "{\"bloky\":[5]}", "{\"bloky\":[{}]}", "{\"v\":\"x\",\"bloky\":[]}",
            "[".repeat(50000), "{\"bloky\":" + "[".repeat(50000))) assertEquals(damaged, error(json), json.take(30))
        assertEquals("Program is too large", error("{\"bloky\":[]}" + " ".repeat(ChipProgram.MAX_LENGTH)))
        assertEquals("Program is for a newer version of the mod", error("{\"v\":2,\"bloky\":[]}"))
        assertEquals("Program is not for this chip", error("{\"druh\":\"oc\",\"bloky\":[]}"))
        assertEquals("Program has too many blocks", blockError((0..64).joinToString(",") { block("b$it", "not") }))
        assertEquals("Program has too many wires", blockError(block("a", "not"), (0..128).joinToString(",") { wire("a", "a.a") }))
        assertEquals("Unknown block %1$", blockError(block("a", "kvantovy")))
        assertEquals(damaged, blockError(block("a", "not") + "," + block("a", "not")))
        assertEquals(damaged, blockError(block("a.b", "not")))
        assertEquals("Two blocks use the same pin", blockError(block("a", "vstup", "\"pin\":2") + "," + block("b", "vystup", "\"pin\":2")))
        val value = "Wrong value in block %1$"
        for (par in listOf("\"pin\":4", "\"pin\":-1", "\"pin\":1.5", "\"nic\":1", "\"pin\":1e999")) assertEquals(value, blockError(block("a", "vstup", par)), par)
        assertEquals(value, blockError(block("a", "opamp", "\"zisk\":1001")))
        assertEquals(value, blockError(block("a", "schmitt", "\"dole\":0.5,\"nahore\":0.5")))
        assertEquals(value, blockError(block("a", "zpozdeni", "\"s\":1e9")))
        assertTrue(blockError(block("a", "konst", "\"hodnota\":NaN")) in listOf(value, damaged))
        assertEquals(damaged, blockError(block("a", "konst", "\"hodnota\":\"1\"")))
        val two = block("a", "not") + "," + block("v", "vystup")
        for (w in listOf(wire("x", "a.a"), wire("a", "x.a"), wire("a", "a.b"), wire("v", "a.a"), """{"z":"a.a","do":"a.a"}"""))
            assertEquals("Wire leads nowhere", blockError(two, w), w)
        assertEquals("Two wires lead to the same input", blockError(two, wire("a", "v.a") + "," + wire("a", "v.a")))
        assertEquals("Unknown block kvantovy", assertFailsWith<ChipProgramException> { ChipProgram.parse("{\"bloky\":[${block("a", "kvantovy")}]}") }.message)
    }

    @Test
    fun outputsStayFinite() {
        // positive feedback through gains of 100, and broken voltages on the pin
        val chip = run(block("i", "vstup", "\"pin\":1") + "," + block("s", "soucet") + "," + block("g", "zesil", "\"zisk\":-100") + "," + block("m", "vca", "\"zisk\":100") +
            "," + block("p", "pid", "\"kp\":100,\"ki\":100,\"kd\":100") + "," + block("v", "vystup"),
            listOf(wire("i", "s.a"), wire("g", "s.b"), wire("s", "g.a"), wire("g", "m.a"), wire("g", "m.g"), wire("m", "p.cil"), wire("g", "p.mer"), wire("p", "v.a")).joinToString(","))
        for (x in listOf(1.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -5.0, 1e300)) repeat(100) {
            chip.inputs[1] = x
            chip.step()
            assertTrue(chip.outputs.all { it in 0.0..1.0 })
        }
    }

    @Test
    fun foreignOrBrokenStateStartsFromZero() {
        val blocks = block("o", "pila") + "," + block("z", "zpozdeni", "\"s\":3") + "," + block("v", "vystup")
        val wires = wire("o", "z.a") + "," + wire("z", "v.a")
        val chip = run(blocks, wires)
        repeat(100) { chip.step() }
        val state = chip.save()
        assertFalse(run(block("k", "konst")).load(state))
        assertFalse(run(blocks, wires).load(ByteArray(0)))
        val cut = run(blocks, wires)
        assertFalse(cut.load(state.copyOf(state.size - 5)))
        val fresh = run(blocks, wires)
        repeat(100) { cut.step(); fresh.step(); assertContentEquals(fresh.outputs, cut.outputs) }
    }

    /** A signal that never changes takes little place in the save even with 64 minute long delays. */
    @Test
    fun savedDelaysAreCompact() {
        val chip = run((0..63).joinToString(",") { block("z$it", "zpozdeni", "\"s\":60") })
        assertTrue(chip.save().size < 4000)
    }

    @Test
    fun runningAllocatesNothingAndIsFast() {
        val types = listOf("sin", "filtr", "pid", "and", "jk", "zpozdeni", "drz", "vca")
        val chip = run((0..63).joinToString(",") { block("b$it", types[it % 8]) }, (0..62).filter { it % 8 != 7 }.joinToString(",") { wire("b$it", "b${it + 1}." + BlockType.byName[types[(it + 1) % 8]]!!.inputs[0]) })
        repeat(20000) { chip.step() }
        val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val id = Thread.currentThread().id
        val before = threads.getThreadAllocatedBytes(id)
        val t = System.nanoTime()
        repeat(100000) { chip.step() }
        val us = (System.nanoTime() - t) / 1e3 / 100000
        val bytes = threads.getThreadAllocatedBytes(id) - before
        println("ChipTest: 64 blocks, $us us per step, $bytes bytes in 100000 steps")
        assertTrue(bytes < 100000, "$bytes bytes allocated")
    }
}
