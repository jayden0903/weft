/**
 * The noise step of any world, with code generated from its noise router (switch gen.compile). Everything is equal to Paper's result to the last bit.
 *
 * <ol>
 * <li>{@code WeftRouterReader} turns the density functions into {@link weft.worldgen.compile.Node}s; equal parts are one node.</li>
 * <li>{@link weft.worldgen.compile.Program} gives the game's markers their meaning for corners of cells, whole cells, blocks and any place.</li>
 * <li>{@link weft.worldgen.compile.Plan} orders the corners in stages, with {@link weft.worldgen.compile.Proof}s of which cells need them, and which cells
 * are stone or open all over.</li>
 * <li>{@link weft.worldgen.compile.Maker} writes a hidden class: columns of corners ({@link weft.worldgen.compile.ColumnMaker}, with the
 * {@link weft.worldgen.compile.Shortcuts} that leave out noises that make no difference) and cells ({@link weft.worldgen.compile.CellMaker}).</li>
 * <li>{@link weft.worldgen.compile.Filler}, which the class extends, does the rest of the step: aquifers, ore veins, structures, the blocks. One object is
 * the memory of one thread; {@link weft.worldgen.compile.Shared} is what all threads of a world have in common. Class and tables go away with the world.</li>
 * </ol>
 *
 * <p>Functions that are not the game's are called as they are. {@link weft.worldgen.compile.Unsupported}, and with it Paper's way: interpolated functions
 * asked value by value inside of others, cell caches where they would answer for another place, a cache_2d around a function of the height, unknown functions
 * with others inside, a beardifier inside of the router, blocks with special shapes or random ticks. {@link weft.worldgen.compile.CompiledStep} logs the
 * reason in one line.</p>
 *
 * <p>For a look at the code of a world: -Dweft.dumpGenerated=folder.</p>
 */
package weft.worldgen.compile;
