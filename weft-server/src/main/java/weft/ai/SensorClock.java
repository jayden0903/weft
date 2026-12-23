package weft.ai;

import java.util.Map;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.sensing.Sensor;
import net.minecraft.world.entity.ai.sensing.SensorType;
import weft.Verify;
import weft.Weft;

/**
 * When the sensors of a brain are due. Each sensor counts down on its own, usually from 20, so in most ticks there is nothing
 * to do but count. While a brain has a clock, the countdowns in its sensors stand still.
 */
public final class SensorClock<E extends LivingEntity> {

    /** A plugin can change the map by reflection. After this many ticks it is compared. */
    private static final int MAX_AGE = 20;

    private final Map<SensorType<? extends Sensor<? super E>>, Sensor<? super E>> source;
    private final Sensor<? super E>[] sensors;
    private final int[] due; // the turn in which each sensor does something
    private int turn;
    private int next; // the first of them
    private int age;

    @SuppressWarnings("unchecked")
    public SensorClock(final Map<SensorType<? extends Sensor<? super E>>, Sensor<? super E>> source) {
        this.source = source;
        this.sensors = source.values().toArray(new Sensor[0]);
        this.due = new int[this.sensors.length];
        for (int i = 0; i < this.due.length; ++i) {
            this.due[i] = this.dueAfter(this.sensors[i]);
        }
    }

    private int dueAfter(final Sensor<? super E> sensor) {
        return this.turn + (int) Math.clamp(sensor.timeToTick, 1L, Integer.MAX_VALUE >> 1);
    }

    /** Whether the map of the brain has other sensors now, asked once per tick. */
    public boolean outdated() {
        if (this.source.size() != this.sensors.length) {
            return true;
        }
        if (++this.age >= MAX_AGE) {
            this.age = 0;
            int i = 0;
            for (final Sensor<? super E> sensor : this.source.values()) {
                if (this.sensors[i++] != sensor) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Whether a sensor does something in the next turn. */
    public boolean firesNext() {
        return this.turn + 1 >= this.next;
    }

    /** Gives the sensors their countdowns back; this clock is not used any more. */
    public void stop() {
        for (int i = 0; i < this.due.length; ++i) {
            this.sensors[i].timeToTick = this.due[i] - this.turn;
        }
    }

    /** {@code Brain.tickSensors} */
    public void tick(final ServerLevel level, final E entity) {
        ++this.turn;
        if (Weft.VERIFY) this.verify();
        if (this.turn < this.next) {
            return;
        }
        int next = Integer.MAX_VALUE;
        for (int i = 0; i < this.due.length; ++i) {
            if (this.due[i] <= this.turn) {
                final Sensor<? super E> sensor = this.sensors[i];
                sensor.timeToTick = 1L;
                sensor.tick(level, entity);
                this.due[i] = this.dueAfter(sensor);
            }
            next = Math.min(next, this.due[i]);
        }
        this.next = next;
    }

    /** In this mode the sensors count as well. */
    private void verify() {
        for (int i = 0; i < this.due.length; ++i) {
            final Sensor<? super E> sensor = this.sensors[i];
            final boolean fires = --sensor.timeToTick <= 0L;
            Verify.check("brain.sensors", fires == (this.due[i] <= this.turn) && (!fires || this.next <= this.turn), () -> sensor + " has " + sensor.timeToTick + " ticks left");
        }
    }
}
