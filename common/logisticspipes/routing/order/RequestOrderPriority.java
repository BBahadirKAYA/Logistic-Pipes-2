package logisticspipes.routing.order;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import logisticspipes.logistics.LogisticsManager;
import logisticspipes.routing.order.IOrderInfoProvider.ResourceType;
import logisticspipes.utils.item.ItemIdentifier;

/** Server-thread-only reservations shared by all senders of one request tree. */
public final class RequestOrderPriority {

	private record Entry(WeakReference<LogisticsItemOrder> order, int depth) {}
	private record CapacityKey(logisticspipes.routing.IRouter destination, ItemIdentifier item, int moduleSlot,
			logisticspipes.request.CraftingBatchPlan plan) {}

	private final Map<ItemIdentifier, List<Entry>> orders = new HashMap<>();
	private final Map<Integer, List<WeakReference<LogisticsItemOrder>>> craftingOutputs = new HashMap<>();

	public void register(LogisticsItemOrder order, int depth) {
		register(order, depth, -1);
	}

	public void register(LogisticsItemOrder order, int depth, int sourceRouterId) {
		orders.computeIfAbsent(order.getResource().getItem(), ignored -> new ArrayList<>())
				.add(new Entry(new WeakReference<>(order), depth));
		if (order.getType() == ResourceType.CRAFTING && sourceRouterId >= 0) {
			craftingOutputs.computeIfAbsent(sourceRouterId, ignored -> new ArrayList<>())
					.add(new WeakReference<>(order));
		}
		order.setRequestPriority(this, depth);
	}

	boolean canSend(LogisticsItemOrder order, int depth) {
		List<Entry> sameItem = orders.get(order.getResource().getItem());
		if (sameItem == null) return true;
		Map<Object, Integer> capacities = new HashMap<>();
		// Pending quantities already exclude queued/in-flight shipments. Do not
		// wait for arrival or production: only protect still-unshipped inputs.
		sameItem.removeIf(entry -> {
			LogisticsItemOrder other = entry.order().get();
			return other == null || other.isFinished() || other.getAmount() <= 0;
		});
		int deepest = depth;
		for (Entry entry : sameItem) deepest = Math.max(deepest, entry.depth());
		boolean blocked = false;
		boolean relief = false;
		for (Entry entry : sameItem) {
			LogisticsItemOrder other = entry.order().get();
			// Intermediate tiers are themselves held by the deepest tier. Letting
			// them veto a consumer that can drain that tier creates a second-order
			// deadlock (e.g. steel iron -> alloy iron -> cube iron).
			if (other != null && entry.depth() == deepest && deepest > depth) {
				blocked = true;
				if (capacity(other, capacities) > 0) return false;
				// When all highest-tier branches are full, draining any one of
				// them is progress. Requiring one consumer to drain every disjoint
				// branch would deadlock otherwise independent machines.
				if (!relief && relievesBackpressure(other, order, capacities)) relief = true;
			}
		}
		return !blocked || relief;
	}

	private static int capacity(LogisticsItemOrder order) {
		if (order.getRouter() == null) return Integer.MAX_VALUE;
		return LogisticsManager.getActiveDeliveryLimit(order.getResource().stack.makeNormalStack(),
				order.getRouter(), order.getInformation(), order.getCraftingBatchPlan());
	}

	private static int capacity(LogisticsItemOrder order, Map<Object, Integer> capacities) {
		Object key = order;
		if (order.getCraftingBatchPlan() != null) {
			int moduleSlot = order.getInformation() instanceof logisticspipes.pipes.PipeLogisticsChassis.ChassiTargetInformation target ? target.getModuleSlot() : -1;
			key = new CapacityKey(order.getRouter(), order.getResource().getItem(), moduleSlot, order.getCraftingBatchPlan());
		}
		Integer cached = capacities.get(key);
		if (cached != null) return cached;
		int result = capacity(order);
		capacities.put(key, result);
		return result;
	}

	/** A full producer can need an input at its downstream consumer to drain.
	 * Example: full tablet table -> cube table full of tablets, missing redstone.
	 * Keep ordinary full-machine reservations; only relax an actual chain of
	 * capacity-blocked crafting outputs within this same request.
	 */
	private boolean relievesBackpressure(LogisticsItemOrder deeper, LogisticsItemOrder candidate, Map<Object, Integer> capacities) {
		int producer = deeper.getRouterId(), consumer = candidate.getRouterId();
		if (deeper.getRouter() == null || candidate.getRouter() == null
				|| deeper.getRouter().getPipe() == null || !deeper.getRouter().getPipe().isEnabled()
				|| candidate.getRouter().getPipe() == null || !candidate.getRouter().getPipe().isEnabled()) return false;
		if (producer < 0 || consumer < 0 || producer == consumer || capacity(deeper, capacities) > 0) return false;
		var pending = new ArrayDeque<Integer>();
		var visited = new HashSet<Integer>();
		pending.add(producer);
		while (!pending.isEmpty()) {
			int source = pending.removeFirst();
			if (!visited.add(source)) continue;
			List<WeakReference<LogisticsItemOrder>> outputs = craftingOutputs.get(source);
			if (outputs == null) continue;
			for (WeakReference<LogisticsItemOrder> reference : outputs) {
				LogisticsItemOrder output = reference.get();
				if (output == null || output.isFinished() || output.getAmount() <= 0
						|| output.getRouter() == null || output.getRouter().getPipe() == null
						|| !output.getRouter().getPipe().isEnabled() || capacity(output, capacities) > 0) continue;
				int destination = output.getRouterId();
				if (destination == consumer) return true;
				if (destination >= 0) pending.addLast(destination);
			}
		}
		return false;
	}
}
