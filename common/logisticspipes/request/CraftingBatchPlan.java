package logisticspipes.request;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import net.minecraft.core.Direction;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;

import logisticspipes.interfaces.ISlotUpgradeManager;
import logisticspipes.interfaces.routing.IAdditionalTargetInformation;
import logisticspipes.modules.LogisticsModule;
import logisticspipes.modules.ModuleCrafter;
import logisticspipes.modules.ModuleSatellite;
import logisticspipes.pipes.PipeLogisticsChassis;
import logisticspipes.pipes.basic.CoreRoutedPipe;
import logisticspipes.request.resources.DictResource;
import logisticspipes.request.resources.IResource;
import logisticspipes.request.resources.ItemResource;
import logisticspipes.routing.IRouter;
import logisticspipes.utils.item.ItemIdentifier;
import network.rs485.logisticspipes.connection.Adjacent;
import network.rs485.logisticspipes.connection.LPNeighborTileEntityKt;

/** A rolling recipe-sized input window. No items are extracted by this planner.
 * All quantities are re-read on the server thread, including other senders and
 * other known LP insertion surfaces on the same physical inventory.
 */
public final class CraftingBatchPlan {
	// Recipe windows grow to the requested amount when complete sets fit.
	// Single-input recipes use physical capacity and the requested amount.
	private static final Map<LogisticsModule, Boolean> ENDPOINTS = new WeakHashMap<>();
	private record View(BlockEntity owner, Direction side, IItemHandler handler) {}
	private record AccessKey(CoreRoutedPipe pipe, int moduleSlot) {}

	public record InputAccess(CoreRoutedPipe pipe, int moduleSlot, List<View> views) {
		public static InputAccess capture(CoreRoutedPipe pipe, int moduleSlot, Adjacent adjacent, ISlotUpgradeManager upgrades) {
			List<View> views = new ArrayList<>();
			for (var neighbor : adjacent.inventories()) {
				var insertion = LPNeighborTileEntityKt.sneakyInsertion(neighbor).from(upgrades);
				BlockEntity owner = insertion.getTileEntity();
				if (owner.isRemoved()) continue;
				IItemHandler handler = owner.getCapability(ForgeCapabilities.ITEM_HANDLER, insertion.getOurDirection()).orElse(null);
				if (handler != null) views.add(new View(owner, insertion.getOurDirection(), handler));
			}
			return new InputAccess(pipe, moduleSlot, views);
		}
	}

	private static final class Ingredient {
		final IResource resource;
		final LogisticsModule module;
		int units;
		Ingredient(IResource resource, LogisticsModule module) {
			this.resource = resource.clone(1);
			this.module = module;
			units = resource.getRequestedAmount();
		}
	}

	private final List<Ingredient> ingredients;
	private final int batchLimit;

	private CraftingBatchPlan(List<Ingredient> ingredients, int requestedSets) {
		this.ingredients = ingredients;
		batchLimit = Math.max(1, requestedSets);
	}

	@Override
	public boolean equals(Object other) {
		if (this == other) return true;
		if (!(other instanceof CraftingBatchPlan plan) || batchLimit != plan.batchLimit || ingredients.size() != plan.ingredients.size()) return false;
		for (int i = 0; i < ingredients.size(); i++) {
			Ingredient first = ingredients.get(i), second = plan.ingredients.get(i);
			if (first.module != second.module || first.units != second.units || !first.resource.getAsItem().equals(second.resource.getAsItem())) return false;
		}
		return true;
	}

	@Override
	public int hashCode() {
		int hash = batchLimit;
		for (Ingredient ingredient : ingredients) hash = 31 * hash + System.identityHashCode(ingredient.module)
				+ 31 * ingredient.units + ingredient.resource.getAsItem().hashCode();
		return hash;
	}

