package com.sahared.ipam.cidr;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Power-of-two buddy allocator over a parent pool CIDR (IPv4 or IPv6).
 *
 * <p>Rebuilds free buddy blocks from occupied (ACTIVE + COOLING) space, splits
 * larger free blocks down to the requested prefix, and coalesces free buddies
 * into maximal parents. Pure math — no I/O. IPv6 works by prefix splits only;
 * it never materializes {@code 2^64} addresses.
 *
 * <p>Release coalesce is implicit: once a CIDR leaves the occupying set
 * ({@code RELEASED} after cooldown), the next rebuild merges it with a free
 * buddy when safe.
 *
 * <p><b>IPv6 note:</b> buddy fit is defined for power-of-two prefix deltas
 * (every {@code /n} → two {@code /(n+1)}). Typical fabric use is nibble-aligned
 * pools ({@code /48}/{@code /52}/{@code /56}/{@code /60}/{@code /64}).
 */
public final class BuddyAllocator {

    private BuddyAllocator() {
    }

    /**
     * First buddy-fit block of {@code prefixLength}: prefers an exact-size free
     * buddy (lowest address), otherwise splits the smallest larger free block.
     *
     * @throws InvalidCidrException if {@code prefixLength} is shorter than the pool
     */
    public static Optional<Ipv4Cidr> findFit(
            Ipv4Cidr pool,
            List<Ipv4Cidr> occupied,
            int prefixLength) {
        Objects.requireNonNull(pool, "pool");
        Objects.requireNonNull(occupied, "occupied");
        validateChildPrefix(pool, prefixLength);

        FreeLists lists = FreeLists.fromOccupied(pool, occupied);
        return lists.allocate(prefixLength);
    }

    /**
     * Maximal free buddy blocks after subtracting {@code occupied} and coalescing
     * free buddies (sorted by network address).
     */
    public static List<Ipv4Cidr> freeBuddyBlocks(Ipv4Cidr pool, List<Ipv4Cidr> occupied) {
        Objects.requireNonNull(pool, "pool");
        Objects.requireNonNull(occupied, "occupied");
        return FreeLists.fromOccupied(pool, occupied).snapshot();
    }

    /**
     * Coalesce a set of free buddy-aligned blocks by repeatedly merging free
     * buddies into their parents. Blocks outside {@code pool} are ignored.
     */
    public static List<Ipv4Cidr> coalesce(Ipv4Cidr pool, List<Ipv4Cidr> freeBlocks) {
        Objects.requireNonNull(pool, "pool");
        Objects.requireNonNull(freeBlocks, "freeBlocks");
        FreeLists lists = new FreeLists();
        for (Ipv4Cidr block : freeBlocks) {
            if (block != null && pool.contains(block)) {
                lists.insertAndCoalesce(block);
            }
        }
        return lists.snapshot();
    }

    /** Buddy of {@code block} (delegates to {@link Ipv4Cidr#buddy()}). */
    public static Ipv4Cidr buddyOf(Ipv4Cidr block) {
        Objects.requireNonNull(block, "block");
        return block.buddy();
    }

    private static void validateChildPrefix(Ipv4Cidr pool, int prefixLength) {
        if (prefixLength < 0 || prefixLength > 32) {
            throw new InvalidCidrException(
                    "Prefix length must be in [0, 32], got: " + prefixLength);
        }
        if (prefixLength < pool.prefixLength()) {
            throw new InvalidCidrException(
                    "Requested /" + prefixLength
                            + " is larger than pool /" + pool.prefixLength());
        }
    }

    /**
     * Free-list state keyed by prefix length. Uses {@link TreeSet} so exact-fit
     * and split candidates pick the lowest address.
     */
    static final class FreeLists {
        private final List<TreeSet<Ipv4Cidr>> byPrefix = new ArrayList<>(33);

        FreeLists() {
            for (int i = 0; i <= 32; i++) {
                byPrefix.add(new TreeSet<>());
            }
        }

        static FreeLists fromOccupied(Ipv4Cidr pool, List<Ipv4Cidr> occupied) {
            FreeLists lists = new FreeLists();
            lists.insertAndCoalesce(pool);
            List<Ipv4Cidr> sorted = occupied.stream()
                    .filter(Objects::nonNull)
                    .filter(pool::contains)
                    .sorted(Comparator.naturalOrder())
                    .toList();
            for (Ipv4Cidr block : sorted) {
                lists.carveOut(block);
            }
            return lists;
        }

