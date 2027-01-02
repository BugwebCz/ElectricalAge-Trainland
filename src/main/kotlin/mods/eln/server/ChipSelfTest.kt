package mods.eln.server

import com.mojang.authlib.GameProfile
import cpw.mods.fml.common.FMLCommonHandler
import cpw.mods.fml.common.eventhandler.SubscribeEvent
import cpw.mods.fml.common.gameevent.TickEvent
import mods.eln.Eln
import mods.eln.misc.Coordinate
import mods.eln.misc.Direction
import mods.eln.node.NodeManager
import mods.eln.node.six.SixNode
import mods.eln.node.six.SixNodeElement
import mods.eln.sixnode.customchip.CustomChipElement
import mods.eln.sixnode.logicgate.PalElement
import net.minecraft.entity.item.EntityItem
import net.minecraft.item.ItemStack
import net.minecraft.nbt.CompressedStreamTools
import net.minecraft.nbt.NBTTagCompound
import net.minecraft.server.MinecraftServer
import net.minecraft.util.AxisAlignedBB
import net.minecraft.world.WorldServer
import net.minecraftforge.common.util.FakePlayer
import net.minecraftforge.common.util.FakePlayerFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.*

/**
 * Integration test of the Custom Chip and PAL Chip on a throwaway server, see tools/selftest.sh. It only exists when the server
 * is started with -Deln.selftest=place or -Deln.selftest=restart (the same world again), and stops the server when done.
 */
class ChipSelfTest private constructor(private val mode: String) {
    private var ticks = 0
    private var passed = 0
    private var failed = 0
    private val y = 4

    companion object {
        @JvmStatic
        fun startIfRequested() {
            val mode = System.getProperty("eln.selftest") ?: return
            FMLCommonHandler.instance().bus().register(ChipSelfTest(mode))
        }

        private const val ONE = """{"v":1,"druh":"eln","bloky":[{"id":"k","typ":"konst","par":{"hodnota":1}},{"id":"v","typ":"vystup","par":{"pin":0}}],"spoje":[{"z":"k.out","do":"v.a"}]}"""
        private const val LATCH = """{"v":1,"druh":"eln","bloky":[{"id":"s","typ":"vstup","par":{"pin":2}},{"id":"r","typ":"vstup","par":{"pin":1}},{"id":"q","typ":"rs","par":{}},{"id":"v","typ":"vystup","par":{"pin":0}}],"spoje":[{"z":"s.out","do":"q.s"},{"z":"r.out","do":"q.r"},{"z":"q.out","do":"v.a"}]}"""
        private val BAD = listOf("", "{", "[".repeat(50000), """{"v":2,"bloky":[]}""", """{"v":1,"bloky":[{"id":"a","typ":"kvantovy"}]}""", "x".repeat(65000), "\u20ac".repeat(40000))
    }

    @SubscribeEvent
    fun tick(e: TickEvent.ServerTickEvent) {
        if (e.phase != TickEvent.Phase.END) return
        ticks++
        try {
            if (mode == "place") when (ticks) {
                20 -> place()
                60 -> running()
                100 -> afterDrop()
            } else when (ticks) {
                20 -> restarted()
                60 -> reset()
            }
        } catch (t: Throwable) {
            check("exception $t", false)
            t.printStackTrace()
            finish()
        }
        if (ticks == 120) finish()
    }

    private fun check(name: String, ok: Boolean) {
        if (ok) passed++ else failed++
        Eln.LOGGER.info("[ELN selftest] " + (if (ok) "PASS " else "FAIL ") + name)
    }

    private fun finish() {
        ticks = 1000
        Eln.LOGGER.info("[ELN selftest] DONE $passed passed, $failed failed")
        MinecraftServer.getServer().initiateShutdown()
    }

    private val world: WorldServer get() = MinecraftServer.getServer().worldServerForDimension(0)
    private val player: FakePlayer by lazy { FakePlayerFactory.get(world, GameProfile(UUID.nameUUIDFromBytes("eln-selftest".toByteArray()), "ElnTest")) }

