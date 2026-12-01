package logisticspipes.gametest;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;

import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import logisticspipes.LPBlocks;
import logisticspipes.LPConstants;
import logisticspipes.LPItems;
import logisticspipes.LPRegistries;
import logisticspipes.blocks.crafting.LogisticsCraftingTableTileEntity;
import logisticspipes.config.Configs;
import logisticspipes.interfaces.routing.ICraftItems;
import logisticspipes.interfaces.routing.IRequestItems;
import logisticspipes.logistics.LogisticsManager;
import logisticspipes.modules.LogisticsModule;
import logisticspipes.modules.ModuleCrafter;
import logisticspipes.pipes.PipeItemsCraftingLogistics;
import logisticspipes.pipes.PipeItemsProviderLogistics;
import logisticspipes.pipes.basic.CoreRoutedPipe;
import logisticspipes.pipes.basic.LogisticsBlockGenericPipe;
import logisticspipes.pipes.basic.LogisticsTileGenericPipe;
import logisticspipes.request.CraftingBatchPlan;
import logisticspipes.request.ItemCraftingTemplate;
import logisticspipes.request.RequestTree;
import logisticspipes.request.resources.ItemResource;
import logisticspipes.routing.order.IOrderInfoProvider.ResourceType;
import logisticspipes.routing.order.LogisticsItemOrder;
import logisticspipes.utils.item.ItemIdentifier;
import logisticspipes.utils.item.ItemIdentifierStack;

@GameTestHolder(LPConstants.LP_MOD_ID)
@PrefixGameTestTemplate(false)
public class CraftingBatchGameTests {
	private static final BlockPos TABLE = new BlockPos(2, 2, 2);
	private static final BlockPos FIRST = new BlockPos(0, 3, 0);
	private static final BlockPos SECOND = new BlockPos(4, 3, 0);
	private record Fixture(CoreRoutedPipe target, PipeItemsProviderLogistics first, PipeItemsProviderLogistics second,
			BarrelBlockEntity firstStock, BarrelBlockEntity secondStock, Container inventory) {}

	private static ItemIdentifierStack stack(Item item, int count) {
		return new ItemIdentifierStack(ItemIdentifier.get(new ItemStack(item)), count);
	}
	private static CoreRoutedPipe pipe(GameTestHelper h, BlockPos pos, Item item) {
		var created = LogisticsBlockGenericPipe.createPipe(item);
		h.assertTrue(LogisticsBlockGenericPipe.placePipe(created, h.getLevel(), h.absolutePos(pos), LPBlocks.pipe.get()), "place pipe");
		return (CoreRoutedPipe) ((LogisticsTileGenericPipe) h.getBlockEntity(pos)).pipe;
	}
	private static Fixture fixture(GameTestHelper h, Block block, Item targetItem) {
		h.setBlock(TABLE, block);
		var target = pipe(h, TABLE.above(), targetItem);
		var first = (PipeItemsProviderLogistics) pipe(h, FIRST, LPItems.pipeProvider.get());
		var second = (PipeItemsProviderLogistics) pipe(h, SECOND, LPItems.pipeProvider.get());
		first.setEnabled(false); second.setEnabled(false);
		h.setBlock(FIRST.below(), Blocks.BARREL); h.setBlock(SECOND.below(), Blocks.BARREL);
		var a = (BarrelBlockEntity) h.getBlockEntity(FIRST.below());
		var b = (BarrelBlockEntity) h.getBlockEntity(SECOND.below());
		for (var stock : List.of(a, b)) {
			stock.setItem(0, new ItemStack(Items.GOLD_INGOT, 64)); stock.setItem(1, new ItemStack(Items.GOLD_INGOT, 64));
			stock.setItem(2, new ItemStack(Items.IRON_INGOT, 64)); stock.setItem(3, new ItemStack(Items.REDSTONE, 64));
		}
		return new Fixture(target, first, second, a, b, (Container) h.getBlockEntity(TABLE));
	}
	private static LogisticsCraftingTableTileEntity table(Fixture f) { return (LogisticsCraftingTableTileEntity) f.inventory(); }
	private static void tabletMatrix(Fixture f) {
		var matrix = table(f).matrix;
		for (int slot : new int[]{0, 2, 6, 8}) matrix.setItem(slot, new ItemStack(Items.REDSTONE));
		for (int slot : new int[]{1, 4, 7}) matrix.setItem(slot, new ItemStack(Items.GOLD_INGOT));
		for (int slot : new int[]{3, 5}) matrix.setItem(slot, new ItemStack(Items.IRON_INGOT));
	}
	private static CraftingBatchPlan plan(CoreRoutedPipe target, ItemIdentifierStack... inputs) {
		var template = new ItemCraftingTemplate(stack(Items.DIAMOND, 1), target instanceof ICraftItems crafter ? crafter : null, 0);
		for (var input : inputs) template.addRequirement(new ItemResource(input, (IRequestItems) target), null);
		return CraftingBatchPlan.create(template, inputs.length == 1 ? 128 : 8);
	}
	private static CraftingBatchPlan tabletPlan(CoreRoutedPipe target) {
		return plan(target, stack(Items.REDSTONE, 4), stack(Items.GOLD_INGOT, 3), stack(Items.IRON_INGOT, 2));
	}
	private static int limit(CoreRoutedPipe target, CraftingBatchPlan plan, Item item) {
		return LogisticsManager.getActiveDeliveryLimit(new ItemStack(item), target.getRouter(), null, plan);
	}
	private static LogisticsItemOrder order(PipeItemsProviderLogistics source, CoreRoutedPipe target, Item item, int count, CraftingBatchPlan plan) {
		var order = source.getItemOrderManager().addOrder(stack(item, count), (IRequestItems) target, ResourceType.PROVIDER, null);
		order.setCraftingBatchPlan(plan);
		return order;
	}
	private static int send(PipeItemsProviderLogistics source, LogisticsItemOrder order) {
		var manager = source.getItemOrderManager();
		for (int i = 0; manager.peekAtTopRequest(ResourceType.PROVIDER) != order && i < manager.size(); i++) manager.deferSend();
		boolean previous = Configs.LOGISTICS_POWER_USAGE_DISABLED;
		try {
			Configs.LOGISTICS_POWER_USAGE_DISABLED = true;
			return source.getLogisticsModule().sendStack(order.getResource().stack, 64, order.getRouterId(), order.getInformation());
		} finally { Configs.LOGISTICS_POWER_USAGE_DISABLED = previous; }
	}


	@GameTest(template = "empty", timeoutTicks = 80)
	public static void smallIndependentRequestsFillFactoryTogether(GameTestHelper h) {
		checkSmallIndependentRequests(h, "ultimate_smelting_factory", Items.RAW_IRON);
	}

	@GameTest(template = "empty", timeoutTicks = 80)
	public static void smallIndependentRequestsFillInfusingFactoryTogether(GameTestHelper h) {
		checkSmallIndependentRequests(h, "ultimate_infusing_factory", Items.IRON_INGOT);
	}

	@GameTest(template = "empty", timeoutTicks = 80)
	public static void smallIndependentRequestsFillInfuserTogether(GameTestHelper h) {
		checkSmallIndependentRequests(h, "metallurgic_infuser", Items.IRON_INGOT);
	}

