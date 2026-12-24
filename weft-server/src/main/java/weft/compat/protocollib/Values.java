package weft.compat.protocollib;

import com.mojang.datafixers.util.Pair;
import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import weft.net.Audience;
import weft.net.Roster;
import weft.net.Tape;

/** {@link Seen} for the packets with what an entity shows and wears. */
final class Values implements Seen {

    private Packet<?> copy;

    /** Whether {@link #copy} knows this kind of packet. */
    static boolean knows(final Class<?> packet) {
        return packet == ClientboundSetEntityDataPacket.class || packet == ClientboundSetEquipmentPacket.class;
    }

    /** The same packet as an object of its own. What it holds is shared, as far as it cannot be changed. */
    static Packet<?> copy(final Packet<?> packet) {
        if (packet instanceof final ClientboundSetEntityDataPacket data) {
            return new ClientboundSetEntityDataPacket(data.id(), new ArrayList<>(data.packedItems()));
        }
        final ClientboundSetEquipmentPacket equipment = (ClientboundSetEquipmentPacket) packet;
        final List<Pair<EquipmentSlot, ItemStack>> slots = new ArrayList<>(equipment.getSlots().size());
        for (final Pair<EquipmentSlot, ItemStack> slot : equipment.getSlots()) {
            slots.add(Pair.of(slot.getFirst(), slot.getSecond().copy()));
        }
        return equipment.weft$with(slots);
    }

    /** Whether a packet still is what the copy was made of. */
    static boolean same(final Packet<?> copy, final Packet<?> packet) {
        if (packet instanceof final ClientboundSetEntityDataPacket data) {
            final ClientboundSetEntityDataPacket before = (ClientboundSetEntityDataPacket) copy;
            final List<?> values = before.packedItems();
            final List<?> now = data.packedItems();
            if (before.id() != data.id() || now == null || values.size() != now.size()) {
                return false;
            }
            for (int i = 0; i < values.size(); ++i) {
                if (values.get(i) != now.get(i)) { // a value cannot be changed, only replaced
                    return false;
                }
            }
            return true;
        }
        final ClientboundSetEquipmentPacket before = (ClientboundSetEquipmentPacket) copy;
        final ClientboundSetEquipmentPacket equipment = (ClientboundSetEquipmentPacket) packet;
        final List<Pair<EquipmentSlot, ItemStack>> slots = before.getSlots();
        final List<Pair<EquipmentSlot, ItemStack>> now = equipment.getSlots();
        if (before.getEntity() != equipment.getEntity() || now == null || slots.size() != now.size()) {
            return false;
        }
        for (int i = 0; i < slots.size(); ++i) {
            if (slots.get(i).getFirst() != now.get(i).getFirst() || !ItemStack.matches(slots.get(i).getSecond(), now.get(i).getSecond())) {
                return false;
            }
        }
        return true;
    }

    @Nullable
    static Values of(final Packet<?> packet) {
        return knows(packet.getClass()) ? new Values() : null;
    }

    @Override
    public void read(final Packet<?> packet) {
        this.copy = copy(packet);
    }

    @Override
    public boolean sameAs(final Packet<?> packet) {
        return same(this.copy, packet);
    }

    @Override
    public void write(final Tape tape, final Roster roster, final Audience audience) {
        tape.writeSeen(roster, audience, this.copy, false);
    }
}