	public static CraftingBatchPlan create(ICraftingTemplate template, int requestedSets) {
		List<Ingredient> ingredients = new ArrayList<>();
		for (var component : template.getComponents(1)) {
			IResource resource = component.getValue1();
			if (!(resource instanceof ItemResource || resource instanceof DictResource) || resource.getRequestedAmount() <= 0) continue;
			// Fuzzy templates can promise concrete alternatives with different slot
			// restrictions. Preserve their legacy transport policy rather than
			// reserving space using an unpromised canonical representative.
			if (resource instanceof DictResource dict && !dict.getBitSet().isEmpty()) return null;
			LogisticsModule module = resolve(resource.getRouter(), component.getValue2());
			if (!(module instanceof ModuleCrafter || module instanceof ModuleSatellite)) return null;
			Ingredient same = ingredients.stream().filter(i -> i.module == module
					&& i.resource.matches(resource, IResource.MatchSettings.NORMAL)
					&& resource.matches(i.resource, IResource.MatchSettings.NORMAL)).findFirst().orElse(null);
			if (same == null) ingredients.add(new Ingredient(resource, module));
			else same.units = Math.addExact(same.units, resource.getRequestedAmount());
			ENDPOINTS.put(module, Boolean.TRUE);
		}
		if (ingredients.isEmpty()) return null;
		CraftingBatchPlan plan = new CraftingBatchPlan(ingredients, requestedSets);
		// Reliable-transport retries preserve this same additional target info.
		for (var component : template.getComponents(1)) {
			if (component.getValue2() instanceof ModuleCrafter.CraftingChassisInformation target) target.setCraftingBatchPlan(plan);
		}
		return plan;
	}

	private static LogisticsModule resolve(IRouter router, IAdditionalTargetInformation info) {
		if (router.getPipe() instanceof PipeLogisticsChassis chassis
				&& info instanceof PipeLogisticsChassis.ChassiTargetInformation target) return chassis.getSubModule(target.getModuleSlot());
		return router.getLogisticsModule();
	}

	/** -1 means a special inventory has no Forge item-handler view; keep its legacy policy. */
	public int getDeliveryLimit(ItemStack stack, LogisticsModule destination, IAdditionalTargetInformation info) {
		return getDeliveryLimit(stack, destination, info, false);
	}

	public int getDeliveryLimit(ItemStack stack, LogisticsModule destination, IAdditionalTargetInformation info, boolean forPriority) {
		ItemIdentifier item = ItemIdentifier.get(stack);
		int candidate = -1;
		for (int i = 0; i < ingredients.size(); i++) {
			Ingredient ingredient = ingredients.get(i);
			if (ingredient.module == destination && ingredient.resource.matches(item, IResource.MatchSettings.NORMAL)) {
				candidate = i;
				break;
			}
		}
		if (candidate < 0) return -1;
		Map<LogisticsModule, InputAccess> accesses = new IdentityHashMap<>();
		for (Ingredient ingredient : ingredients) {
			InputAccess access = ingredient.module.getCraftingInputAccess();
			if (access == null || access.views().isEmpty()) return -1;
			if (!access.pipe().isEnabled()) return 0;
			accesses.put(ingredient.module, access);
		}
		Set<BlockEntity> physicalOwners = Collections.newSetFromMap(new IdentityHashMap<>());
		for (InputAccess access : accesses.values()) physicalOwners.addAll(owners(access));
		Map<AccessKey, InputAccess> shared = new java.util.LinkedHashMap<>();
		for (InputAccess access : accesses.values()) shared.put(new AccessKey(access.pipe(), access.moduleSlot()), access);
		for (LogisticsModule endpoint : new ArrayList<>(ENDPOINTS.keySet())) {
			InputAccess access = accesses.get(endpoint);
			if (access == null) access = endpoint.getCraftingInputAccess();
			if (access != null && !Collections.disjoint(owners(access), physicalOwners)) {
				shared.putIfAbsent(new AccessKey(access.pipe(), access.moduleSlot()), access);
			}
		}
		Snapshot base = Snapshot.capture(shared.values(), physicalOwners);
		if (base == null) return -1;
		// Queued items register in _inTransitToMe before the next sender runs.
		// Import reservations from every known endpoint touching these blocks.
		for (InputAccess access : shared.values()) {
			Set<BlockEntity> owners = owners(access);
			if (Collections.disjoint(owners, base.owners)) continue;
			for (var reservation : access.pipe().getCraftingInputReservations(access.moduleSlot()).entrySet()) {
				if (!base.insert(reservation.getKey().makeNormalStack(reservation.getValue()), owners, access)) return 0;
			}
		}
		// A supplied request may accept other independent work, but must not
		// veto producers of its missing intermediates in the same request tree.
		if (forPriority && missing(base, accesses, batchLimit)[candidate] == 0) return 0;
		// One ingredient cannot crowd out another recipe input. Fill its real
		// accessible space, including shared in-flight reservations, rather than
		// imposing a tiny batch window on parallel factories.
		if (ingredients.size() == 1) {
			// Remaining source orders already cap the shipment. Stock belonging to
			// other small requests must reserve space, not satisfy this request too.
			int low = 0, high = stack.getMaxStackSize();
			while (low < high) {
				int amount = low + (high - low + 1) / 2;
				if (base.copy().insert(item.makeNormalStack(amount), owners(accesses.get(destination)), accesses.get(destination))) low = amount;
				else high = amount - 1;
			}
			return low;
		}
		// Complete-set fit is monotone in the set count. Binary search avoids
		// scanning a large request one set at a time on every sender tick.
		// Physical storage bounds the rolling window across independent requests.
		// Source orders cap actual extraction; requestedSets is only one tree's
		// demand and must not serialize other trees sharing this inventory.
		long total = 0;
		for (Slot slot : base.slots) total += slot.handler.getSlotLimit(slot.index);
		int low = 0, high = (int) Math.min(Integer.MAX_VALUE, total);
		while (low < high) {
			int batches = low + (int) (((long) high - low + 1) / 2);
			if (fits(base, accesses, candidate, destination, item, stack.getMaxStackSize(), batches)) low = batches;
			else high = batches - 1;
		}
		return low == 0 ? 0 : Math.min(stack.getMaxStackSize(), missing(base, accesses, low)[candidate]);
	}