	private static void checkSmallIndependentRequests(GameTestHelper h, String machineName, Item ingredient) {
		var machine = net.minecraftforge.registries.ForgeRegistries.BLOCKS.getValue(
				new net.minecraft.resources.ResourceLocation("mekanism", machineName));
		h.assertTrue(machine != null && machine != Blocks.AIR, "Mekanism factory required");
		h.setBlock(TABLE, machine);
		var target = pipe(h, TABLE.above(), LPItems.pipeCrafting.get());
		var source = (PipeItemsProviderLogistics) pipe(h, FIRST, LPItems.pipeProvider.get());
		source.setEnabled(false);
		h.setBlock(FIRST.below(), Blocks.BARREL);
		var stock = (Container) h.getBlockEntity(FIRST.below());
		for (int slot = 0; slot < stock.getContainerSize(); slot++) stock.setItem(slot, new ItemStack(ingredient, 64));
		h.runAfterDelay(10, () -> {
			var input = h.getBlockEntity(TABLE).getCapability(net.minecraftforge.common.capabilities.ForgeCapabilities.ITEM_HANDLER, net.minecraft.core.Direction.UP).orElseThrow(() -> new IllegalStateException("missing item handler"));
			int capacity = 0;
			for (int slot = 0; slot < input.getSlots(); slot++) capacity += 64 - input.insertItem(slot, new ItemStack(ingredient, 64), true).getCount();
			h.assertTrue(capacity >= (machineName.endsWith("factory") ? 9 * 64 : 64), "ultimate factory input slots missing");
			for (int n = 0; n < capacity; n++) {
				var template = new ItemCraftingTemplate(stack(Items.IRON_INGOT, 1), (ICraftItems) target, 0);
				template.addRequirement(new ItemResource(stack(ingredient, 1), (IRequestItems) target), null);
				var plan = CraftingBatchPlan.create(template, 1);
				var pending = order(source, target, ingredient, 1, plan);
				h.assertTrue(send(source, pending) == 1 && pending.getAmount() == 0,
						"independent one-item order serialized behind unrelated stock at " + n);
			}
			h.assertTrue(target.countOnRoute(ItemIdentifier.get(new ItemStack(ingredient))) == capacity,
					"small orders were lost or reservations were duplicated");
			var extra = order(source, target, ingredient, 1, plan(target, stack(ingredient, 1)));
			h.assertTrue(send(source, extra) == 0 && extra.getAmount() == 1, "full factory overbooked");
			int remaining = 0;
			for (int slot = 0; slot < stock.getContainerSize(); slot++) remaining += stock.getItem(slot).getCount();
			h.assertTrue(remaining == stock.getContainerSize() * 64 - capacity, "source extraction exceeded requested quantities");
			h.succeed();
		});
	}

	@GameTest(template = "empty", timeoutTicks = 100)
	public static void independentMultiInputRequestsFillCraftingStorage(GameTestHelper h) {
		var f = fixture(h, LPRegistries.CRAFTER.get(), LPItems.pipeCrafting.get()); tabletMatrix(f);
		for (int slot = 0; slot < 9; slot++) f.firstStock().setItem(slot, new ItemStack(Items.REDSTONE, 64));
		for (int slot = 0; slot < 6; slot++) f.secondStock().setItem(slot, new ItemStack(Items.GOLD_INGOT, 64));
		for (int slot = 6; slot < 10; slot++) f.secondStock().setItem(slot, new ItemStack(Items.IRON_INGOT, 64));
		h.runAfterDelay(10, () -> {
			for (int n = 0; n < 128; n++) {
				var template = new ItemCraftingTemplate(stack(Items.DIAMOND, 1), (ICraftItems) f.target(), 0);
				for (var input : List.of(stack(Items.REDSTONE, 4), stack(Items.GOLD_INGOT, 3), stack(Items.IRON_INGOT, 2)))
					template.addRequirement(new ItemResource(input, (IRequestItems) f.target()), null);
				var plan = CraftingBatchPlan.create(template, 1);
				for (var input : List.of(stack(Items.REDSTONE, 4), stack(Items.GOLD_INGOT, 3), stack(Items.IRON_INGOT, 2))) {
					var source = input.getItem().equals(stack(Items.REDSTONE, 1).getItem()) ? f.first() : f.second();
					var pending = order(source, f.target(), input.getItem().makeNormalStack(1).getItem(), input.getStackSize(), plan);
					h.assertTrue(send(source, pending) == input.getStackSize() && pending.getAmount() == 0,
							"small multi-input request stalled at set " + n);
				}
			}
			var plan = tabletPlan(f.target());
			for (var item : List.of(Items.REDSTONE, Items.GOLD_INGOT, Items.IRON_INGOT))
				h.assertTrue(limit(f.target(), plan, item) == 0, "full crafting storage overbooked");
			h.succeed();
		});
	}

	@GameTest(template = "empty", timeoutTicks = 80)
	public static void providersShareRecipeRatiosAndInFlightReservations(GameTestHelper h) {
		var f = fixture(h, LPRegistries.CRAFTER.get(), LPItems.pipeCrafting.get()); tabletMatrix(f);
		h.runAfterDelay(10, () -> {
			var a = tabletPlan(f.target()); var b = tabletPlan(f.target());
			f.firstStock().setItem(4, new ItemStack(Items.GOLD_INGOT, 64));
			f.secondStock().setItem(4, new ItemStack(Items.GOLD_INGOT, 64));
			var goldA = order(f.first(), f.target(), Items.GOLD_INGOT, 192, a);
			var goldB = order(f.second(), f.target(), Items.GOLD_INGOT, 192, b);
			for (int n = 0; n < 3; n++) h.assertTrue(send(f.first(), goldA) == 64 && send(f.second(), goldB) == 64, "capacity-sized gold window lost");
			h.assertTrue(limit(f.target(), b, Items.GOLD_INGOT) == 0, "gold crowded out other recipe inputs");
			var iron = order(f.second(), f.target(), Items.IRON_INGOT, 64, b);
			var redstone = order(f.first(), f.target(), Items.REDSTONE, 64, a);
			h.assertTrue(send(f.second(), iron) == 64 && send(f.first(), redstone) == 64, "future ingredient slots not reserved");
			h.assertTrue(f.target().countOnRoute(stack(Items.GOLD_INGOT, 1).getItem()) == 384, "shared gold reservation changed");

			h.succeed();
		});
	}

	@GameTest(template = "empty", timeoutTicks = 80)
	public static void consumptionReopensOnlyTheRecipeDeficit(GameTestHelper h) {
		var f = fixture(h, LPRegistries.CRAFTER.get(), LPItems.pipeCrafting.get()); tabletMatrix(f);
		for (int slot : new int[]{0, 2, 6, 8, 9, 10, 11, 12}) f.inventory().setItem(slot, new ItemStack(Items.REDSTONE, 64));
		for (int slot : new int[]{1, 4, 7, 13, 14, 15}) f.inventory().setItem(slot, new ItemStack(Items.GOLD_INGOT, 64));
		for (int slot : new int[]{3, 5, 16, 17}) f.inventory().setItem(slot, new ItemStack(Items.IRON_INGOT, 64));
		h.runAfterDelay(10, () -> {
			var plan = tabletPlan(f.target());
			h.assertTrue(limit(f.target(), plan, Items.GOLD_INGOT) == 0, "already supplied gold is sent again");
			f.inventory().removeItem(1, 3);
			h.assertTrue(limit(f.target(), plan, Items.GOLD_INGOT) == 3, "fresh internal consumption is not visible");
			h.assertTrue(limit(f.target(), tabletPlan(f.target()), Items.GOLD_INGOT) == 3, "a separate request multiplies the stock window");
			h.succeed();
		});
	}

	@GameTest(template = "empty", timeoutTicks = 80)
	public static void firstIngredientWaitsUntilACompleteSetCanFit(GameTestHelper h) {
		var f = fixture(h, Blocks.FURNACE, LPItems.pipeCrafting.get());
		h.runAfterDelay(10, () -> {
			var plan = plan(f.target(), stack(Items.IRON_INGOT, 1), stack(Items.GOLD_INGOT, 1));
			var gold = order(f.first(), f.target(), Items.GOLD_INGOT, 64, plan);
			h.assertTrue(limit(f.target(), plan, Items.IRON_INGOT) == 0 && send(f.first(), gold) == 0,
					"two incompatible ingredients claimed the furnace's single shared input slot");
			h.assertTrue(f.inventory().isEmpty() && gold.getAmount() == 64, "failed planning mutated inventory/order");
			h.succeed();
		});
	}

