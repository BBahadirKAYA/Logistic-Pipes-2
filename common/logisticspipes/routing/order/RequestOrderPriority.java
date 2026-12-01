package logisticspipes.routing.order;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import logisticspipes.logistics.LogisticsManager;
import logisticspipes.utils.item.ItemIdentifier;

/** Server-thread-only reservations shared by all senders of one request tree. */
public final class RequestOrderPriority {

	private record Entry(WeakReference<LogisticsItemOrder> order, int depth) {}
	private record CapacityKey(logisticspipes.routing.IRouter destination, ItemIdentifier item, int moduleSlot,
			logisticspipes.request.CraftingBatchPlan plan) {}

	private final Map<ItemIdentifier, List<Entry>> orders = new HashMap<>();

	public void register(LogisticsItemOrder order, int depth) {
		register(order, depth, -1);
	}

	public void register(LogisticsItemOrder order, int depth, int sourceRouterId) {
		orders.computeIfAbsent(order.getResource().getItem(), ignored -> new ArrayList<>())
				.add(new Entry(new WeakReference<>(order), depth));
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
		// Depth is a priority among destinations that can accept this input now.
		// A fulfilled recipe window (including in-flight inputs) must not reserve
		// the shared material while waiting for an intermediate made from it.
		// Check every higher tier: a full deepest tier must not hide a ready
		// intermediate tier, and a graph of output capacities cannot prove that
		// an output is actually craftable (the tablet/cube redstone cycle).
		for (Entry entry : sameItem) {
			LogisticsItemOrder other = entry.order().get();
			if (other != null && entry.depth() > depth && capacity(other, capacities) > 0) return false;
		}
		return true;
	}

	private static int capacity(LogisticsItemOrder order) {
		if (order.getRouter() == null) return Integer.MAX_VALUE;
		return LogisticsManager.getActiveDeliveryLimit(order.getResource().stack.makeNormalStack(),
				order.getRouter(), order.getInformation(), order.getCraftingBatchPlan(), true);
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

}
