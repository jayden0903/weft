package weft.compat.grim.loops.ac.grim.grimac.utils.collisions.datatypes;

public class SimpleCollisionBox {

    public double minX;
    public double minZ;
    public double maxX;
    public double maxZ;

    public SimpleCollisionBox(final double minX, final double minY, final double minZ, final double maxX, final double maxY, final double maxZ, final boolean fullBlock) {
    }

    public native boolean isCollided(SimpleCollisionBox other);
}