	@GameTest(template = "empty", timeoutTicks = 80)
	public static void twoNonStackableInputsReserveBothSlots(GameTestHelper h) {
		var f = fixture(h, LPRegistries.CRAFTER.get(), LPItems.pipeCrafting.get());
		table(f).matrix.setItem(0, new ItemStack(Items.REDSTONE));
		table(f).matrix.setItem(1, new ItemStack(Items.SHIELD)); table(f).matrix.setItem(2, new ItemStack(Items.SHIELD));
		for (int i = 3; i < 18; i++) f.inventory().setItem(i, new ItemStack(Items.GOLD_INGOT, 64));
		f.firstStock().setItem(0, new ItemStack(Items.SHIELD)); f.secondStock().setItem(0, new ItemStack(Items.SHIELD));
		h.runAfterDelay(10, () -> {
			var plan = plan(f.target(), stack(Items.REDSTONE, 1), stack(Items.SHIELD, 1), stack(Items.SHIELD, 1));
			h.assertTrue(limit(f.target(), plan, Items.REDSTONE) == 1, "window did not shrink to one complete set");
			var a = order(f.first(), f.target(), Items.SHIELD, 2, plan); var b = order(f.second(), f.target(), Items.SHIELD, 2, plan);
			h.assertTrue(send(f.first(), a) == 1 && send(f.second(), b) == 1, "second non-stackable input was not reserved");
			h.assertTrue(limit(f.target(), plan, Items.SHIELD) == 0, "a third shield reused reserved empty space");
			var redstone = order(f.first(), f.target(), Items.REDSTONE, 4, plan);
			h.assertTrue(send(f.first(), redstone) == 1, "the final ingredient cannot complete the set");
			h.succeed();
		});
	}

	@GameTest(template = "empty", timeoutTicks = 80)
	public static void differentPipesShareThePhysicalInventoryBudget(GameTestHelper h) {
		var f = fixture(h, LPRegistries.CRAFTER.get(), LPItems.pipeCrafting.get()); tabletMatrix(f);
		var side = pipe(h, TABLE.east(), LPItems.pipeCrafting.get());
		h.runAfterDelay(10, () -> {
			var a = tabletPlan(f.target()); var b = tabletPlan(side);
			for (int slot = 4; slot < 8; slot++) f.firstStock().setItem(slot, new ItemStack(Items.GOLD_INGOT, 64));
			var gold = order(f.first(), f.target(), Items.GOLD_INGOT, 384, a);
			for (int n = 0; n < 6; n++) h.assertTrue(send(f.first(), gold) == 64, "initial physical recipe budget");
			h.assertTrue(limit(side, b, Items.GOLD_INGOT) == 0, "another LP insertion surface double-reserved the same block");
			h.succeed();
		});
	}

	@GameTest(template = "empty", timeoutTicks = 80)
	public static void oldSurplusStillAllowsMissingIngredients(GameTestHelper h) {
		var f = fixture(h, LPRegistries.CRAFTER.get(), LPItems.pipeCrafting.get()); tabletMatrix(f);
		for (int i : new int[]{0, 2, 6, 8}) f.inventory().setItem(i, new ItemStack(Items.REDSTONE, 64));
		for (int i : new int[]{1, 4, 7, 9, 10, 11, 12, 13, 14, 15, 16, 17}) f.inventory().setItem(i, new ItemStack(Items.GOLD_INGOT, 64));
		h.runAfterDelay(10, () -> {
			var plan = tabletPlan(f.target());
			h.assertTrue(limit(f.target(), plan, Items.IRON_INGOT) == 64, "legacy surplus blocks the missing alloy-type ingredient");
			h.assertTrue(limit(f.target(), plan, Items.GOLD_INGOT) == 0 && limit(f.target(), plan, Items.REDSTONE) == 0, "surplus was replenished");
			h.succeed();
		});
	}

	@GameTest(template = "empty", timeoutTicks = 80)
	public static void outputSlotsDoNotSatisfyTheInputQuota(GameTestHelper h) {
		var f = fixture(h, Blocks.FURNACE, LPItems.pipeCrafting.get());
		f.inventory().setItem(2, new ItemStack(Items.IRON_INGOT, 64));
		h.runAfterDelay(10, () -> {
			var plan = plan(f.target(), stack(Items.IRON_INGOT, 1));
			h.assertTrue(limit(f.target(), plan, Items.IRON_INGOT) == 64, "machine outputs counted as consumable inputs");
			h.succeed();
		});
	}

	@GameTest(template = "empty", timeoutTicks = 80)
	public static void satelliteReceivesTheSameRecipeBudget(GameTestHelper h) {
		var f = fixture(h, LPRegistries.CRAFTER.get(), LPItems.pipeSatellite.get()); tabletMatrix(f);
		h.runAfterDelay(10, () -> {
			var plan = tabletPlan(f.target());
			var gold = order(f.first(), f.target(), Items.GOLD_INGOT, 128, plan);
			var iron = order(f.second(), f.target(), Items.IRON_INGOT, 64, plan);
			h.assertTrue(send(f.first(), gold) == 64 && send(f.second(), iron) == 64, "satellite lost the source recipe or shared reservation");
			h.succeed();
		});
	}

	@GameTest(template = "empty", timeoutTicks = 80)
	public static void craftingSenderAlsoRespectsTheBatchWindow(GameTestHelper h) {
		var f = fixture(h, LPRegistries.CRAFTER.get(), LPItems.pipeCrafting.get()); tabletMatrix(f);
		ModuleCrafter module = new ModuleCrafter() {
			@Override protected int itemsToExtract() { return 64; }
			@Override protected int stacksToExtract() { return 4; }
		};
		module.registerHandler(f.first(), f.first()); module.registerPosition(LogisticsModule.ModulePositionType.IN_PIPE, 0);
		module.dummyInventory.setItem(9, new ItemStack(Items.GOLD_INGOT));
		h.runAfterDelay(10, () -> {
			var order = f.first().getItemOrderManager().addOrder(stack(Items.GOLD_INGOT, 128), (IRequestItems) f.target(), ResourceType.CRAFTING, null);
			order.setCraftingBatchPlan(tabletPlan(f.target()));
			h.startSequence().thenWaitUntil(() -> h.assertTrue(f.first().isNthTick(6), "extraction tick"))
					.thenExecute(() -> {
						boolean previous = Configs.LOGISTICS_POWER_USAGE_DISABLED;
						try { Configs.LOGISTICS_POWER_USAGE_DISABLED = true; module.enabledUpdateEntity(); }
						finally { Configs.LOGISTICS_POWER_USAGE_DISABLED = previous; }
						h.assertTrue(order.getAmount() == 64, "crafting sender did not fill available capacity");
						h.assertTrue(f.target().countOnRoute(stack(Items.GOLD_INGOT, 1).getItem()) == 64, "crafting queue reservation");
					}).thenSucceed();
		});
	}

	@GameTest(template = "empty", timeoutTicks = 80)
	public static void sharedHopperSlotsShrinkTheWholeRecipeWindow(GameTestHelper h) {
		var f = fixture(h, Blocks.HOPPER, LPItems.pipeCrafting.get());
		f.firstStock().setItem(2, new ItemStack(Items.GOLD_INGOT, 64)); f.firstStock().setItem(3, new ItemStack(Items.GOLD_INGOT, 64));
		h.runAfterDelay(10, () -> {
			var plan = plan(f.target(), stack(Items.GOLD_INGOT, 64), stack(Items.IRON_INGOT, 1), stack(Items.REDSTONE, 1));
			var gold = order(f.first(), f.target(), Items.GOLD_INGOT, 256, plan);
			h.assertTrue(send(f.first(), gold) == 64 && send(f.first(), gold) == 64 && send(f.first(), gold) == 64, "three complete sets should fit");
			h.assertTrue(limit(f.target(), plan, Items.GOLD_INGOT) == 0, "gold claimed slots reserved for other ingredients");
			h.assertTrue(limit(f.target(), plan, Items.IRON_INGOT) == 3 && limit(f.target(), plan, Items.REDSTONE) == 3, "remaining two slots are not protected");
			h.succeed();
		});
	}

