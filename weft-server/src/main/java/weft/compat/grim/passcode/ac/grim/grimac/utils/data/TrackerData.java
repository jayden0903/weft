package weft.compat.grim.passcode.ac.grim.grimac.utils.data;

public final class TrackerData {

    public native double getX();

    public native double getY();

    public native double getZ();

    public native float getXRot();

    public native float getYRot();

    public native int getLastTransactionHung();

    public native void setX(double x);

    public native void setY(double y);

    public native void setZ(double z);

    public native void setXRot(float rotation);

    public native void setYRot(float rotation);

    public native void setLastTransactionHung(int transaction);
}