	private boolean fits(Snapshot base, Map<LogisticsModule, InputAccess> accesses, int candidate,
			LogisticsModule destination, ItemIdentifier item, int stackSize, int batches) {
		Snapshot snapshot = base.copy();
		int[] missing = missing(snapshot, accesses, batches);
		int wanted = Math.min(missing[candidate], stackSize);
		if (wanted > 0 && !snapshot.insert(item.makeNormalStack(wanted), owners(accesses.get(destination)), accesses.get(destination))) return false;
		missing[candidate] -= wanted;
		List<Demand> demands = new ArrayList<>();
		for (int i = 0; i < ingredients.size(); i++) if (missing[i] > 0) {
			Ingredient ingredient = ingredients.get(i);
			demands.add(new Demand(ingredient.resource.getAsItem().makeNormalStack(1), missing[i], accesses.get(ingredient.module)));
		}
		return snapshot.pack(demands);
	}

	private int[] missing(Snapshot snapshot, Map<LogisticsModule, InputAccess> accesses, int batches) {
		int[] unclaimed = snapshot.contents.stream().mapToInt(ItemStack::getCount).toArray();
		int[] result = new int[ingredients.size()];
		List<Integer> order = new ArrayList<>();
		for (int i = 0; i < ingredients.size(); i++) order.add(i);
		// Exact inputs first; do not count one stack twice for overlapping fuzzy inputs.
		order.sort(Comparator.comparingInt(i -> ingredients.get(i).resource instanceof ItemResource ? 0 : 1));
		for (int index : order) {
			Ingredient ingredient = ingredients.get(index);
			long needed = (long) batches * ingredient.units;
			InputAccess access = accesses.get(ingredient.module);
			for (int slot = 0; slot < snapshot.slots.size() && needed > 0; slot++) {
				ItemStack content = snapshot.contents.get(slot);
				if (unclaimed[slot] <= 0 || content.isEmpty()
						|| !ingredient.resource.matches(ItemIdentifier.get(content), IResource.MatchSettings.NORMAL)
						|| !snapshot.slots.get(slot).accepts(content, access)) continue;
				int taken = (int) Math.min(needed, unclaimed[slot]);
				unclaimed[slot] -= taken;
				needed -= taken;
			}
			result[index] = (int) Math.min(Integer.MAX_VALUE, needed);
		}
		return result;
	}

	private static Set<BlockEntity> owners(InputAccess access) {
		Set<BlockEntity> owners = Collections.newSetFromMap(new IdentityHashMap<>());
		for (View view : access.views()) owners.add(view.owner());
		return owners;
	}

	private record Demand(ItemStack item, int count, InputAccess access) {}
	private record Binding(Direction side, IItemHandler handler, int index) {}