	@GameTest(template = "empty", timeoutTicks = 160)
	public static void reliableRetryRetainsTheOriginalRecipePlan(GameTestHelper h) {
		var f = fixture(h, LPRegistries.CRAFTER.get(), LPItems.pipeCrafting.get()); tabletMatrix(f);
		List<CoreRoutedPipe> network = new ArrayList<>(List.of(f.first(), f.second(), f.target()));
		for (var p : List.of(new BlockPos(1, 3, 0), new BlockPos(2, 3, 0), new BlockPos(3, 3, 0), new BlockPos(2, 3, 1))) network.add(pipe(h, p, LPItems.pipeBasic.get()));
		var info = new ModuleCrafter.CraftingChassisInformation(1, 0);
		var template = new ItemCraftingTemplate(stack(Items.DIAMOND, 1), (ICraftItems) f.target(), 0);
		template.addRequirement(new ItemResource(stack(Items.REDSTONE, 4), (IRequestItems) f.target()), null);
		template.addRequirement(new ItemResource(stack(Items.GOLD_INGOT, 3), (IRequestItems) f.target()), info);
		template.addRequirement(new ItemResource(stack(Items.IRON_INGOT, 2), (IRequestItems) f.target()), null);
		var plan = CraftingBatchPlan.create(template, 128);
		h.runAfterDelay(35, () -> {
			for (int pass = 0; pass < 4; pass++) for (var p : network) p.getRouter().update(true, p);
			f.first().setEnabled(true); f.second().setEnabled(true);
			boolean accepted;
			try { accepted = RequestTree.request(stack(Items.GOLD_INGOT, 64), (IRequestItems) f.target(), null, info); }
			finally { f.first().setEnabled(false); f.second().setEnabled(false); }
			h.assertTrue(accepted, "retry-shaped request not accepted");
			int found = 0;
			for (var source : List.of(f.first(), f.second())) for (var order : source.getItemOrderManager()) {
				h.assertTrue(order.getCraftingBatchPlan() == plan, "retry lost the input recipe metadata"); found++;
			}
			h.assertTrue(found > 0 && info.getCraftingBatchPlan() == plan, "retry metadata missing");
			h.succeed();
		});
	}

	/** 64 final products, 128 non-stackable intermediates, two competing redstone depths.
	 * Exercises real planning, source extraction, physical routing, table crafting,
	 * batch reservations and the existing backpressure-priority exception together.
	 */
	@GameTest(template = "empty", timeoutTicks = 2400)
	public static void largeNestedRequestCompletesWithoutIngredientHoarding(GameTestHelper h) {
		var lowPos = new BlockPos(0, 3, 1); var highPos = new BlockPos(2, 3, 1); var sourcePos = new BlockPos(4, 3, 1);
		var low = (PipeItemsCraftingLogistics) pipe(h, lowPos, LPItems.pipeCrafting.get());
		var high = (PipeItemsCraftingLogistics) pipe(h, highPos, LPItems.pipeCrafting.get());
		var source = (PipeItemsProviderLogistics) pipe(h, sourcePos, LPItems.pipeProvider.get());
		var sink = pipe(h, new BlockPos(2, 3, 3), LPItems.pipeRequest.get());
		var network = new ArrayList<CoreRoutedPipe>(List.of(low, high, source, sink));
		for (var pos : List.of(new BlockPos(1, 3, 1), new BlockPos(3, 3, 1), new BlockPos(2, 3, 2))) network.add(pipe(h, pos, LPItems.pipeBasic.get()));
		h.setBlock(lowPos.below(), LPRegistries.CRAFTER.get()); h.setBlock(highPos.below(), LPRegistries.CRAFTER.get());
		h.setBlock(sourcePos.below(), Blocks.BARREL); h.setBlock(new BlockPos(2, 2, 3), Blocks.BARREL);
		h.setBlock(new BlockPos(1, 3, 2), LPBlocks.powerJunction.get()); h.setBlock(new BlockPos(1, 3, 3), LPRegistries.CREATIVE_POWER_SOURCE.get());
		var lowTable = (LogisticsCraftingTableTileEntity) h.getBlockEntity(lowPos.below());
		var highTable = (LogisticsCraftingTableTileEntity) h.getBlockEntity(highPos.below());
		var stock = (BarrelBlockEntity) h.getBlockEntity(sourcePos.below());
		var result = (BarrelBlockEntity) h.getBlockEntity(new BlockPos(2, 2, 3));
		stock.setItem(0, new ItemStack(Items.REDSTONE, 64)); stock.setItem(1, new ItemStack(Items.REDSTONE, 64)); stock.setItem(2, new ItemStack(Items.REDSTONE, 64));
		stock.setItem(3, new ItemStack(Items.GOLD_INGOT, 64)); stock.setItem(4, new ItemStack(Items.GOLD_INGOT, 64));
		lowTable.matrix.setItem(0, new ItemStack(Items.REDSTONE)); lowTable.matrix.setItem(1, new ItemStack(Items.GOLD_INGOT));
		highTable.matrix.setItem(0, new ItemStack(Items.REDSTONE)); highTable.matrix.setItem(1, new ItemStack(Items.SHIELD)); highTable.matrix.setItem(2, new ItemStack(Items.SHIELD));
		low.getDummyInventory().setItem(0, new ItemStack(Items.REDSTONE)); low.getDummyInventory().setItem(1, new ItemStack(Items.GOLD_INGOT)); low.getDummyInventory().setItem(9, new ItemStack(Items.SHIELD));
		high.getDummyInventory().setItem(0, new ItemStack(Items.REDSTONE)); high.getDummyInventory().setItem(1, new ItemStack(Items.SHIELD, 2)); high.getDummyInventory().setItem(9, new ItemStack(Items.EMERALD));
		h.runAfterDelay(35, () -> {
			for (int pass = 0; pass < 4; pass++) for (var p : network) p.getRouter().update(true, p);
			h.assertTrue(RequestTree.request(stack(Items.EMERALD, 64), (IRequestItems) sink, null, null), "large nested request failed planning");
			for (var order : source.getItemOrderManager()) h.assertTrue(order.getCraftingBatchPlan() != null, "request tree did not attach recipe plan");
			h.succeedWhen(() -> {
				int redstone = count(lowTable, Items.REDSTONE) + low.countOnRoute(stack(Items.REDSTONE, 1).getItem());
				int gold = count(lowTable, Items.GOLD_INGOT) + low.countOnRoute(stack(Items.GOLD_INGOT, 1).getItem());
				h.assertTrue(redstone <= 128 && gold <= 128, "large request exceeded its requested producer inputs");
				h.assertTrue(count(highTable, Items.SHIELD) + high.countOnRoute(stack(Items.SHIELD, 1).getItem()) <= 16, "non-stackable inputs overflow the consumer quota");
				h.assertTrue(count(result, Items.EMERALD) == 64, "large nested request has not delivered all 64 outputs");
				h.assertTrue(stock.isEmpty() && low.getItemOrderManager().size() == 0 && high.getItemOrderManager().size() == 0 && source.getItemOrderManager().size() == 0, "orders/ingredients left behind after delivery");
			});
		});
	}

	@GameTest(template = "empty", timeoutTicks = 80)
	public static void realMekanismInfuserUsesBatchReservations(GameTestHelper h) {
		checkMekanismBatch(h, "metallurgic_infuser");
	}

	@GameTest(template = "empty", timeoutTicks = 80)
	public static void realUltimateFactoryUsesBatchReservations(GameTestHelper h) {
		checkMekanismBatch(h, "ultimate_infusing_factory");
	}

	@GameTest(template = "empty", timeoutTicks = 80)
	public static void realAdvancedFactoryUsesPhysicalInputCapacity(GameTestHelper h) {
		checkMekanismBatch(h, "advanced_infusing_factory");
	}