    private fun item(name: String): ItemStack = Eln.findItemStack(name, 1)

    private fun chip(json: String, name: String = "Test"): ItemStack = item("Custom Chip").apply {
        tagCompound = NBTTagCompound()
        tagCompound.setString("tlfabrik", json)
        tagCompound.setString("tlfabrik_maska", "modra")
        tagCompound.setString("tlfabrik_autor", "Autor")
        tagCompound.setInteger("something_else", 7)
        setStackDisplayName(name)
    }

    /** Places the item on the ground the way a player looking along [yaw] does. */
    private fun put(stack: ItemStack, x: Int, z: Int, yaw: Float): SixNodeElement? {
        player.setLocationAndAngles(x + 0.5, y + 1.0, z + 0.5, yaw, 0f)
        val used = stack.copy()
        if (!used.tryPlaceItemIntoWorld(player, world, x, y - 1, z, 1, 0.5f, 1f, 0.5f) || used.stackSize != 0) return null
        return element(x, z)
    }

    private fun element(x: Int, z: Int): SixNodeElement? = (NodeManager.instance!!.getNodeFromCoordonate(Coordinate(x, y, z, 0)) as? SixNode)?.getElement(Direction.YN)

    private fun volts(e: SixNodeElement?) = e!!.getElectricalLoad(e.front, 0)!!.voltage

    /** Digs the element out as a survival player and returns what fell on the ground. */
    private fun dig(x: Int, z: Int): ItemStack? {
        val node = NodeManager.instance!!.getNodeFromCoordonate(Coordinate(x, y, z, 0)) as SixNode
        node.playerAskToBreakSubBlock(player, Direction.YN)
        if (!node.ifSideRemain) world.setBlockToAir(x, y, z)
        val box = AxisAlignedBB.getBoundingBox(x - 1.0, y - 1.0, z - 1.0, x + 2.0, y + 2.0, z + 2.0)
        val items = world.getEntitiesWithinAABB(EntityItem::class.java, box).map { it as EntityItem }.filter { !it.isDead }
        items.forEach { it.setDead() }
        if (items.size != 1) Eln.LOGGER.info("[ELN selftest] dig at $x, $z: ${items.map { it.toString() + it.entityItem }}")
        return items.singleOrNull()?.entityItem
    }

    private fun same(a: ItemStack?, b: ItemStack?) = a != null && b != null && a.isItemEqual(b) && ItemStack.areItemStackTagsEqual(a, b)

    private val east = -90f
    private val south = 0f

    private fun place() {
        check("Custom Chip has ID 12 of the gates group", item("Custom Chip").itemDamage == 12 + (118 shl 6))
        check("source chip placed", put(chip(ONE), 8, 8, east) is CustomChipElement)
        put(item("Signal Cable"), 9, 8, east)
        check("latch chip placed", put(chip(LATCH, "Latch"), 10, 8, east) is CustomChipElement)
        for ((i, json) in BAD.withIndex()) {
            val e = put(chip(json), 8 + i * 2, 14, east)
            check("bad design ${i + 1} stays put and says why: ${e?.multiMeterString()}", e != null && e.multiMeterString().startsWith("Does not work") && e.getWaila()!!.containsKey("State"))
        }
        val empty = put(item("Custom Chip"), 8, 16, east)
        check("empty chip: ${empty?.multiMeterString()}", empty != null && empty.multiMeterString() == "Empty, without a program")
        check("empty chip dropped without NBT", dig(8, 16).let { it != null && it.tagCompound == null })
    }

