package net.kdt.pojavlaunch.prefs;

/**
 * How much heap the game starts with, as a function of the device's RAM.
 *
 * <p>This used to stop at 2048 MB on every phone with 6 GB or more, so a heavily modded profile (Sodium/Iris
 * style packs, 6-8 GB of mods, bigger render distance) ran the client and its integrated server in a heap that
 * was smaller than the mods' own working set. The collector then spends most of a frame reclaiming memory -
 * the stutter players report as "the game lags" - and, when a chunk load needs more than the heap can ever
 * hold, the JVM throws {@code OutOfMemoryError}: the "random crash".
 *
 * <p>Phones with more RAM therefore get more, but still only a share of the device: the rest has to keep
 * Android, the GPU driver and the launcher's own native allocations alive. The share does not grow, so a 16 GB
 * phone is not handed 12 GB that Android would then have to swap.
 *
 * <p>Pure arithmetic, so it is independently tested without Android.
 */
public final class HeapAllocationPolicy {
    private HeapAllocationPolicy() {}

    /** The smallest allocation the launcher ever picks. */
    public static final int MIN_MB = 296;
    /** The largest default the launcher picks; above this the player chooses in the settings. */
    public static final int MAX_DEFAULT_MB = 4096;

    /**
     * @param deviceRamMb the device's total RAM in MB (0 when unknown)
     * @param is64Bit     whether this is a 64-bit process
     * @return the default heap allocation in MB
     */
    public static int defaultAllocationMb(int deviceRamMb, boolean is64Bit) {
        if (deviceRamMb < 1024) return MIN_MB;
        if (deviceRamMb < 1536) return 448;
        if (deviceRamMb < 2048) return 656;
        // The 32-bit address space is the limit, not the RAM: stay conservative.
        if (!is64Bit) return 696;
        if (deviceRamMb < 3064) return 936;
        if (deviceRamMb < 4096) return 1144;
        if (deviceRamMb < 6144) return 1536;
        if (deviceRamMb < 8192) return 2048;
        // 8 GB and up: modded worlds need the room. A quarter of the device, capped, so Android keeps breathing.
        return Math.min(MAX_DEFAULT_MB, Math.max(2048, deviceRamMb / 4));
    }

    /**
     * The largest value the allocation slider may offer: both the device's headroom and the default ceiling's
     * upper bound are respected, so the slider cannot be dragged into territory that would kill Android.
     *
     * @param deviceRamMb the device's total RAM in MB
     * @param is64Bit     whether this is a 64-bit process
     */
    public static int sliderMaxMb(int deviceRamMb, boolean is64Bit) {
        if (!is64Bit || deviceRamMb < 2048) {
            return Math.min(1024, Math.max(MIN_MB, deviceRamMb));
        }
        // Leave the OS its share: a little more below 3 GB of RAM, 1 GB above.
        int headroom = deviceRamMb < 3064 ? 800 : 1024;
        return Math.max(MIN_MB, deviceRamMb - headroom);
    }

    /**
     * Whether the requested allocation leaves enough RAM for Android, the GPU driver and the launcher's own
     * native memory. Checked against the device's *free* memory so a busy phone is not told it is fine.
     *
     * @param allocationMb the heap the player asked for
     * @param freeRamMb    currently available RAM in MB (0 when unknown)
     * @return true when the allocation should be reduced
     */
    public static boolean oversubscribed(int allocationMb, int freeRamMb) {
        if (freeRamMb <= 0) return false;
        // Reserve a quarter of the free memory for the OS and for native buffers.
        return allocationMb > (freeRamMb - freeRamMb / 4);
    }

    /**
     * The allocation to use when the saved one does not fit: the share of free RAM that leaves the OS room,
     * never below {@link #MIN_MB}. Returns 0 when nothing needs to change.
     */
    public static int reducedAllocationMb(int allocationMb, int freeRamMb) {
        if (!oversubscribed(allocationMb, freeRamMb)) return 0;
        int usable = freeRamMb - freeRamMb / 4;
        return Math.max(MIN_MB, usable);
    }
}