	private static void checkMekanismBatch(GameTestHelper h, String name) {
		if (!net.minecraftforge.fml.ModList.get().isLoaded("mekanism")) {
			throw new IllegalStateException("Mekanism required for batch integration test");
		}
		Block machine = net.minecraftforge.registries.ForgeRegistries.BLOCKS.getValue(new net.minecraft.resources.ResourceLocation("mekanism", name));
		h.assertTrue(machine != null && machine != Blocks.AIR, "Mekanism machine missing");
		h.setBlock(TABLE, machine);
		var target = pipe(h, TABLE.above(), LPItems.pipeCrafting.get());
		var source = (PipeItemsProviderLogistics) pipe(h, FIRST, LPItems.pipeProvider.get());
		source.setEnabled(false); h.setBlock(FIRST.below(), Blocks.BARREL);
		var stock = (BarrelBlockEntity) h.getBlockEntity(FIRST.below()); stock.setItem(0, new ItemStack(Items.IRON_INGOT, 64));
		h.runAfterDelay(10, () -> {
			var plan = plan(target, stack(Items.IRON_INGOT, 1));
			var order = order(source, target, Items.IRON_INGOT, 64, plan);
			int actual = limit(target, plan, Items.IRON_INGOT);
			if (actual != 64) {
				for (var side : new net.minecraft.core.Direction[]{null, net.minecraft.core.Direction.UP}) {
					var handler = h.getBlockEntity(TABLE).getCapability(net.minecraftforge.common.capabilities.ForgeCapabilities.ITEM_HANDLER, side).orElseThrow(() -> new IllegalStateException("item handler missing"));
					for (int slot = 0; slot < handler.getSlots(); slot++) org.apache.logging.log4j.LogManager.getLogger("LPBatchDebug").info(
							"{} side={} slot={} valid={} simulated={} stock={}", name, side, slot, handler.isItemValid(slot, new ItemStack(Items.IRON_INGOT)),
							handler.insertItem(slot, new ItemStack(Items.IRON_INGOT, 64), true).getCount(), handler.getStackInSlot(slot));
				}
			}
			h.assertTrue(actual == 64, "Mekanism handler cannot reserve a full input stack: " + actual + " planner=" + plan.getDeliveryLimit(new ItemStack(Items.IRON_INGOT), target.getLogisticsModule(), null));
			h.assertTrue(send(source, order) == 64 && order.getAmount() == 0, "Mekanism shipment bypasses batch quota");
			h.assertTrue(limit(target, plan, Items.IRON_INGOT) == (name.endsWith("factory") ? 64 : 0) && stock.getItem(0).isEmpty(), "Mekanism queued reservations ignored");
			h.succeed();
		});
	}


	@GameTest(template = "empty", timeoutTicks = 80)
	public static void differentMekanismFacesSharePhysicalReservations(GameTestHelper h) {
		Block machine = net.minecraftforge.registries.ForgeRegistries.BLOCKS.getValue(new net.minecraft.resources.ResourceLocation("mekanism", "ultimate_infusing_factory"));
		h.assertTrue(machine != null && machine != Blocks.AIR, "Mekanism factory missing");
		h.setBlock(TABLE, machine);
		var top = pipe(h, TABLE.above(), LPItems.pipeCrafting.get());
		net.minecraft.core.Direction otherSide = null;
		for (var side : net.minecraft.core.Direction.values()) if (side != net.minecraft.core.Direction.UP) {
			var handler = h.getBlockEntity(TABLE).getCapability(net.minecraftforge.common.capabilities.ForgeCapabilities.ITEM_HANDLER, side).orElse(null);
			if (handler != null) for (int slot = 0; slot < handler.getSlots(); slot++) if (handler.insertItem(slot, new ItemStack(Items.IRON_INGOT), true).isEmpty()) { otherSide = side; break; }
			if (otherSide != null) break;
		}
		h.assertTrue(otherSide != null, "no second Mekanism insertion face");
		var sideTarget = pipe(h, TABLE.relative(otherSide), LPItems.pipeCrafting.get());
		var first = (PipeItemsProviderLogistics) pipe(h, FIRST, LPItems.pipeProvider.get());
		var second = (PipeItemsProviderLogistics) pipe(h, SECOND, LPItems.pipeProvider.get());
		first.setEnabled(false); second.setEnabled(false);
		h.setBlock(FIRST.below(), Blocks.BARREL); h.setBlock(SECOND.below(), Blocks.BARREL);
		((Container) h.getBlockEntity(FIRST.below())).setItem(0, new ItemStack(Items.IRON_INGOT, 64));
		((Container) h.getBlockEntity(SECOND.below())).setItem(0, new ItemStack(Items.IRON_INGOT, 64));
		h.runAfterDelay(10, () -> {
			var a = plan(top, stack(Items.IRON_INGOT, 1)); var b = plan(sideTarget, stack(Items.IRON_INGOT, 1));
			var order = order(first, top, Items.IRON_INGOT, 64, a);
			h.assertTrue(send(first, order) == 64, "first physical input budget");
			h.assertTrue(limit(sideTarget, b, Items.IRON_INGOT) == 64, "remaining requested capacity lost");
			var secondOrder = order(second, sideTarget, Items.IRON_INGOT, 64, b);
			h.assertTrue(send(second, secondOrder) == 64, "second physical reservation failed");
			// Fill all physical slots through alternating faces. A plan's requested
			// sets are not the inventory capacity shared by independent orders.
			var input = h.getBlockEntity(TABLE).getCapability(net.minecraftforge.common.capabilities.ForgeCapabilities.ITEM_HANDLER, net.minecraft.core.Direction.UP).orElseThrow(() -> new IllegalStateException("missing item handler"));
			int capacity = 0;
			for (int slot = 0; slot < input.getSlots(); slot++) capacity += 64 - input.insertItem(slot, new ItemStack(Items.IRON_INGOT, 64), true).getCount();
			for (int sent = 128; sent < capacity; sent += 64) {
				boolean useFirst = (sent / 64) % 2 == 0;
				var sender = useFirst ? first : second;
				var destination = useFirst ? top : sideTarget;
				((Container) h.getBlockEntity(useFirst ? FIRST.below() : SECOND.below())).setItem(0, new ItemStack(Items.IRON_INGOT, 64));
				var next = order(sender, destination, Items.IRON_INGOT, 64, useFirst ? a : b);
				h.assertTrue(send(sender, next) == 64, "physical capacity lost across insertion faces");
			}
			h.assertTrue(limit(top, a, Items.IRON_INGOT) == 0 && limit(sideTarget, b, Items.IRON_INGOT) == 0,
					"different Mekanism faces double-booked the same input slots");
			h.succeed();
		});
	}

	@GameTest(template = "empty", timeoutTicks = 80)
	public static void fuzzyRecipeKeepsItsLegacyCapacityPolicy(GameTestHelper h) {
		var f = fixture(h, LPRegistries.CRAFTER.get(), LPItems.pipeCrafting.get()); tabletMatrix(f);
		h.runAfterDelay(10, () -> {
			var resource = new logisticspipes.request.resources.DictResource(stack(Items.GOLD_INGOT, 3), (IRequestItems) f.target());
			var flags = new java.util.BitSet(); flags.set(0); resource.loadFromBitSet(flags);
			var template = new ItemCraftingTemplate(stack(Items.DIAMOND, 1), (ICraftItems) f.target(), 0);
			template.addRequirement(resource, null);
			var plan = CraftingBatchPlan.create(template, 128);
			h.assertTrue(plan == null, "fuzzy representative incorrectly used as a concrete reservation");
			h.assertTrue(limit(f.target(), plan, Items.GOLD_INGOT) == LogisticsManager.getActiveDeliveryLimit(new ItemStack(Items.GOLD_INGOT), f.target().getRouter(), null), "legacy fuzzy capacity changed");
			h.succeed();
		});
	}


	/** Former worst case: each non-stackable type fits individually, but four
	 * complete sets need twelve slots and only eleven are available. Nine empty
	 * overflow slots are equivalent; enumerating their permutations is wasted work.
	 */
	@GameTest(template = "empty", timeoutTicks = 100)
	public static void symmetricOverflowSlotsChooseSmallerBatchWithoutCombinatorialSearch(GameTestHelper h) {
		var f = fixture(h, LPRegistries.CRAFTER.get(), LPItems.pipeCrafting.get());
		table(f).matrix.setItem(0, new ItemStack(Items.REDSTONE));
		table(f).matrix.setItem(1, new ItemStack(Items.SHIELD));
		table(f).matrix.setItem(2, new ItemStack(Items.MINECART));
		table(f).matrix.setItem(3, new ItemStack(Items.MINECART));
		for (int i = 3; i <= 8; i++) f.inventory().setItem(i, new ItemStack(Items.IRON_INGOT, 64));
		h.runAfterDelay(10, () -> {
			var plan = plan(f.target(), stack(Items.REDSTONE, 1), stack(Items.SHIELD, 1), stack(Items.MINECART, 2));
			long start = System.nanoTime();
			for (int i = 0; i < 100; i++) h.assertTrue(limit(f.target(), plan, Items.REDSTONE) == 3, "safe three-set layout lost while pruning equivalent slots");
			long elapsed = (System.nanoTime() - start) / 1_000_000;
			org.apache.logging.log4j.LogManager.getLogger("LPBatchPerformance").info("100 symmetric overflow plans completed in {} ms", elapsed);
			h.succeed();
		});
	}


