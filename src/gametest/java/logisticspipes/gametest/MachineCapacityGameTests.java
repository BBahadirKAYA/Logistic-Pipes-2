package logisticspipes.gametest;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.registries.ForgeRegistries;

import logisticspipes.LPBlocks;
import logisticspipes.LPConstants;
import logisticspipes.LPItems;
import logisticspipes.config.Configs;
import logisticspipes.interfaces.routing.IRequestItems;
import logisticspipes.logistics.LogisticsManager;
import logisticspipes.modules.LogisticsModule;
import logisticspipes.modules.ModuleCrafter;
import logisticspipes.pipes.PipeItemsProviderLogistics;
import logisticspipes.pipes.basic.CoreRoutedPipe;
import logisticspipes.pipes.basic.LogisticsBlockGenericPipe;
import logisticspipes.pipes.basic.LogisticsTileGenericPipe;
import logisticspipes.routing.order.IOrderInfoProvider.ResourceType;
import logisticspipes.utils.item.ItemIdentifier;
import logisticspipes.utils.item.ItemIdentifierStack;

/** Real item handlers, source extraction, pending orders and queued reservations. */
@GameTestHolder(LPConstants.LP_MOD_ID)
@PrefixGameTestTemplate(false)
public class MachineCapacityGameTests {
	private static final BlockPos SOURCE = new BlockPos(0, 3, 0);
	private static final BlockPos MACHINE = new BlockPos(3, 2, 3);

	private static CoreRoutedPipe placePipe(GameTestHelper helper, BlockPos pos, Item item) {
		var pipe = LogisticsBlockGenericPipe.createPipe(item);
		helper.assertTrue(LogisticsBlockGenericPipe.placePipe(pipe, helper.getLevel(), helper.absolutePos(pos), LPBlocks.pipe.get()), "place pipe");
		return (CoreRoutedPipe) ((LogisticsTileGenericPipe) helper.getBlockEntity(pos)).pipe;
	}

	private static void withoutPower(Runnable action) {
		boolean previous = Configs.LOGISTICS_POWER_USAGE_DISABLED;
		try {
			Configs.LOGISTICS_POWER_USAGE_DISABLED = true;
			action.run();
		} finally {
			Configs.LOGISTICS_POWER_USAGE_DISABLED = previous;
		}
	}

	@GameTest(template = "empty", timeoutTicks = 80)
	public static void providerWaitsForSmeltingInput(GameTestHelper helper) {
		checkProvider(helper, Blocks.FURNACE, Items.RAW_IRON, LPItems.pipeCrafting.get());
	}

	@GameTest(template = "empty", timeoutTicks = 80)
	public static void satelliteReservesSmallBatches(GameTestHelper helper) {
		checkProvider(helper, Blocks.FURNACE, Items.RAW_IRON, LPItems.pipeSatellite.get());
	}

	@GameTest(template = "empty", timeoutTicks = 80)
	public static void providerWaitsForMekanismSmelter(GameTestHelper helper) {
		checkMekanism(helper, "energized_smelter", Items.RAW_IRON);
	}

	@GameTest(template = "empty", timeoutTicks = 80)
	public static void providerWaitsForMekanismInfuser(GameTestHelper helper) {
		checkMekanism(helper, "metallurgic_infuser", Items.IRON_INGOT);
	}

	@GameTest(template = "empty", timeoutTicks = 80)
	public static void providerWaitsForMekanismSmeltingFactory(GameTestHelper helper) {
		checkMekanism(helper, "ultimate_smelting_factory", Items.RAW_IRON);
	}

	@GameTest(template = "empty", timeoutTicks = 80)
	public static void providerWaitsForMekanismInfusingFactory(GameTestHelper helper) {
		checkMekanism(helper, "ultimate_infusing_factory", Items.IRON_INGOT);
	}

	@GameTest(template = "empty", timeoutTicks = 80)
	public static void requestPipeWithoutSinkStillAcceptsOrders(GameTestHelper helper) {
		CoreRoutedPipe target = placePipe(helper, MACHINE.above(), LPItems.pipeRequest.get());
		helper.runAfterDelay(4, () -> {
			helper.assertTrue(LogisticsManager.getActiveDeliveryLimit(new ItemStack(Items.IRON_INGOT), target.getRouter(), null) == Integer.MAX_VALUE,
					"legacy request pipe blocked because it has no sink module");
			helper.succeed();
		});
	}

	private static void checkMekanism(GameTestHelper helper, String name, Item ingredient) {
		if (!net.minecraftforge.fml.ModList.get().isLoaded("mekanism")) {
			org.apache.logging.log4j.LogManager.getLogger("LPGameTests").info("Mekanism absent; skipping capacity test for {}", name);
			helper.succeed();
			return;
		}
		Block block = ForgeRegistries.BLOCKS.getValue(new ResourceLocation("mekanism", name));
		helper.assertTrue(block != null && block != Blocks.AIR, "Mekanism machine missing");
		checkProvider(helper, block, ingredient, LPItems.pipeCrafting.get());
	}

