package net.nestworld.compat.ae2.glue;

/** 0.10.11 BUSY-SKIP: a provider whose {@code isBusy()} reads only its send list exposes that list's version (-1 = unknown). */
public interface BusyVersioned {
    long nw$busyVersion();
}
