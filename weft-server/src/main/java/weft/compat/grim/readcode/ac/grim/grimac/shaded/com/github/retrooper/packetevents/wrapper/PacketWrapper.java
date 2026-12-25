package weft.compat.grim.readcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.wrapper;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.compat.grim.ReadCheck;
import weft.compat.grim.Reads;
import weft.compat.grim.Texts;
import weft.compat.grim.readcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.PacketEvents;
import weft.compat.grim.readcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.event.EventManager;
import weft.compat.grim.readcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.event.PacketListenerCommon;
import weft.compat.grim.readcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.event.ProtocolPacketEvent;
import weft.compat.grim.readcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.manager.server.ServerVersion;
import weft.compat.grim.readcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.player.ClientVersion;
import weft.compat.grim.readcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.player.User;
import weft.compat.grim.readcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.world.dimension.DimensionTypes;
import weft.compat.grim.readcode.ac.grim.grimac.shaded.kyori.adventure.text.Component;
import weft.compat.grim.readcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import weft.compat.grim.readcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import weft.compat.grim.readcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes;

public class PacketWrapper<T extends PacketWrapper<T>> {

    @Add
    private static final VarHandle weft$LISTENERS = Reads.listeners(EventManager.class, PacketListenerCommon[].class);

    public Object buffer;
    protected ClientVersion clientVersion;
    protected ServerVersion serverVersion;
    protected User user;

    public native void read();

    public native void write();

    public native void copy(T wrapper);

    @Replace
    @SuppressWarnings("unchecked")
    public final void readEvent(final ProtocolPacketEvent event) {
        final PacketWrapper<?> last = event.getLastUsedWrapper();
        if (this.getClass().isInstance(last)) {
            this.copy((T) last);
        } else if (this instanceof WrapperPlayServerEntityMetadata || this instanceof WrapperPlayServerUpdateAttributes || this instanceof WrapperPlayServerEntityEquipment) {
            this.weft$readOnce(event);
        } else {
            this.read();
        }
        event.setLastUsedWrapper(this);
    }

    /** What goes to everybody who sees an entity. */
    @Add
    private void weft$readOnce(final ProtocolPacketEvent event) {
        // every user who was sent registries has one of these: his own, or the one of all who have the same registries
        final Object registries = this.user == null ? null : this.user.getRegistry(DimensionTypes.getRegistry().getRegistryKey(), this.clientVersion);
        final Reads memory = registries == null ? null
            : Reads.about(event.getChannel(), this.buffer, this.user.getEntityId(), (PacketListenerCommon[]) weft$LISTENERS.getVolatile(PacketEvents.getAPI().getEventManager()), PacketEvents.class);
        if (memory == null) {
            this.read();
            return;
        }
        final int start = ReadCheck.ON ? ((ByteBuf) this.buffer).readerIndex() : 0;
        try {
            if (this instanceof final WrapperPlayServerEntityEquipment equipment) {
                final byte[] known = memory.findContent(this.getClass(), this.serverVersion, this.clientVersion, registries);
                if (known == null) {
                    this.read();
                    memory.keepContent(this.getClass(), this.serverVersion, this.clientVersion, registries);
                } else {
                    equipment.weft$readLater(memory.id(), known);
                    if (ReadCheck.ON) {
                        this.weft$check(start);
                    }
                }
            } else {
                final Object found = memory.find(this.getClass(), this.serverVersion, this.clientVersion, registries);
                if (found == null) {
                    this.read();
                    memory.keep(this.getClass(), this.serverVersion, this.clientVersion, registries, weft$own(this));
                } else {
                    this.weft$take((PacketWrapper<?>) found);
                    if (ReadCheck.ON) {
                        this.weft$check(start);
                    }
                }
            }
        } finally {
            memory.done();
        }
    }

    public native Component weft$readComponentAsNBT();

    @Replace
    public Component readComponentAsNBT() {
        final int start = Texts.start(this.buffer);
        final Object found = Texts.find(this.buffer, this.serverVersion);
        if (found == null) {
            final Component read = this.weft$readComponentAsNBT();
            Texts.keep(this.buffer, start, this.serverVersion, read);
            return read;
        }
        if (Texts.CHECK) {
            final int end = Texts.start(this.buffer);
            ((ByteBuf) this.buffer).readerIndex(start);
            Texts.check(found, end, this.weft$readComponentAsNBT(), this.buffer);
        }
        return (Component) found;
    }

    @Add
    private void weft$check(final int start) {
        final PacketWrapper<?> again = this instanceof WrapperPlayServerEntityEquipment ? new WrapperPlayServerEntityEquipment(0, null)
            : this instanceof WrapperPlayServerEntityMetadata ? new WrapperPlayServerEntityMetadata(0, null) : new WrapperPlayServerUpdateAttributes(0, null);
        final ByteBuf bytes = ((ByteBuf) this.buffer).duplicate().readerIndex(start);
        again.buffer = bytes;
        again.user = this.user;
        again.serverVersion = this.serverVersion;
        again.clientVersion = this.clientVersion;
        again.read();
        ReadCheck.compare(this.getClass(), this.weft$content(), again.weft$content(), this.weft$written(), again.weft$written(), ((ByteBuf) this.buffer).readerIndex(), bytes.readerIndex());
    }

    @Add
    private Object weft$content() {
        return List.of(this instanceof final WrapperPlayServerEntityEquipment equipment ? equipment.getEntityId() : this instanceof final WrapperPlayServerEntityMetadata metadata ? metadata.getEntityId() : ((WrapperPlayServerUpdateAttributes) this).getEntityId(),
            this instanceof final WrapperPlayServerEntityEquipment equipment ? equipment.getEquipment() : this instanceof final WrapperPlayServerEntityMetadata metadata ? metadata.getEntityMetadata() : ((WrapperPlayServerUpdateAttributes) this).getProperties());
    }

    @Add
    private ByteBuf weft$written() {
        final Object own = this.buffer;
        final ByteBuf bytes = Unpooled.buffer();
        this.buffer = bytes;
        this.write();
        this.buffer = own;
        return bytes;
    }

    @Add
    @SuppressWarnings("unchecked")
    private void weft$take(final PacketWrapper<?> found) {
        this.copy((T) (found instanceof WrapperPlayServerUpdateAttributes ? weft$own(found) : found));
    }

    /** A wrapper that no reader has. The modifiers in it are new lists, because GrimAC takes the one of sprinting out of its own. */
    @Add
    private static PacketWrapper<?> weft$own(final PacketWrapper<?> wrapper) {
        if (wrapper instanceof final WrapperPlayServerEntityMetadata metadata) {
            return new WrapperPlayServerEntityMetadata(metadata.getEntityId(), metadata.getEntityMetadata());
        }
        final WrapperPlayServerUpdateAttributes attributes = (WrapperPlayServerUpdateAttributes) wrapper;
        final List<WrapperPlayServerUpdateAttributes.Property> from = attributes.getProperties();
        final List<WrapperPlayServerUpdateAttributes.Property> to = new ArrayList<>(from.size());
        for (int i = 0, size = from.size(); i < size; ++i) {
            final WrapperPlayServerUpdateAttributes.Property property = from.get(i);
            to.add(new WrapperPlayServerUpdateAttributes.Property(property.getAttribute(), property.getValue(), new ArrayList<>(property.getModifiers())));
        }
        return new WrapperPlayServerUpdateAttributes(attributes.getEntityId(), to);
    }
}
