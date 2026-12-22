/* Copyright (C) 2002 Univ. of Massachusetts Amherst, Computer Science Dept.
   This file is part of "MALLET" (MAchine Learning for LanguagE Toolkit).
   http://www.cs.umass.edu/~mccallum/mallet
   This software is provided under the terms of the Common Public License,
   version 1.0, as published by http://www.opensource.org.  For further
   information, see the file `LICENSE' included with this distribution. */

package cc.mallet.util;

import com.google.errorprone.annotations.Var;

/**
 *  A {@link Randoms} that produces the identical stream of numbers,
 *   but without thread synchronization.
 *  <p>
 *  {@link java.util.Random} keeps its state in an <code>AtomicLong</code> that
 *   it advances with a compare-and-set, and {@link Randoms#nextUniform} is
 *   additionally <code>synchronized</code>. Gibbs samplers give each worker
 *   thread its own generator, so both costs are pure overhead paid once per
 *   token per iteration.
 *  <p>
 *  This class overrides {@link #next(int)} and {@link #nextUniform()} to run the
 *   linear congruential recurrence specified by <code>java.util.Random</code>
 *   on a plain <code>long</code>. For a given seed the sequence is bit-for-bit
 *   identical to <code>Randoms</code>.
 *  <p>
 *  <b>Not thread safe.</b> Use one instance per thread.
 */
public class FastRandoms extends Randoms {

    private static final long MULTIPLIER = 0x5DEECE66DL;
    private static final long ADDEND = 0xBL;
    private static final long MASK = (1L << 48) - 1;

    // No initializer: the superclass constructor calls setSeed() before
    //  this class's field initializers would run, and an initializer
    //  would then overwrite the seeded value.
    private long state;

    public FastRandoms (int seed) {
        super(seed);
    }

    public FastRandoms () {
        super();
    }

    /** Seed from a full 64-bit value. */
    public FastRandoms (long seed) {
        super(0);
        setSeed(seed);
    }

    /** Matches the (private) initial scramble in java.util.Random. */
    @Override
    public void setSeed (long seed) {
        this.state = (seed ^ MULTIPLIER) & MASK;
        // Keep the superclass state consistent and clear any cached Gaussian.
        super.setSeed(seed);
    }

    /** The java.util.Random recurrence, without the compare-and-set. */
    @Override
    protected int next (int bits) {
        state = (state * MULTIPLIER + ADDEND) & MASK;
        return (int) (state >>> (48 - bits));
    }

    /** Same as {@link Randoms#nextUniform()}, but not synchronized. */
    @Override
    public double nextUniform () {
        long l = ((long) (next(26)) << 27) + next(27);
        return l / (double) (1L << 53);
    }

    /**
     *  Derive a seed for one of several parallel streams (for example, one per
     *   worker thread) from a single user-supplied seed. The result is a
     *   deterministic function of both arguments. A SplitMix64-style finalizer
     *   is used rather than <code>base + stream</code> because adjacent seeds
     *   of a linear congruential generator produce correlated sequences.
     */
    public static long streamSeed (long base, long stream) {
        @Var
        long z = base * 0x9E3779B97F4A7C15L + stream;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private static final long serialVersionUID = 1;
}
