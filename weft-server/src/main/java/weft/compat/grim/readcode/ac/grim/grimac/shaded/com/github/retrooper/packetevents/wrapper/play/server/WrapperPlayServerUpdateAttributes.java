package weft.compat.grim.readcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.wrapper.play.server;

import java.util.List;
import weft.compat.grim.readcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.protocol.attribute.Attribute;
import weft.compat.grim.readcode.ac.grim.grimac.shaded.com.github.retrooper.packetevents.wrapper.PacketWrapper;

public class WrapperPlayServerUpdateAttributes extends PacketWrapper<WrapperPlayServerUpdateAttributes> {

    public WrapperPlayServerUpdateAttributes(final int entityID, final List<Property> properties) {
    }

    public native int getEntityId();

    public native List<Property> getProperties();

    public native void setProperties(List<Property> properties);

    public static class Property {

        public Property(final Attribute attribute, final double value, final List<PropertyModifier> modifiers) {
        }

        public native Attribute getAttribute();

        public native double getValue();

        public native List<PropertyModifier> getModifiers();
    }

    public static class PropertyModifier {
    }
}