	private static IItemHandler input(GameTestHelper helper) {
		return helper.getBlockEntity(MACHINE).getCapability(ForgeCapabilities.ITEM_HANDLER, Direction.UP).orElseThrow(
				() -> new IllegalStateException("machine exposes no top item handler"));
	}

	private static int fillInput(GameTestHelper helper, Item ingredient) {
		IItemHandler handler = input(helper);
		int firstSlot = -1;
		for (int slot = 0; slot < handler.getSlots(); slot++) {
			if (handler.insertItem(slot, new ItemStack(ingredient, 64), true).getCount() < 64) {
				helper.assertTrue(handler.insertItem(slot, new ItemStack(ingredient, 64), false).isEmpty(), "fill input");
				if (firstSlot == -1) firstSlot = slot;
			}
		}
		if (firstSlot >= 0) return firstSlot;
		throw new IllegalStateException("machine rejected test ingredient");
	}

	private static void consumeInput(GameTestHelper helper, int slot, int amount) {
		var tile = helper.getBlockEntity(MACHINE);
		if (tile instanceof net.minecraft.world.Container container) {
			helper.assertTrue(container.removeItem(slot, amount).getCount() == amount, "consume furnace input");
		} else {
			// Mekanism intentionally forbids external extraction of an input. Model
			// internal recipe consumption through its inventory slot, not a pipe.
			try {
				var slots = (java.util.List<?>) tile.getClass().getMethod("getInventorySlots", Direction.class).invoke(tile, Direction.UP);
				Object internalSlot = slots.get(slot);
				ItemStack remainder = input(helper).getStackInSlot(slot).copy();
				remainder.shrink(amount);
				internalSlot.getClass().getMethod("setStack", ItemStack.class).invoke(internalSlot, remainder);
			} catch (ReflectiveOperationException e) {
				throw new RuntimeException("consume Mekanism input", e);
			}
		}
	}

	private static void checkProvider(GameTestHelper helper, Block machine, Item ingredient, Item targetPipe) {
		helper.setBlock(MACHINE, machine);
		CoreRoutedPipe target = placePipe(helper, MACHINE.above(), targetPipe);
		PipeItemsProviderLogistics source = (PipeItemsProviderLogistics) placePipe(helper, SOURCE, LPItems.pipeProvider.get());
		source.setEnabled(false); // Drive extraction explicitly; no automatic ticks between assertions.
		helper.setBlock(SOURCE.below(), Blocks.CHEST);
		ChestBlockEntity stock = (ChestBlockEntity) helper.getBlockEntity(SOURCE.below());
		stock.setItem(0, new ItemStack(ingredient, 64));
		stock.setItem(1, new ItemStack(ingredient, 64));
		helper.runAfterDelay(10, () -> withoutPower(() -> {
			int slot = fillInput(helper, ingredient);
			ItemIdentifier id = ItemIdentifier.get(new ItemStack(ingredient));
			var order = source.getItemOrderManager().addOrder(new ItemIdentifierStack(id, 128), (IRequestItems) target, ResourceType.PROVIDER, null);
			int sent = source.getLogisticsModule().sendStack(new ItemIdentifierStack(id, 128), 64, target.getRouterId(), null);
			helper.assertTrue(sent == 0 && stock.getItem(0).getCount() == 64, "full input pulled stock");
			helper.assertTrue(order.getAmount() == 128, "full input discarded pending order");
			// Model machine consumption without an LP cache invalidation.
			consumeInput(helper, slot, 3);
			sent = source.getLogisticsModule().sendStack(new ItemIdentifierStack(id, 128), 64, target.getRouterId(), null);
			helper.assertTrue(sent == 3 && stock.getItem(0).getCount() == 61, "partial input was not capped at three");
			helper.assertTrue(order.getAmount() == 125 && target.countOnRoute(id) == 3, "queued items not reserved exactly once");
			sent = source.getLogisticsModule().sendStack(new ItemIdentifierStack(id, 125), 64, target.getRouterId(), null);
			helper.assertTrue(sent == 0 && stock.getItem(0).getCount() == 61, "same-tick send reused reserved space");
			// A one-item probe must see space after a small in-flight batch.
			consumeInput(helper, slot, 2);
			helper.assertTrue(LogisticsManager.getActiveDeliveryLimit(new ItemStack(ingredient), target.getRouter(), null) == 2, "in-flight count hides newly freed capacity");
			sent = source.getLogisticsModule().sendStack(new ItemIdentifierStack(id, 125), 64, target.getRouterId(), null);
			helper.assertTrue(sent == 2 && target.countOnRoute(id) == 5 && order.getAmount() == 123, "pending order did not resume");
			helper.assertTrue(LogisticsManager.getActiveDeliveryLimit(new ItemStack(Items.RAW_GOLD), target.getRouter(), null) == 0, "another type reused reserved input slots");
			helper.succeed();
		}));
	}