	@GameTest(template = "empty", timeoutTicks = 100)
	public static void manyEquivalentOrdersReuseOneBackpressureCalculation(GameTestHelper h) {
		var f = fixture(h, LPRegistries.CRAFTER.get(), LPItems.pipeCrafting.get());
		table(f).matrix.setItem(0, new ItemStack(Items.REDSTONE)); table(f).matrix.setItem(1, new ItemStack(Items.GOLD_INGOT));
		f.inventory().setItem(0, new ItemStack(Items.REDSTONE, 64));
		for (int i = 1; i < 18; i++) f.inventory().setItem(i, new ItemStack(Items.GOLD_INGOT, 64));
		var highPos = new BlockPos(4, 2, 3); h.setBlock(highPos, LPRegistries.CRAFTER.get());
		var high = pipe(h, highPos.above(), LPItems.pipeCrafting.get());
		var highTable = (LogisticsCraftingTableTileEntity) h.getBlockEntity(highPos);
		highTable.matrix.setItem(0, new ItemStack(Items.REDSTONE));
		highTable.matrix.setItem(1, new ItemStack(Items.SHIELD)); highTable.matrix.setItem(2, new ItemStack(Items.SHIELD));
		for (int i = 1; i < 18; i++) highTable.inv.setItem(i, new ItemStack(Items.SHIELD));
		h.runAfterDelay(10, () -> {
			var group = new logisticspipes.routing.order.RequestOrderPriority();
			var candidate = order(f.second(), high, Items.REDSTONE, 64, plan(high, stack(Items.REDSTONE, 1), stack(Items.SHIELD, 2)));
			group.register(candidate, 1, f.second().getRouterId());
			for (int i = 0; i < 64; i++) {
				var deep = order(f.first(), f.target(), Items.REDSTONE, 8, plan(f.target(), stack(Items.REDSTONE, 1), stack(Items.GOLD_INGOT, 1)));
				group.register(deep, 6, f.first().getRouterId());
				var output = f.target().getItemOrderManager().addOrder(stack(Items.SHIELD, 2), (IRequestItems) high, ResourceType.CRAFTING, null);
				output.setCraftingBatchPlan(plan(high, stack(Items.REDSTONE, 1), stack(Items.SHIELD, 2)));
				group.register(output, 5, f.target().getRouterId());
			}
			long start = System.nanoTime();
			for (int i = 0; i < 100; i++) h.assertTrue(candidate.canSend(), "equivalent blocked orders prevent consumer relief");
			org.apache.logging.log4j.LogManager.getLogger("LPBatchPerformance").info("100 priority decisions across 129 orders completed in {} ms", (System.nanoTime() - start) / 1_000_000);
			h.succeed();
		});
	}


	/** The middle branch cannot receive iron until the deepest steel branch
	 * progresses. It must not veto the lower consumer that can drain steel.
	 */
	@GameTest(template = "empty", timeoutTicks = 100)
	public static void readyIntermediateTierPrecedesLowerInputsWhenDeepestIsFull(GameTestHelper h) {
		var f = fixture(h, LPRegistries.CRAFTER.get(), LPItems.pipeCrafting.get());
		table(f).matrix.setItem(0, new ItemStack(Items.IRON_INGOT));
		f.inventory().setItem(0, new ItemStack(Items.IRON_INGOT, 64));
		for (int i = 1; i < 18; i++) f.inventory().setItem(i, new ItemStack(Items.GOLD_INGOT, 64));
		var consumerPos = new BlockPos(4, 2, 3); h.setBlock(consumerPos, LPRegistries.CRAFTER.get());
		var consumer = pipe(h, consumerPos.above(), LPItems.pipeCrafting.get());
		var consumerTable = (LogisticsCraftingTableTileEntity) h.getBlockEntity(consumerPos);
		consumerTable.matrix.setItem(0, new ItemStack(Items.IRON_INGOT)); consumerTable.matrix.setItem(1, new ItemStack(Items.SHIELD));
		for (int i = 1; i < 18; i++) consumerTable.inv.setItem(i, new ItemStack(Items.SHIELD));
		var middlePos = new BlockPos(0, 2, 4); h.setBlock(middlePos, Blocks.FURNACE);
		var middleTarget = pipe(h, middlePos.above(), LPItems.pipeCrafting.get());
		h.runAfterDelay(10, () -> {
			var group = new logisticspipes.routing.order.RequestOrderPriority();
			var deepest = order(f.first(), f.target(), Items.IRON_INGOT, 64, plan(f.target(), stack(Items.IRON_INGOT, 1)));
			var middle = order(f.first(), middleTarget, Items.IRON_INGOT, 64, plan(middleTarget, stack(Items.IRON_INGOT, 1)));
			var consumePlan = plan(consumer, stack(Items.IRON_INGOT, 1), stack(Items.SHIELD, 1));
			var relief = order(f.second(), consumer, Items.IRON_INGOT, 64, consumePlan);
			group.register(deepest, 9, f.first().getRouterId()); group.register(middle, 7, f.first().getRouterId()); group.register(relief, 5, f.second().getRouterId());
			var output = f.target().getItemOrderManager().addOrder(stack(Items.SHIELD, 64), (IRequestItems) consumer, ResourceType.CRAFTING, null);
			output.setCraftingBatchPlan(consumePlan); group.register(output, 8, f.target().getRouterId());
			h.assertTrue(limit(middleTarget, middle.getCraftingBatchPlan(), Items.IRON_INGOT) > 0, "middle branch must have spare physical input room");
			h.assertTrue(middle.canSend(), "full deepest tier blocks a ready intermediate tier");
			h.assertFalse(relief.canSend(), "lower tier bypasses ready intermediate tier");
			((Container) h.getBlockEntity(middlePos)).setItem(0, new ItemStack(Items.IRON_INGOT, 64));
			h.assertTrue(relief.canSend(), "blocked middle tier vetoes consumer that can drain deepest tier");
			for (int i = 8; i < 18; i++) consumerTable.inv.setItem(i, ItemStack.EMPTY);
			h.assertTrue(relief.canSend(), "output room alone must not block missing inputs");
			f.inventory().setItem(0, ItemStack.EMPTY);
			h.assertFalse(relief.canSend(), "deepest input does not regain priority when it has room");
			h.succeed();
		});
	}

	@GameTest(template = "empty", timeoutTicks = 100)
	public static void largeStackableRecipeUsesCapacityBeyondEightSets(GameTestHelper h) {
		var f = fixture(h, LPRegistries.CRAFTER.get(), LPItems.pipeCrafting.get()); tabletMatrix(f);
		h.runAfterDelay(10, () -> {
			var template = new ItemCraftingTemplate(stack(Items.DIAMOND, 1), (ICraftItems) f.target(), 0);
			for (var input : List.of(stack(Items.REDSTONE, 4), stack(Items.GOLD_INGOT, 3), stack(Items.IRON_INGOT, 2)))
				template.addRequirement(new ItemResource(input, (IRequestItems) f.target()), null);
			var plan = CraftingBatchPlan.create(template, 128);
			h.assertTrue(limit(f.target(), plan, Items.GOLD_INGOT) == 64, "large recipe still restricted to eight sets");
			var gold = order(f.first(), f.target(), Items.GOLD_INGOT, 128, plan);
			h.assertTrue(send(f.first(), gold) == 64, "full stack not queued despite complete-set capacity");
			h.assertTrue(limit(f.target(), plan, Items.IRON_INGOT) == 64 && limit(f.target(), plan, Items.REDSTONE) == 64,
					"queued gold crowded out remaining recipe ingredients");
			h.succeed();
		});
	}