    private fun running() {
        check("source gives full signal (${volts(element(8, 8))})", volts(element(8, 8)) > Eln.SVU * 0.99)
        check("latch set through its back pin (${element(10, 8)!!.getWaila()})", volts(element(10, 8)) > Eln.SVU * 0.99)
        val bytes = ByteArrayOutputStream()
        element(10, 8)!!.networkSerialize(DataOutputStream(bytes))
        val s = DataInputStream(ByteArrayInputStream(bytes.toByteArray()))
        s.readByte()
        val data = ByteArray(s.readInt()).also { s.readFully(it) }
        check("clients get the whole item (${bytes.size()} bytes)", CompressedStreamTools.readCompressed(ByteArrayInputStream(data)) == chip(LATCH, "Latch").tagCompound)
        val waila = element(10, 8)!!.getWailaItemStackNBT()!!
        check("Waila gets the name but not the program", !waila.hasKey("tlfabrik") && waila.hasKey("display"))
        val drop = dig(8, 8)
        check("dug out chip keeps its NBT and name", same(drop, chip(ONE)) && drop!!.displayName == "Test")
        check("and can be placed again", put(drop!!, 8, 10, east) is CustomChipElement)

        val pal = put(item("PAL Chip"), 8, 12, east) as PalElement
        check("blank PAL dropped without NBT, it stacks", same(dig(8, 12), item("PAL Chip")))
        check("PAL placed again", put(item("PAL Chip"), 8, 12, east) is PalElement && pal.getItemStackNBT() == null)
        for (bit in listOf(0, 7)) (element(8, 12) as PalElement).networkUnserialize(click(bit))
        val dug = dig(8, 12)
        check("dug out PAL keeps its table (${dug?.tagCompound})", dug?.tagCompound?.getInteger("functiontruthTable") == 129)
        put(item("PAL Chip"), 12, 12, east)
        dug!!.setStackDisplayName("Moje PAL")
        put(dug, 8, 12, east)
    }

    private fun click(bit: Int): DataInputStream {
        val b = ByteArrayOutputStream()
        DataOutputStream(b).apply { writeByte(PalElement.TruthTablePositionClickedEvent); writeInt(bit) }
        return DataInputStream(ByteArrayInputStream(b.toByteArray()))
    }

    private fun afterDrop() {
        check("latch holds without its input", volts(element(10, 8)) > Eln.SVU * 0.99)
        check("chip placed again works", volts(element(8, 10)) > Eln.SVU * 0.99)
        check("PAL placed again works: all inputs 0 give 1", volts(element(8, 12)) > Eln.SVU * 0.99)
        check("a blank PAL has its own table and gives 0", volts(element(12, 12)) < Eln.SVU * 0.01)
    }

    private fun restarted() {
        world.getChunkFromBlockCoords(8, 8) // nobody is near, and items do not drop in unloaded chunks
        world.getChunkFromBlockCoords(16, 14)
        check("after restart: latch remembers its state (${element(10, 8)?.multiMeterString()})", volts(element(10, 8)) > Eln.SVU * 0.99)
        check("after restart: chip placed again works", volts(element(8, 10)) > Eln.SVU * 0.99)
        for (i in BAD.indices) {
            val e = element(8 + i * 2, 14)
            check("after restart: bad design ${i + 1} is there", e is CustomChipElement && e.multiMeterString().startsWith("Does not work"))
        }
        val bad = dig(8 + 3 * 2, 14)
        check("after restart: bad design dug out unchanged (${bad?.tagCompound})", same(bad, chip(BAD[3])))
        val pal = dig(8, 12)
        check("after restart: PAL keeps its table and name", pal?.tagCompound?.getInteger("functiontruthTable") == 129 && pal.displayName == "Moje PAL")
        // the latch looks east, so its left pin is on the north side: a source there, looking south, resets it
        put(chip(ONE), 10, 7, south)
    }

    private fun reset() {
        check("latch reset through its left pin (${element(10, 8)!!.getWaila()})", volts(element(10, 8)) < Eln.SVU * 0.01)
        check("after restart: latch dug out with its NBT", same(dig(10, 8), chip(LATCH, "Latch")))
    }
}
