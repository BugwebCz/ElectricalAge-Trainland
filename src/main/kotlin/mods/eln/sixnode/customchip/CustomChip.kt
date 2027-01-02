package mods.eln.sixnode.customchip

import mods.eln.Eln
import mods.eln.cable.CableRenderDescriptor
import mods.eln.i18n.I18N.tr
import mods.eln.misc.*
import mods.eln.node.NodeBase
import mods.eln.node.six.*
import mods.eln.sim.ElectricalLoad
import mods.eln.sim.IProcess
import mods.eln.sim.nbt.NbtElectricalGateInput
import mods.eln.sim.nbt.NbtElectricalGateOutput
import mods.eln.sim.nbt.NbtElectricalGateOutputProcess
import mods.eln.sixnode.customchip.ChipProgram.Pin
import mods.eln.wiki.Data
import net.minecraft.entity.player.EntityPlayer
import net.minecraft.item.Item
import net.minecraft.item.ItemStack
import net.minecraft.nbt.CompressedStreamTools
import net.minecraft.nbt.NBTTagCompound
import net.minecraftforge.client.IItemRenderer
import org.lwjgl.opengl.GL11
import java.io.*

/** What the item says: the design is JSON under [PROGRAM], written by the TrainLand "Fabrik" mod. */
internal class ChipDesign private constructor(val program: ChipProgram?, private val error: ChipProgramException?) {
    /** Why the chip does nothing, null = it runs. */
    fun problem(): String? = when {
        error != null -> tr("Does not work: %1$", tr(error.text, error.arg))
        program == null -> tr("Empty, without a program")
        else -> null
    }

    fun pin(index: Int): Pin = program?.pin(index) ?: Pin.NONE

    companion object {
        const val PROGRAM = "tlfabrik"
        const val AUTHOR = "tlfabrik_autor"

        private val EMPTY = ChipDesign(null, null)

        /** Tooltips ask in every frame and one design is usually placed many times. */
        private val cache = object : LinkedHashMap<String, ChipDesign>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ChipDesign>?) = size > 64
        }

        fun of(nbt: NBTTagCompound?): ChipDesign {
            val json = nbt?.takeIf { it.hasKey(PROGRAM) }?.getString(PROGRAM) ?: return EMPTY
            synchronized(cache) {
                return cache.getOrPut(json) {
                    try {
                        ChipDesign(ChipProgram.parse(json), null)
                    } catch (e: ChipProgramException) {
                        ChipDesign(null, e)
                    }
                }
            }
        }
    }
}

/** Pins 0 front, 1 left, 2 back, 3 right, as seen by somebody looking at the chip. */
internal object ChipPins {
    /** LRDU is described from inside of the wall, so its left and right are swapped for the viewer. */
    fun index(front: LRDU, lrdu: LRDU): Int = when (lrdu) {
        front -> 0
        front.right() -> 1
        front.inverse() -> 2
        else -> 3
    }

    fun name(index: Int): String = when (index) {
        0 -> tr("Front")
        1 -> tr("Left")
        2 -> tr("Back")
        else -> tr("Right")
    }
}

// Separate from ChipDesign: identical programs can be ordered in different colours.
internal enum class ChipMask(val rgb: Int, val ink: Int = 0xf2f6ef) {
    GREEN(0x0f5e3a), BLUE(0x123f8c), RED(0x931b22), BLACK(0x1b1d21),
    WHITE(0xe6e8e4, 0x23272b), YELLOW(0xc99a12, 0x2a2309), PURPLE(0x4b2385);

    companion object {
        fun of(nbt: NBTTagCompound?): ChipMask {
            if (nbt == null) return GREEN
            val id = nbt.getString("tlfabrik_maska").ifEmpty {
                // Older orders only recorded non-green masks in localized lore.
                val lore = nbt.getCompoundTag("display").getTagList("Lore", 8)
                if (lore.tagCount() == 0) return GREEN
                val line = lore.getStringTagAt(lore.tagCount() - 1)
                if (line.startsWith("§7Maska: ") || line.startsWith("§7Mask: ")) line.substringAfter(": ") else ""
            }
            return when (id) {
                "modra", "blue", "niebieska" -> BLUE
                "cervena", "red", "czerwona" -> RED
                "cerna", "black", "czarna" -> BLACK
                "bila", "white", "biała" -> WHITE
                "zluta", "yellow", "żółta" -> YELLOW
                "fialova", "purple", "fioletowa" -> PURPLE
                else -> GREEN
            }
        }
    }
}