        Optional<Ipv4Cidr> allocate(int prefixLength) {
            // Exact fit first (lowest address).
            TreeSet<Ipv4Cidr> exact = byPrefix.get(prefixLength);
            if (!exact.isEmpty()) {
                Ipv4Cidr chosen = exact.first();
                exact.remove(chosen);
                return Optional.of(chosen);
            }
            // Split the smallest larger free block that can yield this size.
            for (int larger = prefixLength - 1; larger >= 0; larger--) {
                TreeSet<Ipv4Cidr> candidates = byPrefix.get(larger);
                if (candidates.isEmpty()) {
                    continue;
                }
                Ipv4Cidr block = candidates.first();
                candidates.remove(block);
                return Optional.of(splitDown(block, prefixLength));
            }
            return Optional.empty();
        }

        private Ipv4Cidr splitDown(Ipv4Cidr block, int targetPrefix) {
            Ipv4Cidr current = block;
            while (current.prefixLength() < targetPrefix) {
                Ipv4Cidr.BuddyPair halves = current.split();
                // Keep lower half for further split / return; free the upper.
                insertAndCoalesce(halves.upper());
                current = halves.lower();
            }
            return current;
        }

        void carveOut(Ipv4Cidr occupied) {
            Ipv4Cidr container = findContainer(occupied)
                    .orElseThrow(() -> new IllegalStateException(
                            "No free buddy block contains " + occupied));
            remove(container);
            while (container.prefixLength() < occupied.prefixLength()) {
                Ipv4Cidr.BuddyPair halves = container.split();
                if (halves.lower().contains(occupied)) {
                    insertAndCoalesce(halves.upper());
                    container = halves.lower();
                } else {
                    insertAndCoalesce(halves.lower());
                    container = halves.upper();
                }
            }
            if (!container.equals(occupied)) {
                throw new IllegalStateException(
                        "Carve mismatch: expected " + occupied + " got " + container);
            }
            // Occupied is removed from free space (not re-inserted).
        }

        private Optional<Ipv4Cidr> findContainer(Ipv4Cidr occupied) {
            for (int prefix = occupied.prefixLength(); prefix >= 0; prefix--) {
                for (Ipv4Cidr free : byPrefix.get(prefix)) {
                    if (free.contains(occupied)) {
                        return Optional.of(free);
                    }
                }
            }
            return Optional.empty();
        }

        void insertAndCoalesce(Ipv4Cidr block) {
            Ipv4Cidr current = block;
            while (current.prefixLength() > 0) {
                Ipv4Cidr buddy = current.buddy();
                TreeSet<Ipv4Cidr> set = byPrefix.get(current.prefixLength());
                if (!set.contains(buddy)) {
                    break;
                }
                set.remove(buddy);
                current = current.parent();
            }
            byPrefix.get(current.prefixLength()).add(current);
        }

        private void remove(Ipv4Cidr block) {
            if (!byPrefix.get(block.prefixLength()).remove(block)) {
                throw new IllegalStateException("Free block not found: " + block);
            }
        }

        List<Ipv4Cidr> snapshot() {
            List<Ipv4Cidr> all = new ArrayList<>();
            for (TreeSet<Ipv4Cidr> set : byPrefix) {
                all.addAll(set);
            }
            all.sort(Comparator.naturalOrder());
            return List.copyOf(all);
        }

        /** Total free addresses (for tests). */
        long freeAddressCount() {
            long sum = 0L;
            for (TreeSet<Ipv4Cidr> set : byPrefix) {
                for (Ipv4Cidr block : set) {
                    sum += block.addressCount();
                }
            }
            return sum;
        }

        Set<Ipv4Cidr> asSet() {
            Set<Ipv4Cidr> set = new HashSet<>();
            for (TreeSet<Ipv4Cidr> bucket : byPrefix) {
                set.addAll(bucket);
            }
            return set;
        }
    }

    // --- IPv6 ---

    public static Optional<Ipv6Cidr> findFit(
            Ipv6Cidr pool,
            List<Ipv6Cidr> occupied,
            int prefixLength) {
        Objects.requireNonNull(pool, "pool");
        Objects.requireNonNull(occupied, "occupied");
        validateChildPrefix(pool, prefixLength);

        FreeLists6 lists = FreeLists6.fromOccupied(pool, occupied);
        return lists.allocate(prefixLength);
    }

    public static List<Ipv6Cidr> freeBuddyBlocks(Ipv6Cidr pool, List<Ipv6Cidr> occupied) {
        Objects.requireNonNull(pool, "pool");
        Objects.requireNonNull(occupied, "occupied");
        return FreeLists6.fromOccupied(pool, occupied).snapshot();
    }

    public static List<Ipv6Cidr> coalesce(Ipv6Cidr pool, List<Ipv6Cidr> freeBlocks) {
        Objects.requireNonNull(pool, "pool");
        Objects.requireNonNull(freeBlocks, "freeBlocks");
        FreeLists6 lists = new FreeLists6();
        for (Ipv6Cidr block : freeBlocks) {
            if (block != null && pool.contains(block)) {
                lists.insertAndCoalesce(block);
            }
        }
        return lists.snapshot();
    }