	/** Map sided handler indices to the physical inventory without treating a
	 * read-only null-side view as an insertion handler (notably Mekanism).
	 */
	private static int[] slotMapping(View view, IItemHandler physical) {
		int count = view.handler().getSlots();
		if (view.owner() instanceof WorldlyContainer container && physical.getSlots() == container.getContainerSize()) {
			int[] slots = container.getSlotsForFace(view.side());
			return slots.length == count ? slots : null;
		}
		try {
			// Mekanism exposes stable IInventorySlot identities for each face.
			var method = view.owner().getClass().getMethod("getInventorySlots", Direction.class);
			List<?> all = (List<?>) method.invoke(view.owner(), new Object[]{null});
			List<?> sided = (List<?>) method.invoke(view.owner(), view.side());
			if (all.size() != physical.getSlots() || sided.size() != count) return null;
			int[] indices = new int[count];
			for (int i = 0; i < count; i++) {
				indices[i] = -1;
				for (int j = 0; j < all.size(); j++) if (all.get(j) == sided.get(i)) { indices[i] = j; break; }
				if (indices[i] < 0) return null;
			}
			return indices;
		} catch (NoSuchMethodException ignored) {
			if (physical.getSlots() != count) return null;
			int[] indices = new int[count];
			for (int i = 0; i < count; i++) indices[i] = i;
			return indices;
		} catch (ReflectiveOperationException e) {
			return null;
		}
	}

	private static final class Slot {
		final BlockEntity owner;
		final IItemHandler handler;
		final int index;
		final ItemStack initial;
		final List<Binding> bindings = new ArrayList<>();
		final Map<ItemIdentifier, Map<InputAccess, Integer>> capacities = new java.util.HashMap<>();
		Slot(BlockEntity owner, IItemHandler handler, int index) {
			this.owner = owner; this.handler = handler; this.index = index;
			initial = handler.getStackInSlot(index).copy();
		}
		boolean accepts(ItemStack item, InputAccess access) {
			if (!handler.isItemValid(index, item)) return false;
			for (Binding binding : bindings) if (allows(binding, access) && binding.handler().isItemValid(binding.index(), item)) return true;
			return false;
		}
		boolean allows(Binding binding, InputAccess access) {
			if (access == null) return true;
			for (View view : access.views()) if (view.owner() == owner && view.side() == binding.side()) return true;
			return false;
		}
		int room(ItemStack item, ItemStack virtual, InputAccess access) {
			if (!virtual.isEmpty() && !ItemStack.isSameItemSameTags(virtual, item)) return 0;
			Map<InputAccess, Integer> byAccess = capacities.computeIfAbsent(ItemIdentifier.get(item), ignored -> new IdentityHashMap<>());
			Integer cached = byAccess.get(access);
			if (cached != null) return Math.max(0, cached - virtual.getCount());
			if (!accepts(item, access)) { byAccess.put(access, 0); return 0; }
			int initialCount = initial.isEmpty() ? 0 : initial.getCount();
			int room = 0;
			for (Binding binding : bindings) if (allows(binding, access) && binding.handler().isItemValid(binding.index(), item)) {
				ItemStack probe = item.copy();
				probe.setCount(Math.min(item.getMaxStackSize(), binding.handler().getSlotLimit(binding.index())));
				int insertable = probe.getCount() - binding.handler().insertItem(binding.index(), probe, true).getCount();
				room = Math.max(room, Math.min(item.getMaxStackSize(), initialCount + insertable));
			}
			byAccess.put(access, room);
			return Math.max(0, room - virtual.getCount());
		}
	}