class CustomChipDescriptor(name: String, obj: Obj3D?) :
    SixNodeDescriptor(name, CustomChipElement::class.java, CustomChipRender::class.java) {
    private val case = obj?.getPart("Case")
    /** Parts of the model that lie at pins 0 to 3. */
    private val pins = arrayOf("Output", "Input3", "Input1", "Input2").map { obj?.getPart(it) }

    init {
        voltageLevelColor = VoltageLevelColor.SignalVoltage
    }

    private fun colour(rgb: Int) {
        GL11.glColor3ub((rgb shr 16).toByte(), (rgb shr 8).toByte(), rgb.toByte())
    }

    internal fun draw(design: ChipDesign, mask: ChipMask) {
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT or GL11.GL_CURRENT_BIT)
        GL11.glColor3f(1f, 1f, 1f)
        for (i in 0..3) if (design.pin(i) != Pin.NONE) pins[i]?.draw()
        case?.draw()
        // LogicGates.obj supplies only the bevel and sides. Each gate adds its own lid.
        GL11.glDisable(GL11.GL_BLEND)
        GL11.glDisable(GL11.GL_TEXTURE_2D)
        GL11.glDisable(GL11.GL_CULL_FACE)
        colour(mask.rgb)
        GL11.glBegin(GL11.GL_QUADS)
        GL11.glNormal3f(1f, 0f, 0f)
        GL11.glVertex3f(0.133971f, -0.225f, -0.225f)
        GL11.glVertex3f(0.133971f, 0.225f, -0.225f)
        GL11.glVertex3f(0.133971f, 0.225f, 0.225f)
        GL11.glVertex3f(0.133971f, -0.225f, 0.225f)
        colour(mask.ink)
        GL11.glVertex3f(0.136f, -0.03f, -0.2f)
        GL11.glVertex3f(0.136f, 0.03f, -0.2f)
        GL11.glVertex3f(0.136f, 0.03f, -0.14f)
        GL11.glVertex3f(0.136f, -0.03f, -0.14f)
        GL11.glEnd()
        GL11.glPopAttrib()
    }

    override fun handleRenderType(item: ItemStack, type: IItemRenderer.ItemRenderType): Boolean = true
    override fun shouldUseRenderHelper(type: IItemRenderer.ItemRenderType, item: ItemStack,
                                       helper: IItemRenderer.ItemRendererHelper): Boolean =
        type != IItemRenderer.ItemRenderType.INVENTORY

    override fun shouldUseRenderHelperEln(type: IItemRenderer.ItemRenderType?, item: ItemStack?,
                                          helper: IItemRenderer.ItemRendererHelper?): Boolean =
        type != IItemRenderer.ItemRenderType.INVENTORY

    override fun renderItem(type: IItemRenderer.ItemRenderType, item: ItemStack, vararg data: Any) {
        if (type == IItemRenderer.ItemRenderType.INVENTORY) {
            super.renderItem(type, item, *data)
            // Keep the original pins and voltage background, replace the translucent centre.
            val mask = ChipMask.of(item.tagCompound)
            GL11.glPushAttrib(GL11.GL_ENABLE_BIT or GL11.GL_CURRENT_BIT)
            GL11.glDisable(GL11.GL_TEXTURE_2D)
            GL11.glDisable(GL11.GL_LIGHTING)
            GL11.glDisable(GL11.GL_CULL_FACE)
            GL11.glDisable(GL11.GL_BLEND)
            GL11.glPushMatrix()
            GL11.glTranslatef(0f, 0f, 0.01f)
            colour(mask.rgb)
            GL11.glRectf(4.5f, 4.5f, 11.5f, 12f)
            colour(mask.ink)
            GL11.glTranslatef(0f, 0f, 0.01f)
            // IC legend
            GL11.glRectf(6f, 7f, 7.5f, 7.5f)
            GL11.glRectf(6.5f, 7.5f, 7f, 9f)
            GL11.glRectf(6f, 9f, 7.5f, 9.5f)
            GL11.glRectf(8f, 7f, 9.5f, 7.5f)
            GL11.glRectf(8f, 7.5f, 8.5f, 9f)
            GL11.glRectf(8f, 9f, 9.5f, 9.5f)
            GL11.glPopMatrix()
            GL11.glPopAttrib()
        } else {
            GL11.glTranslatef(0.0f, 0.0f, -0.2f)
            GL11.glScalef(1.25f, 1.25f, 1.25f)
            GL11.glRotatef(-90.0f, 0.0f, 1.0f, 0.0f)
            draw(ChipDesign.of(item.tagCompound), ChipMask.of(item.tagCompound))
        }
    }

    override fun setParent(item: Item?, damage: Int) {
        super.setParent(item, damage)
        Data.addSignal(newItemStack())
    }

    override fun addInformation(itemStack: ItemStack?, entityPlayer: EntityPlayer?, list: MutableList<String>?, par4: Boolean) {
        super.addInformation(itemStack, entityPlayer, list, par4)
        if (list == null) return
        val nbt = itemStack?.tagCompound
        val design = ChipDesign.of(nbt)
        for (i in 0..3) when (design.pin(i)) {
            Pin.INPUT -> list.add(tr("%1$: input", ChipPins.name(i)))
            Pin.OUTPUT -> list.add(tr("%1$: output", ChipPins.name(i)))
            Pin.NONE -> {}
        }
        val author = nbt?.getString(ChipDesign.AUTHOR) ?: ""
        if (author.isNotEmpty()) list.add(tr("Author: %1$", author.take(40)))
        design.problem()?.let { list.add(it) }
    }
}

