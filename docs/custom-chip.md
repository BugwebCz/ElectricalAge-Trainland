# Custom Chip

A SixNode chip (`Custom Chip`, item damage 7564) that runs a program stored in its item. Programmed chips are made by the TrainLand
"Fabrik" mod; there is no recipe. A chip without a program does nothing.

## Mask colour

Fabrik writes the selected mask to the item NBT field `tlfabrik_maska`. Its values are `zelena`, `modra`, `cervena`, `cerna`, `bila`, `zluta` and `fialova`. The renderer reads the colour from the item in the inventory, in hand and after placement. For older orders it checks the last line of Czech, English or Polish lore. The default is green.

## Pins

| `pin` | side |
|---|---|
| 0 | front, marked with a dot |
| 1 | left |
| 2 | back |
| 3 | right |

Left and right are as seen when looking at the chip. On the floor the front points away from the player who placed it, on a wall it
points up; the wrench rotates it. The program decides whether a pin is an input or an output. Unused pins do not connect.
Values 0 to 1 are 0 V to the full signal voltage (`Eln.SVU`, 5 V).

## Item NBT

| Key | Content |
|---|---|
| `tlfabrik` | the program, a JSON string of at most 60 000 characters |
| `tlfabrik_autor` | author shown in the tooltip, optional |
| `display.Name` | name, as from an anvil |

The whole tag is kept when the chip is placed, saved, dug out or picked with the middle mouse button.

```json
{"v":1,"druh":"eln",
 "bloky":[{"id":"a","typ":"vstup","par":{"pin":2}},{"id":"n","typ":"not","par":{}},{"id":"v","typ":"vystup","par":{"pin":0}}],
 "spoje":[{"z":"a.out","do":"n.a"},{"z":"n.out","do":"v.a"}]}
```

At most 64 blocks and 128 wires, one wire per input, one block per pin. Unknown fields are ignored, but unknown blocks, unknown
parameters and values out of range are not: such a chip behaves as an empty one, and its tooltip and Waila say why.

## Running

A step takes 0.05 s whatever the electrical frequency is. Every block reads the outputs of the previous step, so the order of blocks does
not matter and each block delays its signal by one step. A logic input is 0 up to 0.2, 1 from 0.6, and keeps its last value in between.
Values between blocks are not clipped to 0..1, only guarded: not a finite number = 0, limit 1 000 000.

| `typ` | inputs | `par` (default) | output |
|---|---|---|---|
| `vstup` | | `pin` | the pin |
| `vystup` | `a` | `pin` | `a` clipped to 0..1 on the pin |
| `konst` | | `hodnota` (1) | constant |
| `and or nand nor xor xnor` | `a b c` | | unconnected `b`, `c` are left out |
| `not` | `a` | | |
| `pal` | `a b c` | `tabulka` (128) | bit `a*4 + b*2 + c` of the table |
| `rs` | `s r` | | reset wins |
| `d` | `d clk r` | | reset wins |
| `jk` | `j clk k` | | |
| `schmitt` | `a` | `dole` (0.3), `nahore` (0.7) | |
| `osc` | | `f` Hz (1) | square wave |
| `sin`, `pila` | `f` | `f` (1), `min` (0), `max` (1) | sine, saw; the input scales the frequency, unconnected = full |
| `opamp` | `p n` | `zisk` (1000) | `(p - n) * zisk` |
| `zesil` | `a` | `zisk` (1) | `a * zisk` |
| `vca` | `a g` | `zisk` (1) | `a * g * zisk` |
| `soucet` | `a b c` | `ka kb kc` (1) | weighted sum |
| `pid` | `cil mer` | `kp` (1), `ki kd` (0) | integral limited to -1..1 |
| `filtr` | `a` | `f` Hz (1) | first order low-pass |
| `drz` | `a clk` | | sample and hold |
| `zpozdeni` | `a` | `s` (1) | delay |

The state (flip-flops, integrals, phases, delays) is saved with the world, not with the item.

## Code and tests

`sixnode/customchip/ChipProgram.kt` checks a design, `ChipRuntime.kt` runs it; neither uses Minecraft. `CustomChip.kt` is the SixNode.
`src/test/resources/customchip/eln-vektory.json` comes from the web designer (TLFabrik `webtest/`), whose simulator must give the same results.

```bash
VERSION=1.24.8-tl3 ./gradlew --no-daemon build                      # JDK 25, the jar runs on Java 8; VERSION until the commit is tagged
VERSION=1.24.8-tl3 ./gradlew --no-daemon test --tests '*ChipTest*'
bash tools/selftest.sh                                              # places and digs out chips on a throwaway server, restarts it
```