	/** tablet -> basic cube -> elite cube <- reinforced alloy. The last
	 * consumer has room, but requires a sibling producer before it can drain.
	 */
	@GameTest(template = "empty", timeoutTicks = 100)
	public static void missingSiblingProducerCanUnblockDownstreamConsumerWithRoom(GameTestHelper h) {
		var f = fixture(h, LPRegistries.CRAFTER.get(), LPItems.pipeCrafting.get());
		table(f).matrix.setItem(0, new ItemStack(Items.IRON_INGOT));
		f.inventory().setItem(0, new ItemStack(Items.IRON_INGOT, 64));
		for (int i = 1; i < 18; i++) f.inventory().setItem(i, new ItemStack(Items.GOLD_INGOT, 64));
		var midPos = new BlockPos(4, 2, 3); h.setBlock(midPos, LPRegistries.CRAFTER.get());
		var mid = pipe(h, midPos.above(), LPItems.pipeCrafting.get());
		var midTable = (LogisticsCraftingTableTileEntity) h.getBlockEntity(midPos);
		midTable.matrix.setItem(0, new ItemStack(Items.SHIELD));
		for (int i = 0; i < 18; i++) midTable.inv.setItem(i, new ItemStack(Items.SHIELD));
		var endPos = new BlockPos(2, 2, 4); h.setBlock(endPos, LPRegistries.CRAFTER.get());
		var end = pipe(h, endPos.above(), LPItems.pipeCrafting.get());
		var endTable = (LogisticsCraftingTableTileEntity) h.getBlockEntity(endPos);
		endTable.matrix.setItem(0, new ItemStack(Items.GOLD_INGOT)); endTable.matrix.setItem(1, new ItemStack(Items.REDSTONE));
		var siblingPos = new BlockPos(4, 2, 4); h.setBlock(siblingPos, Blocks.FURNACE);
		var sibling = pipe(h, siblingPos.above(), LPItems.pipeCrafting.get());
		h.runAfterDelay(10, () -> {
			var group = new logisticspipes.routing.order.RequestOrderPriority();
			var deep = order(f.first(), f.target(), Items.IRON_INGOT, 64, plan(f.target(), stack(Items.IRON_INGOT, 1)));
			var candidate = order(f.second(), sibling, Items.IRON_INGOT, 64, plan(sibling, stack(Items.IRON_INGOT, 1)));
			group.register(deep, 5, f.first().getRouterId()); group.register(candidate, 4, f.second().getRouterId());
			var blocked = f.target().getItemOrderManager().addOrder(stack(Items.SHIELD, 64), (IRequestItems) mid, ResourceType.CRAFTING, null);
			blocked.setCraftingBatchPlan(plan(mid, stack(Items.SHIELD, 1))); group.register(blocked, 4, f.target().getRouterId());
			var endPlan = plan(end, stack(Items.GOLD_INGOT, 1), stack(Items.REDSTONE, 1));
			var midOutput = mid.getItemOrderManager().addOrder(stack(Items.GOLD_INGOT, 8), (IRequestItems) end, ResourceType.CRAFTING, null);
			midOutput.setCraftingBatchPlan(endPlan); group.register(midOutput, 3, mid.getRouterId());
			var siblingOutput = sibling.getItemOrderManager().addOrder(stack(Items.REDSTONE, 8), (IRequestItems) end, ResourceType.CRAFTING, null);
			siblingOutput.setCraftingBatchPlan(endPlan); group.register(siblingOutput, 3, sibling.getRouterId());
			h.assertTrue(limit(end, endPlan, Items.GOLD_INGOT) > 0, "downstream fixture must have room");
			h.assertTrue(candidate.canSend(), "missing sibling producer is blocked by a full shared-material branch");
			end.setEnabled(false); h.assertTrue(candidate.canSend(), "disabled downstream machine blocks an independent input buffer"); end.setEnabled(true);
			for (int i = 0; i < 18; i++) midTable.inv.setItem(i, ItemStack.EMPTY);
			h.assertTrue(candidate.canSend(), "output room incorrectly reserves a full input buffer");
			f.inventory().setItem(0, ItemStack.EMPTY);
			h.assertFalse(candidate.canSend(), "ready deepest input lost priority");
			h.succeed();
		});
	}

	@GameTest(template = "empty", timeoutTicks = 4800)
	public static void convergingBranchesCompleteLargeRequestWithoutPriorityDeadlock(GameTestHelper h) {
		var lowPos = new BlockPos(0, 3, 1); var midPos = new BlockPos(2, 3, 1);
		var siblingPos = new BlockPos(4, 3, 1); var endPos = new BlockPos(2, 3, 3);
		var wrapperPos = new BlockPos(0, 3, 0);
		var wrapper = (PipeItemsCraftingLogistics) pipe(h, wrapperPos, LPItems.pipeCrafting.get());
		var sourcePos = new BlockPos(4, 3, 3); var sinkPos = new BlockPos(0, 3, 3);
		var low = (PipeItemsCraftingLogistics) pipe(h, lowPos, LPItems.pipeCrafting.get());
		var mid = (PipeItemsCraftingLogistics) pipe(h, midPos, LPItems.pipeCrafting.get());
		var sibling = (PipeItemsCraftingLogistics) pipe(h, siblingPos, LPItems.pipeCrafting.get());
		var end = (PipeItemsCraftingLogistics) pipe(h, endPos, LPItems.pipeCrafting.get());
		var source = (PipeItemsProviderLogistics) pipe(h, sourcePos, LPItems.pipeProvider.get());
		var sink = pipe(h, sinkPos, LPItems.pipeRequest.get());
		var network = new ArrayList<CoreRoutedPipe>(List.of(low, mid, sibling, wrapper, end, source, sink));
		for (var pos : List.of(new BlockPos(1, 3, 1), new BlockPos(3, 3, 1), new BlockPos(2, 3, 2), new BlockPos(1, 3, 3), new BlockPos(3, 3, 3))) network.add(pipe(h, pos, LPItems.pipeBasic.get()));
		for (var pos : List.of(lowPos, midPos, siblingPos, wrapperPos, endPos)) h.setBlock(pos.below(), LPRegistries.CRAFTER.get());
		h.setBlock(sourcePos.below(), Blocks.BARREL); h.setBlock(sinkPos.below(), Blocks.BARREL);
		h.setBlock(new BlockPos(1, 3, 2), LPBlocks.powerJunction.get()); h.setBlock(new BlockPos(1, 4, 2), LPRegistries.CREATIVE_POWER_SOURCE.get());
		var lowTable = (LogisticsCraftingTableTileEntity) h.getBlockEntity(lowPos.below());
		var midTable = (LogisticsCraftingTableTileEntity) h.getBlockEntity(midPos.below());
		var siblingTable = (LogisticsCraftingTableTileEntity) h.getBlockEntity(siblingPos.below());
		var endTable = (LogisticsCraftingTableTileEntity) h.getBlockEntity(endPos.below());
		var wrapperTable = (LogisticsCraftingTableTileEntity) h.getBlockEntity(wrapperPos.below());
		var stock = (BarrelBlockEntity) h.getBlockEntity(sourcePos.below());
		var result = (BarrelBlockEntity) h.getBlockEntity(sinkPos.below());
		for (int i = 0; i < 4; i++) stock.setItem(i, new ItemStack(Items.REDSTONE, 64));
		for (int i = 4; i < 7; i++) stock.setItem(i, new ItemStack(Items.GOLD_INGOT, 64));
		stock.setItem(7, new ItemStack(Items.IRON_INGOT, 64));
		lowTable.matrix.setItem(0, new ItemStack(Items.REDSTONE)); lowTable.matrix.setItem(1, new ItemStack(Items.GOLD_INGOT));
		midTable.matrix.setItem(0, new ItemStack(Items.REDSTONE)); midTable.matrix.setItem(1, new ItemStack(Items.SHIELD)); midTable.matrix.setItem(4, new ItemStack(Items.SHIELD));
		siblingTable.matrix.setItem(0, new ItemStack(Items.SHIELD)); siblingTable.matrix.setItem(1, new ItemStack(Items.IRON_INGOT));
		wrapperTable.matrix.setItem(0, new ItemStack(Items.MINECART));
		endTable.matrix.setItem(0, new ItemStack(Items.CHEST_MINECART)); endTable.matrix.setItem(1, new ItemStack(Items.PRISMARINE_CRYSTALS));
		low.getDummyInventory().setItem(0, new ItemStack(Items.REDSTONE)); low.getDummyInventory().setItem(1, new ItemStack(Items.GOLD_INGOT)); low.getDummyInventory().setItem(9, new ItemStack(Items.SHIELD));
		mid.getDummyInventory().setItem(0, new ItemStack(Items.REDSTONE)); mid.getDummyInventory().setItem(1, new ItemStack(Items.SHIELD, 2)); mid.getDummyInventory().setItem(9, new ItemStack(Items.MINECART));
		sibling.getDummyInventory().setItem(0, new ItemStack(Items.SHIELD)); sibling.getDummyInventory().setItem(1, new ItemStack(Items.IRON_INGOT)); sibling.getDummyInventory().setItem(9, new ItemStack(Items.PRISMARINE_CRYSTALS));
		wrapper.getDummyInventory().setItem(0, new ItemStack(Items.MINECART)); wrapper.getDummyInventory().setItem(9, new ItemStack(Items.CHEST_MINECART));
		end.getDummyInventory().setItem(0, new ItemStack(Items.CHEST_MINECART)); end.getDummyInventory().setItem(1, new ItemStack(Items.PRISMARINE_CRYSTALS)); end.getDummyInventory().setItem(9, new ItemStack(Items.DIAMOND));
		h.runAfterDelay(35, () -> {
			for (int pass = 0; pass < 4; pass++) for (var p : network) p.getRouter().update(true, p);
			h.assertTrue(RequestTree.request(stack(Items.DIAMOND, 64), (IRequestItems) sink, null, null), "converging request failed planning");
			h.succeedWhen(() -> {
				h.assertTrue(count(result, Items.DIAMOND) == 64, "converging branches have not delivered all outputs");
				h.assertTrue(stock.isEmpty(), "base materials remain after completed request");
				for (var p : List.of(low, mid, sibling, wrapper, end, source)) h.assertTrue(p.getItemOrderManager().size() == 0, "pending orders remain");
				for (var table : List.of(lowTable, midTable, siblingTable, wrapperTable, endTable)) h.assertTrue(table.inv.isEmpty(), "surplus remains in a crafting table");
			});
		});
	}