	@GameTest(template = "empty", timeoutTicks = 200)
	public static void queuedCapacityReleasedAfterRealDelivery(GameTestHelper helper) {
		helper.setBlock(MACHINE, Blocks.FURNACE);
		CoreRoutedPipe target = placePipe(helper, MACHINE.above(), LPItems.pipeCrafting.get());
		CoreRoutedPipe source = placePipe(helper, new BlockPos(0, 3, 3), LPItems.pipeBasic.get());
		placePipe(helper, new BlockPos(1, 3, 3), LPItems.pipeBasic.get());
		placePipe(helper, new BlockPos(2, 3, 3), LPItems.pipeBasic.get());
		helper.setBlock(new BlockPos(1, 3, 2), LPBlocks.powerJunction.get());
		helper.setBlock(new BlockPos(2, 3, 2), logisticspipes.LPRegistries.CREATIVE_POWER_SOURCE.get());
		helper.runAfterDelay(30, () -> {
			ItemIdentifier id = ItemIdentifier.get(new ItemStack(Items.RAW_IRON));
			source.sendStack(new ItemStack(Items.RAW_IRON, 4), target.getRouterId(),
					logisticspipes.pipes.basic.CoreRoutedPipe.ItemSendMode.Normal, null, Direction.DOWN);
			helper.assertTrue(target.countOnRoute(id) == 4, "queue did not reserve four items");
			helper.runAfterDelay(1, () -> {
				helper.assertTrue(target.countOnRoute(id) == 4, "dispatch double-counted queued items");
				helper.succeedWhen(() -> {
					helper.assertTrue(input(helper).getStackInSlot(0).getCount() == 4, "four items have not reached furnace");
					helper.assertTrue(target.countOnRoute(id) == 0, "arrival did not release reservation");
					helper.assertTrue(LogisticsManager.getActiveDeliveryLimit(new ItemStack(Items.RAW_IRON), target.getRouter(), null) == 60,
							"capacity after delivery is not sixty");
				});
			});
		});
	}

	@GameTest(template = "empty", timeoutTicks = 80)
	public static void crafterKeepsOutputUntilInputHasRoom(GameTestHelper helper) {
		helper.setBlock(MACHINE, Blocks.FURNACE);
		CoreRoutedPipe target = placePipe(helper, MACHINE.above(), LPItems.pipeCrafting.get());
		CoreRoutedPipe source = placePipe(helper, SOURCE, LPItems.pipeCrafting.get());
		source.setEnabled(false);
		helper.setBlock(SOURCE.below(), Blocks.CHEST);
		ChestBlockEntity stock = (ChestBlockEntity) helper.getBlockEntity(SOURCE.below());
		stock.setItem(0, new ItemStack(Items.RAW_IRON, 64));
		// Fast extraction exercises the same path as upgraded production crafters.
		ModuleCrafter module = new ModuleCrafter() {
			@Override protected int itemsToExtract() { return 64; }
			@Override protected int stacksToExtract() { return 4; }
		};
		module.registerHandler(source, source);
		module.registerPosition(LogisticsModule.ModulePositionType.IN_PIPE, 0);
		module.dummyInventory.setItem(9, new ItemStack(Items.RAW_IRON));
		helper.runAfterDelay(10, () -> {
			int slot = fillInput(helper, Items.RAW_IRON);
			ItemIdentifier id = ItemIdentifier.get(new ItemStack(Items.RAW_IRON));
			var order = source.getItemOrderManager().addOrder(new ItemIdentifierStack(id, 64), (IRequestItems) target, ResourceType.CRAFTING, null);
			helper.succeedWhen(() -> {
				helper.assertTrue(source.isNthTick(6), "wait for crafter extraction tick");
				withoutPower(() -> {
					module.enabledUpdateEntity();
					helper.assertTrue(stock.getItem(0).getCount() == 64 && order.getAmount() == 64, "crafter extracted for full destination");
					consumeInput(helper, slot, 3);
					module.enabledUpdateEntity();
					helper.assertTrue(stock.getItem(0).getCount() == 61 && order.getAmount() == 61, "crafter ignored partial capacity");
					helper.assertTrue(target.countOnRoute(id) == 3, "crafter reused queued reservation");
				});
			});
		});
	}
}