	private static final class Snapshot {
		final List<Slot> slots;
		final Set<BlockEntity> owners;
		final List<ItemStack> contents;
		int searches;
		Snapshot(List<Slot> slots, Set<BlockEntity> owners, List<ItemStack> contents) {
			this.slots = slots; this.owners = owners; this.contents = contents;
		}
		static Snapshot capture(java.util.Collection<InputAccess> accesses, Set<BlockEntity> physicalOwners) {
			Set<BlockEntity> owners = Collections.newSetFromMap(new IdentityHashMap<>());
			List<Slot> slots = new ArrayList<>();
			Map<BlockEntity, List<Slot>> byOwner = new IdentityHashMap<>();
			for (InputAccess access : accesses) for (View view : access.views()) {
				if (!physicalOwners.contains(view.owner())) continue;
				if (owners.add(view.owner())) {
					IItemHandler handler = view.owner().getCapability(ForgeCapabilities.ITEM_HANDLER, null).orElse(view.handler());
					List<Slot> physical = new ArrayList<>();
					for (int i = 0; i < handler.getSlots(); i++) physical.add(new Slot(view.owner(), handler, i));
					byOwner.put(view.owner(), physical); slots.addAll(physical);
				}
				List<Slot> physical = byOwner.get(view.owner());
				if (physical.isEmpty()) continue;
				int[] mapping = slotMapping(view, physical.get(0).handler);
				if (mapping == null) return null;
				for (int i = 0; i < mapping.length; i++) {
					if (mapping[i] < 0 || mapping[i] >= physical.size()) return null;
					physical.get(mapping[i]).bindings.add(new Binding(view.side(), view.handler(), i));
				}
			}
			return new Snapshot(slots, owners, new ArrayList<>(slots.stream().map(s -> s.initial.copy()).toList()));
		}
		Snapshot copy() {
			return new Snapshot(slots, owners, new ArrayList<>(contents.stream().map(ItemStack::copy).toList()));
		}
		boolean insert(ItemStack item, Set<BlockEntity> allowed, InputAccess access) {
			int remaining = item.getCount();
			for (int i = 0; i < slots.size() && remaining > 0; i++) {
				Slot slot = slots.get(i);
				if (!allowed.contains(slot.owner)) continue;
				int amount = Math.min(remaining, slot.room(item, contents.get(i), access));
				if (amount <= 0) continue;
				add(i, item, amount); remaining -= amount;
			}
			return remaining == 0;
		}
		void add(int slot, ItemStack item, int amount) {
			if (contents.get(slot).isEmpty()) { ItemStack next = item.copy(); next.setCount(amount); contents.set(slot, next); }
			else contents.get(slot).grow(amount);
		}
		boolean pack(List<Demand> demands) {
			Boolean dedicated = packDedicatedTable(demands);
			if (dedicated != null) return dedicated;
			demands.sort(Comparator.comparingInt(d -> eligible(d)));
			return pack(demands, 0);
		}
		/** LP tables already reserve their first nine slots by recipe. Allocate
		 * those directly, then use universal overflow slots; no slot permutations.
		 */
		Boolean packDedicatedTable(List<Demand> demands) {
			if (demands.isEmpty()) return true;
			for (BlockEntity owner : owners) {
				if (!(owner instanceof logisticspipes.blocks.crafting.LogisticsCraftingTableTileEntity table) || table.isFuzzy()) return null;
			}
			for (Demand demand : demands) if (CraftingBatchPlan.owners(demand.access()).size() != 1) return null;
			// Different concrete NBT variants can share a ghost item filter. Such
			// a filter is not an exclusive reservation; use the bounded generic path.
			for (int i = 0; i < slots.size(); i++) if (contents.get(i).isEmpty()) {
				Slot slot = slots.get(i);
				var table = (logisticspipes.blocks.crafting.LogisticsCraftingTableTileEntity) slot.owner;
				if (slot.index >= 9 || table.matrix.getIDStackInSlot(slot.index) == null) continue;
				ItemIdentifier accepted = null;
				for (Demand demand : demands) if (slot.room(demand.item(), contents.get(i), demand.access()) > 0) {
					ItemIdentifier item = ItemIdentifier.get(demand.item());
					if (accepted != null && !accepted.equals(item)) return null;
					accepted = item;
				}
			}
			Snapshot trial = copy();
			int[] remaining = new int[demands.size()];
			for (int d = 0; d < demands.size(); d++) {
				Demand demand = demands.get(d);
				remaining[d] = demand.count();
				for (int i = 0; i < slots.size() && remaining[d] > 0; i++) {
					Slot slot = slots.get(i);
					var table = (logisticspipes.blocks.crafting.LogisticsCraftingTableTileEntity) slot.owner;
					if (trial.contents.get(i).isEmpty() && (slot.index >= 9 || table.matrix.getIDStackInSlot(slot.index) == null)) continue;
					int amount = Math.min(remaining[d], slot.room(demand.item(), trial.contents.get(i), demand.access()));
					if (amount > 0) { trial.add(i, demand.item(), amount); remaining[d] -= amount; }
				}
			}
			for (int d = 0; d < demands.size(); d++) if (remaining[d] > 0) {
				Demand demand = demands.get(d);
				ItemStack item = demand.item().copy(); item.setCount(remaining[d]);
				if (!trial.insert(item, CraftingBatchPlan.owners(demand.access()), demand.access())) return false;
			}
			for (int i = 0; i < contents.size(); i++) contents.set(i, trial.contents.get(i));
			return true;
		}
		int eligible(Demand demand) {
			int count = 0;
			for (int i = 0; i < slots.size(); i++) if (slots.get(i).room(demand.item(), contents.get(i), demand.access()) > 0) count++;
			return count;
		}
		boolean pack(List<Demand> demands, int index) {
			if (index >= demands.size()) return true;
			if (++searches > 512) return false;
			// Reject impossible shared-slot sets before enumerating assignments.
			// In particular, twelve non-stackable items cannot fit eleven empty
			// slots even when each ingredient separately advertises enough room.
			Map<ItemIdentifier, Long> required = new java.util.HashMap<>();
			Map<ItemIdentifier, ItemStack> items = new java.util.HashMap<>();
			for (int d = index; d < demands.size(); d++) {
				Demand need = demands.get(d);
				ItemIdentifier id = ItemIdentifier.get(need.item());
				required.put(id, required.getOrDefault(id, 0L) + need.count()); items.put(id, need.item());
				long individualRoom = 0;
				for (int i = 0; i < slots.size(); i++) individualRoom += slots.get(i).room(need.item(), contents.get(i), need.access());
				if (individualRoom < need.count()) return false;
			}
			int empty = 0;
			for (int i = 0; i < slots.size(); i++) if (contents.get(i).isEmpty()) {
				for (int d = index; d < demands.size(); d++) if (slots.get(i).room(demands.get(d).item(), contents.get(i), demands.get(d).access()) > 0) { empty++; break; }
			}
			long minimumSlots = 0;
			for (var requirement : required.entrySet()) {
				long matchingRoom = 0;
				for (int i = 0; i < slots.size(); i++) if (!contents.get(i).isEmpty()) {
					int room = 0;
					for (int d = index; d < demands.size(); d++) if (ItemIdentifier.get(demands.get(d).item()).equals(requirement.getKey())) {
						room = Math.max(room, slots.get(i).room(demands.get(d).item(), contents.get(i), demands.get(d).access()));
					}
					matchingRoom += room;
				}
				long missing = Math.max(0, requirement.getValue() - matchingRoom);
				int stackSize = items.get(requirement.getKey()).getMaxStackSize();
				minimumSlots += (missing + stackSize - 1) / stackSize;
			}
			if (minimumSlots > empty) return false;
			Demand demand = demands.get(index);
			List<ItemStack> before = contents.stream().map(ItemStack::copy).toList();
			int remaining = demand.count();
			// Matching stacks cannot be used by another type; fill them first.
			for (int i = 0; i < slots.size() && remaining > 0; i++) if (!contents.get(i).isEmpty()) {
				int amount = Math.min(remaining, slots.get(i).room(demand.item(), contents.get(i), demand.access()));
				if (amount > 0) { add(i, demand.item(), amount); remaining -= amount; }
			}
			boolean result = placeEmpty(demands, index, remaining, 0);
			if (!result) for (int i = 0; i < contents.size(); i++) contents.set(i, before.get(i));
			return result;
		}
		boolean placeEmpty(List<Demand> demands, int index, int remaining, int start) {
			if (remaining == 0) return pack(demands, index + 1);
			if (++searches > 512) return false;
			Demand demand = demands.get(index);
			List<int[]> equivalent = new ArrayList<>();
			for (int i = start; i < slots.size(); i++) {
				if (!contents.get(i).isEmpty()) continue;
				int amount = Math.min(remaining, slots.get(i).room(demand.item(), contents.get(i), demand.access()));
				if (amount <= 0) continue;
				int[] shape = new int[demands.size() - index];
				for (int d = index; d < demands.size(); d++) shape[d - index] = slots.get(i).room(demands.get(d).item(), contents.get(i), demands.get(d).access());
				boolean duplicate = false;
				for (int[] tried : equivalent) if (java.util.Arrays.equals(shape, tried)) { duplicate = true; break; }
				if (duplicate) continue;
				equivalent.add(shape);
				add(i, demand.item(), amount);
				if (placeEmpty(demands, index, remaining - amount, i + 1)) return true;
				contents.set(i, ItemStack.EMPTY);
			}
			return false;
		}
	}
}
