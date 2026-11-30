package logisticspipes.gametest;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import logisticspipes.LPBlocks;
import logisticspipes.LPConstants;
import logisticspipes.LPItems;
import logisticspipes.config.Configs;
import logisticspipes.interfaces.routing.IRequestItems;
import logisticspipes.modules.LogisticsModule;
import logisticspipes.modules.ModuleCrafter;
import logisticspipes.pipes.PipeItemsCraftingLogistics;
import logisticspipes.pipes.PipeItemsProviderLogistics;
import logisticspipes.pipes.basic.CoreRoutedPipe;
import logisticspipes.pipes.basic.LogisticsBlockGenericPipe;
import logisticspipes.pipes.basic.LogisticsTileGenericPipe;
import logisticspipes.request.RequestTree;
import logisticspipes.routing.order.IOrderInfoProvider.ResourceType;
import logisticspipes.routing.order.LogisticsItemOrder;
import logisticspipes.routing.order.LogisticsItemOrderManager;
import logisticspipes.routing.order.RequestOrderPriority;
import logisticspipes.utils.item.ItemIdentifier;
import logisticspipes.utils.item.ItemIdentifierStack;

@GameTestHolder(LPConstants.LP_MOD_ID)
@PrefixGameTestTemplate(false)
public class RequestPriorityGameTests {
	private static ItemIdentifierStack stack(Item item, int count) {
		return new ItemIdentifierStack(ItemIdentifier.get(new ItemStack(item)), count);
	}

	private static LogisticsItemOrder order(LogisticsItemOrderManager manager, Item item, int count,
			RequestOrderPriority priority, int depth) {
		var order = manager.addOrder(stack(item, count), null, ResourceType.PROVIDER, null);
		priority.register(order, depth);
		return order;
	}