class CustomChipElement(node: SixNode, side: Direction, descriptor: SixNodeDescriptor) :
    SixNodeElement(node, side, descriptor) {
    /** The whole NBT of the item, kept as it was: the program, name, author and anything the maker adds later. */
    private var itemNBT: NBTTagCompound? = null
    private var design = ChipDesign.of(null)
    private var runtime: ChipRuntime? = null
    private val inputs = arrayOfNulls<NbtElectricalGateInput>(4)
    private val outputs = arrayOfNulls<NbtElectricalGateOutputProcess>(4)
    private val outputPins = arrayOfNulls<NbtElectricalGateOutput>(4)

    init {
        slowProcessList.add(IProcess { time -> run(time) })
    }

    private fun run(time: Double) {
        val chip = runtime ?: return
        for (i in 0..3) {
            val pin = inputs[i] ?: continue
            chip.inputs[i] = if (pin.connectedComponents.isEmpty()) 0.0 else pin.normalized
        }
        chip.advance(time)
        for (i in 0..3) outputs[i]?.setOutputNormalizedSafe(chip.outputs[i])
    }

    /** Called once, before the element is connected: the program decides which pins exist. */
    private fun setItem(nbt: NBTTagCompound?) {
        itemNBT = nbt?.copy() as NBTTagCompound?
        // a longer string cannot be written to NBT at all and would break saving of the world
        itemNBT?.let { if (utfLength(it.getString(ChipDesign.PROGRAM)) > 65535) it.setString(ChipDesign.PROGRAM, "") }
        design = ChipDesign.of(itemNBT)
        runtime = design.program?.let { ChipRuntime(it) }
        for (i in 0..3) when (design.pin(i)) {
            Pin.INPUT -> inputs[i] = NbtElectricalGateInput("pin$i").also { electricalLoadList.add(it) }
            Pin.OUTPUT -> {
                val pin = NbtElectricalGateOutput("pin$i")
                val process = NbtElectricalGateOutputProcess("pin${i}process", pin)
                electricalLoadList.add(pin)
                electricalComponentList.add(process)
                outputPins[i] = pin
                outputs[i] = process
            }
            Pin.NONE -> {}
        }
    }

    private fun utfLength(s: String) = s.fold(0) { n, c -> n + if (c in '\u0001'..'\u007f') 1 else if (c <= '\u07ff') 2 else 3 }

    override fun readItemStackNBT(nbt: NBTTagCompound?) = setItem(nbt)

    override fun getItemStackNBT(): NBTTagCompound? = itemNBT?.copy() as NBTTagCompound?

    override fun getWailaItemStackNBT(): NBTTagCompound? = getItemStackNBT()?.apply { removeTag(ChipDesign.PROGRAM) }

    override fun readFromNBT(nbt: NBTTagCompound) {
        setItem(if (nbt.hasKey(ITEM, 10)) nbt.getCompoundTag(ITEM) else null)
        super.readFromNBT(nbt)
        if (nbt.hasKey(STATE)) runtime?.load(nbt.getByteArray(STATE))
    }

    override fun writeToNBT(nbt: NBTTagCompound) {
        super.writeToNBT(nbt)
        itemNBT?.let { nbt.setTag(ITEM, it.copy()) }
        runtime?.let { nbt.setByteArray(STATE, it.save()) }
    }

    override fun networkSerialize(stream: DataOutputStream) {
        super.networkSerialize(stream)
        try {
            val bytes = ByteArrayOutputStream()
            itemNBT?.let { CompressedStreamTools.writeCompressed(it, bytes) }
            stream.writeInt(bytes.size())
            bytes.writeTo(stream)
        } catch (e: IOException) {
            e.printStackTrace()
        }
    }

    override fun getElectricalLoad(lrdu: LRDU, mask: Int): ElectricalLoad? {
        val i = ChipPins.index(front, lrdu)
        return inputs[i] ?: outputPins[i]
    }

    override fun getConnectionMask(lrdu: LRDU): Int = when (design.pin(ChipPins.index(front, lrdu))) {
        Pin.INPUT -> NodeBase.maskElectricalInputGate
        Pin.OUTPUT -> NodeBase.maskElectricalOutputGate
        Pin.NONE -> 0
    }

    private fun voltages(kind: Pin): String = (0..3).filter { design.pin(it) == kind }
        .joinToString(", ") { ChipPins.name(it) + " " + Utils.plotVolt("", (inputs[it] ?: outputPins[it])!!.voltage).trim() }

    override fun multiMeterString(): String = design.problem() ?: "I: ${voltages(Pin.INPUT)}  O: ${voltages(Pin.OUTPUT)}"

    override fun getWaila(): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        design.problem()?.let { map[tr("State")] = it }
        for ((kind, label) in listOf(Pin.INPUT to tr("Inputs"), Pin.OUTPUT to tr("Outputs"))) voltages(kind).let { if (it.isNotEmpty()) map[label] = it }
        return map
    }

    companion object {
        private const val ITEM = "chipItem"
        private const val STATE = "chipState"
    }
}

class CustomChipRender(entity: SixNodeEntity, side: Direction, descriptor: SixNodeDescriptor) :
    SixNodeElementRender(entity, side, descriptor) {
    private val descriptor = descriptor as CustomChipDescriptor
    private var itemNBT: NBTTagCompound? = null
    private var design = ChipDesign.of(null)

    override fun publishUnserialize(stream: DataInputStream) {
        super.publishUnserialize(stream)
        try {
            val bytes = ByteArray(stream.readInt())
            stream.readFully(bytes)
            itemNBT = if (bytes.isEmpty()) null else CompressedStreamTools.readCompressed(ByteArrayInputStream(bytes))
        } catch (e: IOException) {
            e.printStackTrace()
        }
        design = ChipDesign.of(itemNBT)
    }

    override fun getItemStackNBT(): NBTTagCompound? = itemNBT?.copy() as NBTTagCompound?

    override fun draw() {
        super.draw()
        front!!.glRotateOnX()
        descriptor.draw(design, ChipMask.of(itemNBT))
    }

    override fun getCableRender(lrdu: LRDU): CableRenderDescriptor? =
        if (design.pin(ChipPins.index(front!!, lrdu)) == Pin.NONE) null else Eln.instance.signalCableDescriptor.render
}
