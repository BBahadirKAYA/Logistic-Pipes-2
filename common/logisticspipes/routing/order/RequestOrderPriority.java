package logisticspipes.routing.order;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import logisticspipes.utils.item.ItemIdentifier;

/** Server-thread-only reservations shared by all senders of one request tree. */
public final class RequestOrderPriority {

	private record Entry(WeakReference<LogisticsItemOrder> order, int depth) {}

	private final Map<ItemIdentifier, List<Entry>> orders = new HashMap<>();

	public void register(LogisticsItemOrder order, int depth) {
		orders.computeIfAbsent(order.getResource().getItem(), ignored -> new ArrayList<>())
				.add(new Entry(new WeakReference<>(order), depth));
		order.setRequestPriority(this, depth);
	}

	boolean canSend(LogisticsItemOrder order, int depth) {
		List<Entry> sameItem = orders.get(order.getResource().getItem());
		if (sameItem == null) return true;
		// Pending quantities already exclude queued/in-flight shipments. Do not
		// wait for arrival or production: only protect still-unshipped inputs.
		sameItem.removeIf(entry -> {
			LogisticsItemOrder other = entry.order().get();
			return other == null || other.isFinished() || other.getAmount() <= 0;
		});
		for (Entry entry : sameItem) {
			LogisticsItemOrder other = entry.order().get();
			if (other != null && entry.depth() > depth) return false;
		}
		return true;
	}
}