	private static CoreRoutedPipe pipe(GameTestHelper helper, BlockPos pos, Item item) {
		var created = LogisticsBlockGenericPipe.createPipe(item);
		helper.assertTrue(LogisticsBlockGenericPipe.placePipe(created, helper.getLevel(), helper.absolutePos(pos), LPBlocks.pipe.get()), "place pipe");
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

	@GameTest(template = "empty")
	public static void crossProviderDepthAndPartialReservations(GameTestHelper helper) {
		var group = new RequestOrderPriority();
		var first = new LogisticsItemOrderManager(null);
		var second = new LogisticsItemOrderManager(null);
		var upper = order(first, Items.IRON_INGOT, 4, group, 1);
		var deep = order(second, Items.IRON_INGOT, 9, group, 3);
		var middle = order(first, Items.IRON_INGOT, 5, group, 2);
		helper.assertFalse(upper.canSend(), "upper ignores another provider's deeper reservation");
		helper.assertFalse(middle.canSend(), "middle bypasses deepest input");
		helper.assertTrue(deep.canSend(), "deep input blocked");
		second.sendSuccessfull(8, false, null);
		helper.assertFalse(middle.canSend(), "partial shipment releases entire reservation");
		second.sendSuccessfull(1, false, null);
		helper.assertTrue(middle.canSend(), "must release when queued, without waiting for arrival");
		helper.assertTrue(first.peekAtTopSendableRequest(ResourceType.PROVIDER) == middle, "queue fails to skip blocked head");
		first.sendSuccessfull(5, false, null);
		helper.assertTrue(upper.canSend(), "upper not released after lower inputs shipped");
		helper.succeed();
	}

	@GameTest(template = "empty")
	public static void unrelatedItemsRequestsAndEqualDepthProceed(GameTestHelper helper) {
		var group = new RequestOrderPriority();
		var manager = new LogisticsItemOrderManager(null);
		var upper = order(manager, Items.IRON_INGOT, 4, group, 1);
		var redstone = order(manager, Items.REDSTONE, 4, group, 1);
		var otherRequest = order(manager, Items.IRON_INGOT, 4, new RequestOrderPriority(), 0);
		var lower = order(manager, Items.IRON_INGOT, 8, group, 3);
		var equal = order(manager, Items.IRON_INGOT, 2, group, 3);
		helper.assertFalse(upper.canSend(), "shared material not blocked");
		helper.assertTrue(redstone.canSend() && otherRequest.canSend(), "independent work blocked");
		helper.assertTrue(lower.canSend() && equal.canSend(), "equal depth serialized");
		helper.assertTrue(manager.peekAtTopSendableRequest(ResourceType.PROVIDER) == redstone, "independent item stuck behind blocked head");
		helper.succeed();
	}

	@GameTest(template = "empty")
	public static void cancellationReleasesAndBlockedOrdersRemainVisible(GameTestHelper helper) {
		var group = new RequestOrderPriority();
		var first = new LogisticsItemOrderManager(null);
		var second = new LogisticsItemOrderManager(null);
		var upper = order(first, Items.IRON_INGOT, 2, group, 1);
		order(second, Items.IRON_INGOT, 6, group, 2);
		helper.assertTrue(first.hasOrders(ResourceType.PROVIDER), "blocked order disappeared");
		helper.assertTrue(first.peekAtTopSendableRequest(ResourceType.PROVIDER) == null, "blocked order eligible");
		second.sendFailed();
		helper.assertTrue(upper.canSend(), "failed/cancelled reservation not released");
		helper.assertTrue(first.peekAtTopSendableRequest(ResourceType.PROVIDER) == upper, "released order unavailable");
		helper.succeed();
	}

	@GameTest(template = "empty")
	public static void extrasDoNotBypassReservationsOrBlockUnrelatedWork(GameTestHelper helper) {
		var group = new RequestOrderPriority();
		var manager = new LogisticsItemOrderManager(null);
		var other = new LogisticsItemOrderManager(null);
		var upper = order(manager, Items.IRON_INGOT, 2, group, 1);
		var extra = manager.addExtra(new logisticspipes.request.resources.DictResource(stack(Items.IRON_INGOT, 4), null));
		order(other, Items.IRON_INGOT, 5, group, 2);
		var independent = order(manager, Items.REDSTONE, 3, group, 1);
		helper.assertTrue(manager.peekAtTopSendableRequest(ResourceType.PROVIDER, ResourceType.EXTRA) == independent,
				"extra bypasses reserved order or blocks independent material");
		manager.sendSuccessfull(3, false, null);
		helper.assertTrue(manager.peekAtTopSendableRequest(ResourceType.PROVIDER, ResourceType.EXTRA) == null,
				"extra leaves while real same-item order is blocked");
		other.sendFailed();
		helper.assertTrue(manager.peekAtTopSendableRequest(ResourceType.PROVIDER, ResourceType.EXTRA) == upper, "upper not released");
		manager.sendSuccessfull(2, false, null);
		helper.assertTrue(manager.peekAtTopSendableRequest(ResourceType.EXTRA) == extra, "extra lost after real order completes");
		helper.succeed();
	}

	/** Real RequestTree + real routing and crafting templates, including a batch root. */
	@GameTest(template = "empty", timeoutTicks = 160)
	public static void requestTreeAssignsPriorityToSharedIngredients(GameTestHelper helper) {
		checkRequestTree(helper, false, false);
	}

	@GameTest(template = "empty", timeoutTicks = 160)
	public static void requestListSharesPriorityAcrossItsTrees(GameTestHelper helper) {
		checkRequestTree(helper, true, false);
	}

	@GameTest(template = "empty", timeoutTicks = 160)
	public static void stockedIntermediateNeedsNoLowerReservation(GameTestHelper helper) {
		checkRequestTree(helper, false, true);
	}

	private static void checkRequestTree(GameTestHelper helper, boolean batch, boolean stocked) {
		var sourcePos = new BlockPos(0, 3, 1);
		var topPos = new BlockPos(2, 3, 1);
		var lowerPos = new BlockPos(4, 3, 1);
		var requestPos = new BlockPos(2, 3, 3);
		var source = (PipeItemsProviderLogistics) pipe(helper, sourcePos, LPItems.pipeProvider.get());
		var top = (PipeItemsCraftingLogistics) pipe(helper, topPos, LPItems.pipeCrafting.get());
		var lower = (PipeItemsCraftingLogistics) pipe(helper, lowerPos, LPItems.pipeCrafting.get());
		var request = pipe(helper, requestPos, LPItems.pipeRequest.get());
		List<CoreRoutedPipe> network = new ArrayList<>(List.of(source, top, lower, request));
		for (var pos : List.of(new BlockPos(1, 3, 1), new BlockPos(3, 3, 1), new BlockPos(2, 3, 2))) {
			network.add(pipe(helper, pos, LPItems.pipeBasic.get()));
		}
		for (var pos : List.of(sourcePos, topPos, lowerPos, requestPos)) helper.setBlock(pos.below(), Blocks.BARREL);
		var inventory = (BarrelBlockEntity) helper.getBlockEntity(sourcePos.below());
		inventory.setItem(0, new ItemStack(Items.IRON_INGOT, 64));
		if (stocked) inventory.setItem(1, new ItemStack(Items.GOLD_INGOT));
		var topRecipe = top.getDummyInventory();
		topRecipe.setItem(0, new ItemStack(Items.IRON_INGOT, 2));
		topRecipe.setItem(1, new ItemStack(Items.GOLD_INGOT));
		topRecipe.setItem(9, new ItemStack(Items.DIAMOND));
		lower.getDummyInventory().setItem(0, new ItemStack(Items.IRON_INGOT, 3));
		lower.getDummyInventory().setItem(9, new ItemStack(Items.GOLD_INGOT));
		// Keep inventory snapshots stable until planning; enable just for request.
		for (var p : network) p.setEnabled(false);
		helper.runAfterDelay(35, () -> {
			for (int pass = 0; pass < 4; pass++) for (var p : network) p.getRouter().update(true, p);
			for (var p : network) p.setEnabled(true);
			boolean success;
			try {
				if (batch) {
					success = RequestTree.request(List.of(stack(Items.IRON_INGOT, 1), stack(Items.DIAMOND, 1)),
							(IRequestItems) request, null, RequestTree.defaultRequestFlags, null);
				} else {
					success = RequestTree.request(stack(Items.DIAMOND, 1), (IRequestItems) request, null, null);
				}
			} finally {
				source.setEnabled(false);
			}
			helper.assertTrue(success, "real nested request could not be planned");
			LogisticsItemOrder upper = null, deep = null, direct = null;
			for (var o : source.getItemOrderManager()) {
				if (o.getResource().getItem().equals(stack(Items.IRON_INGOT, 1).getItem())) {
					if (o.getDestination().getRouter() == top.getRouter()) upper = o;
					if (o.getDestination().getRouter() == lower.getRouter()) deep = o;
					if (o.getDestination().getRouter() == request.getRouter()) direct = o;
				}
			}
			helper.assertTrue(upper != null && upper.getAmount() == 2, "missing upper iron reservation");
			if (stocked) {
				helper.assertTrue(deep == null && upper.canSend(), "stocked intermediate still blocks direct input");
			} else {
				helper.assertTrue(deep != null && deep.getAmount() == 3 && deep.canSend(), "missing lower iron reservation");
				helper.assertFalse(upper.canSend(), "fullFill did not attach shared depth priority");
				if (batch) helper.assertTrue(direct != null && !direct.canSend(), "batch uses independent priority contexts");
				helper.assertTrue(source.getItemOrderManager().peekAtTopSendableRequest(ResourceType.PROVIDER) == deep, "deeper input not selected");
				source.getItemOrderManager().sendSuccessfull(3, false, null);
				helper.assertTrue(upper.canSend(), "upper not released after lower shipment");
				if (batch) helper.assertFalse(direct.canSend(), "direct request bypasses middle depth");
			}
			helper.succeed();
		});
	}

	/** Full lower furnace must retain the upper provider's stock, then send partial batches. */
	@GameTest(template = "empty", timeoutTicks = 80)
	public static void providerKeepsUpperStockWhileLowerInputFull(GameTestHelper helper) {
		var sourcePos = new BlockPos(0, 3, 0);
		var otherPos = new BlockPos(0, 3, 3);
		var machinePos = new BlockPos(3, 2, 3);
		var source = (PipeItemsProviderLogistics) pipe(helper, sourcePos, LPItems.pipeProvider.get());
		var other = (PipeItemsProviderLogistics) pipe(helper, otherPos, LPItems.pipeProvider.get());
		var upperTarget = pipe(helper, new BlockPos(3, 3, 0), LPItems.pipeRequest.get());
		helper.setBlock(machinePos, Blocks.FURNACE);
		var lowerTarget = pipe(helper, machinePos.above(), LPItems.pipeCrafting.get());
		helper.setBlock(sourcePos.below(), Blocks.CHEST);
		helper.setBlock(otherPos.below(), Blocks.CHEST);
		var stock = (ChestBlockEntity) helper.getBlockEntity(sourcePos.below());
		var otherStock = (ChestBlockEntity) helper.getBlockEntity(otherPos.below());
		stock.setItem(0, new ItemStack(Items.RAW_IRON, 8));
		otherStock.setItem(0, new ItemStack(Items.RAW_IRON, 8));
		source.setEnabled(false);
		other.setEnabled(false);
		helper.runAfterDelay(10, () -> withoutPower(() -> {
			var furnace = (net.minecraft.world.Container) helper.getBlockEntity(machinePos);
			furnace.setItem(0, new ItemStack(Items.RAW_IRON, 64));
			var group = new RequestOrderPriority();
			var upper = source.getItemOrderManager().addOrder(stack(Items.RAW_IRON, 8), (IRequestItems) upperTarget, ResourceType.PROVIDER, null);
			var lower = other.getItemOrderManager().addOrder(stack(Items.RAW_IRON, 8), (IRequestItems) lowerTarget, ResourceType.PROVIDER, null);
			group.register(upper, 1); group.register(lower, 3);
			helper.assertTrue(upper.canSend(), "full lower machine reserves material it cannot accept");
			helper.assertTrue(stock.getItem(0).getCount() == 8, "upper stock extracted");
			helper.assertTrue(other.getLogisticsModule().sendStack(lower.getResource().stack, 8, lowerTarget.getRouterId(), null) == 0, "lower sent into full machine");
			furnace.removeItem(0, 3);
			helper.assertFalse(upper.canSend(), "higher ready input lost depth priority");
			helper.assertTrue(other.getLogisticsModule().sendStack(lower.getResource().stack, 8, lowerTarget.getRouterId(), null) == 3, "lower did not respect partial capacity");
			helper.assertTrue(lower.getAmount() == 5 && upper.canSend(), "queued inputs filling the lower machine still block other destinations");
			furnace.removeItem(0, 5);
			helper.assertTrue(other.getLogisticsModule().sendStack(lower.getResource().stack, 8, lowerTarget.getRouterId(), null) == 5, "queued count not subtracted correctly");
			helper.assertTrue(upper.canSend(), "upper waits for arrival/production");
			helper.assertTrue(source.getLogisticsModule().sendStack(upper.getResource().stack, 8, upperTarget.getRouterId(), null) == 8, "upper does not resume");
			helper.succeed();
		}));
	}

	@GameTest(template = "empty", timeoutTicks = 80)
	public static void crafterChoosesLowerOrderBeforeUpper(GameTestHelper helper) {
		var pos = new BlockPos(0, 3, 0);
		var source = pipe(helper, pos, LPItems.pipeCrafting.get());
		var upperTarget = pipe(helper, new BlockPos(3, 3, 0), LPItems.pipeRequest.get());
		var lowerTarget = pipe(helper, new BlockPos(3, 3, 3), LPItems.pipeRequest.get());
		helper.setBlock(pos.below(), Blocks.CHEST);
		var stock = (ChestBlockEntity) helper.getBlockEntity(pos.below());
		stock.setItem(0, new ItemStack(Items.IRON_INGOT, 3));
		source.setEnabled(false);
		ModuleCrafter module = new ModuleCrafter() {
			@Override protected int itemsToExtract() { return 64; }
			@Override protected int stacksToExtract() { return 4; }
		};
		module.registerHandler(source, source);
		module.registerPosition(LogisticsModule.ModulePositionType.IN_PIPE, 0);
		module.dummyInventory.setItem(9, new ItemStack(Items.IRON_INGOT));
		helper.runAfterDelay(10, () -> {
			var group = new RequestOrderPriority();
			var upper = source.getItemOrderManager().addOrder(stack(Items.IRON_INGOT, 2), (IRequestItems) upperTarget, ResourceType.CRAFTING, null);
			var lower = source.getItemOrderManager().addOrder(stack(Items.IRON_INGOT, 3), (IRequestItems) lowerTarget, ResourceType.CRAFTING, null);
			group.register(upper, 1); group.register(lower, 2);
			helper.startSequence().thenWaitUntil(() -> helper.assertTrue(source.isNthTick(6), "extraction tick"))
					.thenExecute(() -> withoutPower(() -> {
						module.enabledUpdateEntity();
						helper.assertTrue(lower.isFinished() && upper.getAmount() == 2, "craft output went to upper before lower");
						helper.assertTrue(stock.isEmpty() && lowerTarget.countOnRoute(stack(Items.IRON_INGOT, 1).getItem()) == 3, "lower output not queued");
						stock.setItem(0, new ItemStack(Items.IRON_INGOT, 2));
						module.enabledUpdateEntity();
						helper.assertTrue(upper.isFinished() && stock.isEmpty(), "upper crafting order does not resume");
					})).thenSucceed();
		});
	}

	/** Reproduces the live tablet/cube circular wait with two real LP tables.
	 * Shields model non-stackable tablets; test-only recipes exercise getOutput.
	 */
	@GameTest(template = "empty", timeoutTicks = 300)
	public static void fullProducerDrainsThroughConsumerMissingSharedInput(GameTestHelper helper) {
		checkFullProducerConsumer(helper, 1);
	}

	@GameTest(template = "empty", timeoutTicks = 300)
	public static void consumerRequiringTwoNonStackableIntermediatesDrains(GameTestHelper helper) {
		checkFullProducerConsumer(helper, 2);
	}

	private static void checkFullProducerConsumer(GameTestHelper helper, int intermediatesPerProduct) {
		Item output = intermediatesPerProduct == 1 ? Items.DIAMOND : Items.EMERALD;
		int intermediates = 4 * intermediatesPerProduct;
		var lowPos = new BlockPos(0, 3, 1);
		var highPos = new BlockPos(2, 3, 1);
		var sourcePos = new BlockPos(4, 3, 1);
		var low = (PipeItemsCraftingLogistics) pipe(helper, lowPos, LPItems.pipeCrafting.get());
		var high = (PipeItemsCraftingLogistics) pipe(helper, highPos, LPItems.pipeCrafting.get());
		var source = (PipeItemsProviderLogistics) pipe(helper, sourcePos, LPItems.pipeProvider.get());
		var sink = pipe(helper, new BlockPos(2, 3, 3), LPItems.pipeRequest.get());
		var network = new ArrayList<CoreRoutedPipe>(List.of(low, high, source, sink));
		for (var pos : List.of(new BlockPos(1, 3, 1), new BlockPos(3, 3, 1), new BlockPos(2, 3, 2))) {
			network.add(pipe(helper, pos, LPItems.pipeBasic.get()));
		}
		helper.setBlock(lowPos.below(), logisticspipes.LPRegistries.CRAFTER.get());
		helper.setBlock(highPos.below(), logisticspipes.LPRegistries.CRAFTER.get());
		helper.setBlock(sourcePos.below(), Blocks.BARREL);
		helper.setBlock(new BlockPos(2, 2, 3), Blocks.BARREL);
		var lowTable = (logisticspipes.blocks.crafting.LogisticsCraftingTableTileEntity) helper.getBlockEntity(lowPos.below());
		var highTable = (logisticspipes.blocks.crafting.LogisticsCraftingTableTileEntity) helper.getBlockEntity(highPos.below());
		var stock = (BarrelBlockEntity) helper.getBlockEntity(sourcePos.below());
		var result = (BarrelBlockEntity) helper.getBlockEntity(new BlockPos(2, 2, 3));
		helper.setBlock(new BlockPos(1, 3, 2), LPBlocks.powerJunction.get());
		helper.setBlock(new BlockPos(1, 3, 3), logisticspipes.LPRegistries.CREATIVE_POWER_SOURCE.get());
		lowTable.matrix.setItem(0, new ItemStack(Items.REDSTONE));
		lowTable.matrix.setItem(1, new ItemStack(Items.GOLD_INGOT));
		lowTable.inv.setItem(0, new ItemStack(Items.REDSTONE, 64));
		for (int i = 1; i < 18; i++) lowTable.inv.setItem(i, new ItemStack(Items.GOLD_INGOT, 64));
		highTable.matrix.setItem(0, new ItemStack(Items.REDSTONE));
		highTable.matrix.setItem(1, new ItemStack(Items.SHIELD));
		if (intermediatesPerProduct == 2) highTable.matrix.setItem(2, new ItemStack(Items.SHIELD));
		for (int i = 1; i < 18; i++) highTable.inv.setItem(i, new ItemStack(Items.SHIELD));
		stock.setItem(0, new ItemStack(Items.REDSTONE, intermediates + 4));
		low.getDummyInventory().setItem(0, new ItemStack(Items.REDSTONE));
		low.getDummyInventory().setItem(1, new ItemStack(Items.GOLD_INGOT));
		low.getDummyInventory().setItem(9, new ItemStack(Items.SHIELD));
		high.getDummyInventory().setItem(0, new ItemStack(Items.REDSTONE));
		high.getDummyInventory().setItem(1, new ItemStack(Items.SHIELD));
		if (intermediatesPerProduct == 2) high.getDummyInventory().setItem(2, new ItemStack(Items.SHIELD));
		high.getDummyInventory().setItem(9, new ItemStack(output));
		for (var p : network) p.setEnabled(false);
		helper.runAfterDelay(35, () -> {
			for (int pass = 0; pass < 4; pass++) for (var p : network) p.getRouter().update(true, p);
			for (var p : network) if (p != source) p.setEnabled(true);
			var group = new RequestOrderPriority();
			var lowInput = source.getItemOrderManager().addOrder(stack(Items.REDSTONE, intermediates), low, ResourceType.PROVIDER, null);
			var highInput = source.getItemOrderManager().addOrder(stack(Items.REDSTONE, 4), high, ResourceType.PROVIDER, null);
			var tablets = low.getItemOrderManager().addOrder(stack(Items.SHIELD, intermediates), high, ResourceType.CRAFTING, null);
			var cubes = high.getItemOrderManager().addOrder(stack(output, 4), (IRequestItems) sink, ResourceType.CRAFTING, null);
			group.register(lowInput, 4, source.getRouterId());
			group.register(highInput, 3, source.getRouterId());
			group.register(tablets, 3, low.getRouterId());
			group.register(cubes, 2, high.getRouterId());
			helper.assertTrue(logisticspipes.logistics.LogisticsManager.getActiveDeliveryLimit(new ItemStack(Items.REDSTONE), low.getRouter(), null) == 0, "producer input should be full");
			helper.assertTrue(logisticspipes.logistics.LogisticsManager.getActiveDeliveryLimit(new ItemStack(Items.SHIELD), high.getRouter(), null) == 0, "consumer should be full of non-stackable intermediates");
			helper.assertTrue(highInput.canSend(), "shared ingredient cannot drain blocked downstream consumer");
			// Output room alone cannot prove that the producer has its missing inputs.
			highTable.inv.setItem(17, ItemStack.EMPTY);
			helper.assertTrue(highInput.canSend(), "output room reintroduced input deadlock while producer input is full");
			highTable.inv.setItem(17, new ItemStack(Items.SHIELD));
			// Manually drive provider under no-energy mode; crafting uses its own
			// real ticks and the table's configured zero test power cost below.
			int previousCost = Configs.LOGISTICS_CRAFTING_TABLE_POWER_USAGE;
			// Drive provider explicitly; real power also permits transport and crafting between checks.
			helper.runAfterDelay(230, () -> org.apache.logging.log4j.LogManager.getLogger("LPPriorityTest").info(
					"backpressure state: lowInput={} highInput={} tablets={} cubes={} source={} lowInv={} highInv={} result={}",
					lowInput.getAmount(), highInput.getAmount(), tablets.getAmount(), cubes.getAmount(), stock.getItem(0), lowTable.inv, highTable.inv, result.getItem(0)));
			helper.succeedWhen(() -> {
				Configs.LOGISTICS_CRAFTING_TABLE_POWER_USAGE = 0;
				try {
					withoutPower(() -> {
						source.getLogisticsModule().tick();
						low.enabledUpdateEntity(); high.enabledUpdateEntity();
					});
				} finally {
					Configs.LOGISTICS_CRAFTING_TABLE_POWER_USAGE = previousCost;
				}
				int count = 0;
				for (int i = 0; i < result.getContainerSize(); i++) if (result.getItem(i).is(output)) count += result.getItem(i).getCount();
				helper.assertTrue(count == 4, "full two-table chain still stalled; delivered " + count);
				helper.assertTrue(lowInput.isFinished() && highInput.isFinished() && tablets.isFinished() && cubes.isFinished(), "orders remain after draining chain");
			});
		});
	}

}