	/** Live regression: the cube already has its redstone, but its pending
	 * one-set order still vetoed redstone for the tablet it was waiting for.
	 * The cube output has plenty of room: output backpressure traversal misses it.
	 */
	@GameTest(template = "empty", timeoutTicks = 1200)
	public static void fulfilledDeeperInputCannotBlockItsMissingIntermediate(GameTestHelper h) {
		var lowPos = new BlockPos(0, 3, 1); var highPos = new BlockPos(2, 3, 1); var sourcePos = new BlockPos(4, 3, 1);
		var low = (PipeItemsCraftingLogistics) pipe(h, lowPos, LPItems.pipeCrafting.get());
		var high = (PipeItemsCraftingLogistics) pipe(h, highPos, LPItems.pipeCrafting.get());
		var source = (PipeItemsProviderLogistics) pipe(h, sourcePos, LPItems.pipeProvider.get());
		var sink = pipe(h, new BlockPos(2, 3, 3), LPItems.pipeRequest.get());
		var network = new ArrayList<CoreRoutedPipe>(List.of(low, high, source, sink));
		for (var pos : List.of(new BlockPos(1, 3, 1), new BlockPos(3, 3, 1), new BlockPos(2, 3, 2))) network.add(pipe(h, pos, LPItems.pipeBasic.get()));
		h.setBlock(lowPos.below(), LPRegistries.CRAFTER.get()); h.setBlock(highPos.below(), LPRegistries.CRAFTER.get());
		h.setBlock(sourcePos.below(), Blocks.BARREL); h.setBlock(new BlockPos(2, 2, 3), Blocks.BARREL);
		h.setBlock(new BlockPos(1, 3, 2), LPBlocks.powerJunction.get()); h.setBlock(new BlockPos(1, 3, 3), LPRegistries.CREATIVE_POWER_SOURCE.get());
		var lowTable = (LogisticsCraftingTableTileEntity) h.getBlockEntity(lowPos.below());
		var highTable = (LogisticsCraftingTableTileEntity) h.getBlockEntity(highPos.below());
		var stock = (BarrelBlockEntity) h.getBlockEntity(sourcePos.below());
		var result = (BarrelBlockEntity) h.getBlockEntity(new BlockPos(2, 2, 3));
		stock.setItem(0, new ItemStack(Items.REDSTONE, 3)); stock.setItem(1, new ItemStack(Items.GOLD_INGOT, 2));
		lowTable.matrix.setItem(0, new ItemStack(Items.REDSTONE)); lowTable.matrix.setItem(1, new ItemStack(Items.GOLD_INGOT));
		highTable.matrix.setItem(0, new ItemStack(Items.REDSTONE)); highTable.matrix.setItem(1, new ItemStack(Items.SHIELD)); highTable.inv.setItem(0, new ItemStack(Items.REDSTONE));
		low.getDummyInventory().setItem(0, new ItemStack(Items.REDSTONE)); low.getDummyInventory().setItem(1, new ItemStack(Items.GOLD_INGOT)); low.getDummyInventory().setItem(9, new ItemStack(Items.SHIELD));
		high.getDummyInventory().setItem(0, new ItemStack(Items.REDSTONE)); high.getDummyInventory().setItem(1, new ItemStack(Items.SHIELD)); high.getDummyInventory().setItem(9, new ItemStack(Items.DIAMOND));
		for (var p : network) p.setEnabled(false);
		h.runAfterDelay(35, () -> {
			for (var p : network) p.setEnabled(true);
			for (int pass = 0; pass < 4; pass++) for (var p : network) p.getRouter().update(true, p);
			var lowTemplate = new ItemCraftingTemplate(stack(Items.SHIELD, 1), (ICraftItems) low, 0);
			lowTemplate.addRequirement(new ItemResource(stack(Items.REDSTONE, 1), (IRequestItems) low), null);
			lowTemplate.addRequirement(new ItemResource(stack(Items.GOLD_INGOT, 1), (IRequestItems) low), null);
			var lowPlan = CraftingBatchPlan.create(lowTemplate, 2);
			var highTemplate = new ItemCraftingTemplate(stack(Items.DIAMOND, 1), (ICraftItems) high, 0);
			highTemplate.addRequirement(new ItemResource(stack(Items.REDSTONE, 1), (IRequestItems) high), null);
			highTemplate.addRequirement(new ItemResource(stack(Items.SHIELD, 1), (IRequestItems) high), null);
			var highPlan = CraftingBatchPlan.create(highTemplate, 1);
			var group = new logisticspipes.routing.order.RequestOrderPriority();
			var deep = order(source, high, Items.REDSTONE, 1, highPlan); group.register(deep, 5, source.getRouterId());
			var input = order(source, low, Items.REDSTONE, 2, lowPlan); group.register(input, 4, source.getRouterId());
			var gold = order(source, low, Items.GOLD_INGOT, 2, lowPlan); group.register(gold, 4, source.getRouterId());
			var intermediate = low.getItemOrderManager().addOrder(stack(Items.SHIELD, 2), (IRequestItems) high, ResourceType.CRAFTING, null);
			intermediate.setCraftingBatchPlan(highPlan); group.register(intermediate, 5, low.getRouterId());
			var output = high.getItemOrderManager().addOrder(stack(Items.DIAMOND, 2), (IRequestItems) sink, ResourceType.CRAFTING, null); group.register(output, 0, high.getRouterId());
			h.assertTrue(LogisticsManager.getActiveDeliveryLimit(new ItemStack(Items.REDSTONE), high.getRouter(), null, highPlan, true) == 0 && limit(high, highPlan, Items.SHIELD) > 0, "cube needs an intermediate, not more redstone");
			h.assertTrue(input.canSend(), "fulfilled deeper input blocks its own missing intermediate");
			h.succeedWhen(() -> {
				h.assertTrue(count(result, Items.DIAMOND) == 2, "redstone/tablet/cube cycle did not complete");
				h.assertTrue(stock.isEmpty() && lowTable.inv.isEmpty() && highTable.inv.isEmpty(), "materials duplicated or left over");
				for (var p : List.of(low, high, source)) h.assertTrue(p.getItemOrderManager().size() == 0, "unfinished orders remain");
			});
		});
	}

	private static int count(Container inventory, Item item) {
		int total = 0;
		for (int i = 0; i < inventory.getContainerSize(); i++) if (inventory.getItem(i).is(item)) total += inventory.getItem(i).getCount();
		return total;
	}
}
