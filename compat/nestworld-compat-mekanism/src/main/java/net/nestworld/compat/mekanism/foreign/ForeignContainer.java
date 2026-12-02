package net.nestworld.compat.mekanism.foreign;

import java.math.BigInteger;

/** Duck interface (mixed into Mekanism containers): detector in-flight marker and ledger state. */
public interface ForeignContainer {
    /** the container's contents listener (owner resolution, fine-mode leaf) */
    Object nestworld$listener();

    Thread nestworld$busy();

    void nestworld$busy(Thread t);

    BigInteger nestworld$expected();

    void nestworld$expected(BigInteger v);

    String nestworld$kind();

    /** current stored amount in ledger units (energy: FloatingLong value * 10 000 + decimal) */
    BigInteger nestworld$amount();

    /** fine mode: the container's own leaf (used when its listener carries none) */
    FineLocks.Leaf nestworld$leaf();
}