    public static Ipv6Cidr buddyOf(Ipv6Cidr block) {
        Objects.requireNonNull(block, "block");
        return block.buddy();
    }

    private static void validateChildPrefix(Ipv6Cidr pool, int prefixLength) {
        if (prefixLength < 0 || prefixLength > 128) {
            throw new InvalidCidrException(
                    "Prefix length must be in [0, 128], got: " + prefixLength);
        }
        if (prefixLength < pool.prefixLength()) {
            throw new InvalidCidrException(
                    "Requested /" + prefixLength
                            + " is larger than pool /" + pool.prefixLength());
        }
    }

    static final class FreeLists6 {
        private final List<TreeSet<Ipv6Cidr>> byPrefix = new ArrayList<>(129);

        FreeLists6() {
            for (int i = 0; i <= 128; i++) {
                byPrefix.add(new TreeSet<>());
            }
        }

        static FreeLists6 fromOccupied(Ipv6Cidr pool, List<Ipv6Cidr> occupied) {
            FreeLists6 lists = new FreeLists6();
            lists.insertAndCoalesce(pool);
            List<Ipv6Cidr> sorted = occupied.stream()
                    .filter(Objects::nonNull)
                    .filter(pool::contains)
                    .sorted(Comparator.naturalOrder())
                    .toList();
            for (Ipv6Cidr block : sorted) {
                lists.carveOut(block);
            }
            return lists;
        }

        Optional<Ipv6Cidr> allocate(int prefixLength) {
            TreeSet<Ipv6Cidr> exact = byPrefix.get(prefixLength);
            if (!exact.isEmpty()) {
                Ipv6Cidr chosen = exact.first();
                exact.remove(chosen);
                return Optional.of(chosen);
            }
            for (int larger = prefixLength - 1; larger >= 0; larger--) {
                TreeSet<Ipv6Cidr> candidates = byPrefix.get(larger);
                if (candidates.isEmpty()) {
                    continue;
                }
                Ipv6Cidr block = candidates.first();
                candidates.remove(block);
                return Optional.of(splitDown(block, prefixLength));
            }
            return Optional.empty();
        }

        private Ipv6Cidr splitDown(Ipv6Cidr block, int targetPrefix) {
            Ipv6Cidr current = block;
            while (current.prefixLength() < targetPrefix) {
                Ipv6Cidr.BuddyPair halves = current.split();
                insertAndCoalesce(halves.upper());
                current = halves.lower();
            }
            return current;
        }

        void carveOut(Ipv6Cidr occupied) {
            Ipv6Cidr container = findContainer(occupied)
                    .orElseThrow(() -> new IllegalStateException(
                            "No free buddy block contains " + occupied));
            remove(container);
            while (container.prefixLength() < occupied.prefixLength()) {
                Ipv6Cidr.BuddyPair halves = container.split();
                if (halves.lower().contains(occupied)) {
                    insertAndCoalesce(halves.upper());
                    container = halves.lower();
                } else {
                    insertAndCoalesce(halves.lower());
                    container = halves.upper();
                }
            }
            if (!container.equals(occupied)) {
                throw new IllegalStateException(
                        "Carve mismatch: expected " + occupied + " got " + container);
            }
        }

        private Optional<Ipv6Cidr> findContainer(Ipv6Cidr occupied) {
            for (int prefix = occupied.prefixLength(); prefix >= 0; prefix--) {
                for (Ipv6Cidr free : byPrefix.get(prefix)) {
                    if (free.contains(occupied)) {
                        return Optional.of(free);
                    }
                }
            }
            return Optional.empty();
        }

        void insertAndCoalesce(Ipv6Cidr block) {
            Ipv6Cidr current = block;
            while (current.prefixLength() > 0) {
                Ipv6Cidr buddy = current.buddy();
                TreeSet<Ipv6Cidr> set = byPrefix.get(current.prefixLength());
                if (!set.contains(buddy)) {
                    break;
                }
                set.remove(buddy);
                current = current.parent();
            }
            byPrefix.get(current.prefixLength()).add(current);
        }

        private void remove(Ipv6Cidr block) {
            if (!byPrefix.get(block.prefixLength()).remove(block)) {
                throw new IllegalStateException("Free block not found: " + block);
            }
        }

        List<Ipv6Cidr> snapshot() {
            List<Ipv6Cidr> all = new ArrayList<>();
            for (TreeSet<Ipv6Cidr> set : byPrefix) {
                all.addAll(set);
            }
            all.sort(Comparator.naturalOrder());
            return List.copyOf(all);
        }

        BigInteger freeAddressCount() {
            BigInteger sum = BigInteger.ZERO;
            for (TreeSet<Ipv6Cidr> set : byPrefix) {
                for (Ipv6Cidr block : set) {
                    sum = sum.add(block.addressCount());
                }
            }
            return sum;
        }
    }
}
