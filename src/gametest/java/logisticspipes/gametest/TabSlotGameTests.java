package logisticspipes.gametest;

import java.util.concurrent.atomic.AtomicBoolean;
import logisticspipes.utils.gui.RestrictedSlot;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

@net.minecraftforge.gametest.GameTestHolder("logisticspipes")
@net.minecraftforge.gametest.PrefixGameTestTemplate(false)
public class TabSlotGameTests {
 @GameTest(template = "empty")
 public static void inactiveTabSlotsKeepInventoryAndFollowVisibility(GameTestHelper h) {
  var inventory = new SimpleContainer(1);
  inventory.setItem(0, new ItemStack(Items.IRON_INGOT, 8));
  var slot = new RestrictedSlot(inventory, 0, 10, 42, Items.IRON_INGOT);
  h.assertTrue(slot.isActive(), "ordinary slots must stay active by default");
  var selected = new AtomicBoolean(false);
  var shown = new AtomicBoolean(true);
  slot.setActive(() -> selected.get() && shown.get());
  h.assertFalse(slot.isActive(), "inactive tab slot remains visible/clickable");
  selected.set(true); h.assertTrue(slot.isActive(), "selected tab slot did not return");
  shown.set(false); h.assertFalse(slot.isActive(), "conditional sneaky slot remains active");
  shown.set(true); h.assertTrue(slot.isActive(), "conditional slot did not return");
  h.assertTrue(inventory.getItem(0).getCount() == 8 && slot.mayPlace(new ItemStack(Items.IRON_INGOT)) && !slot.mayPlace(new ItemStack(Items.GOLD_INGOT)), "visibility changed inventory or filtering");
  h.succeed();
 }
}
