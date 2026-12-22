/* Copyright (C) 2002 Univ. of Massachusetts Amherst, Computer Science Dept.
   This file is part of "MALLET" (MAchine Learning for LanguagE Toolkit).
   http://www.cs.umass.edu/~mccallum/mallet
   This software is provided under the terms of the Common Public License,
   version 1.0, as published by http://www.opensource.org.  For further
   information, see the file `LICENSE' included with this distribution. */

package cc.mallet.util;

import org.junit.Test;
import static org.junit.Assert.*;

public class TestFastRandoms {

    private static final int[] SEEDS = { 0, 1, 42, -1, Integer.MAX_VALUE, Integer.MIN_VALUE };

    @Test
    public void uniformStreamMatchesRandoms() {
        for (int seed : SEEDS) {
            Randoms reference = new Randoms(seed);
            FastRandoms fast = new FastRandoms(seed);
            for (int i = 0; i < 100000; i++) {
                assertEquals("seed " + seed + " draw " + i,
                             Double.doubleToRawLongBits(reference.nextUniform()),
                             Double.doubleToRawLongBits(fast.nextUniform()));
            }
        }
    }

    @Test
    public void otherMethodsMatchRandoms() {
        for (int seed : SEEDS) {
            Randoms reference = new Randoms(seed);
            FastRandoms fast = new FastRandoms(seed);
            for (int i = 0; i < 10000; i++) {
                assertEquals(reference.nextInt(), fast.nextInt());
                assertEquals(reference.nextInt(17), fast.nextInt(17));
                assertEquals(reference.nextLong(), fast.nextLong());
                assertEquals(reference.nextBoolean(), fast.nextBoolean());
                assertEquals(Double.doubleToRawLongBits(reference.nextDouble()),
                             Double.doubleToRawLongBits(fast.nextDouble()));
                assertEquals(Double.doubleToRawLongBits(reference.nextGaussian()),
                             Double.doubleToRawLongBits(fast.nextGaussian()));
                assertEquals(Double.doubleToRawLongBits(reference.nextGamma(0.5)),
                             Double.doubleToRawLongBits(fast.nextGamma(0.5)));
            }
        }
    }

    @Test
    public void reseedingMatchesRandoms() {
        Randoms reference = new Randoms(3);
        FastRandoms fast = new FastRandoms(3);
        reference.nextGaussian();
        fast.nextGaussian();
        reference.setSeed(99);
        fast.setSeed(99);
        for (int i = 0; i < 1000; i++) {
            assertEquals(Double.doubleToRawLongBits(reference.nextGaussian()),
                         Double.doubleToRawLongBits(fast.nextGaussian()));
        }
    }

    @Test
    public void longSeedMatchesJavaRandom() {
        long seed = FastRandoms.streamSeed(42, 3);
        java.util.Random reference = new java.util.Random(seed);
        FastRandoms fast = new FastRandoms(seed);
        for (int i = 0; i < 1000; i++) {
            assertEquals(reference.nextLong(), fast.nextLong());
        }
    }

    @Test
    public void streamSeedsAreDeterministicAndDistinct() {
        assertEquals(FastRandoms.streamSeed(42, 0), FastRandoms.streamSeed(42, 0));
        java.util.HashSet<Long> seen = new java.util.HashSet<Long>();
        for (int base = 0; base < 10; base++) {
            for (int stream = 0; stream < 100; stream++) {
                assertTrue(seen.add(FastRandoms.streamSeed(base, stream)));
            }
        }
    }
}
