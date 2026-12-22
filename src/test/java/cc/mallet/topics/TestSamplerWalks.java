/* Copyright (C) 2002 Univ. of Massachusetts Amherst, Computer Science Dept.
   This file is part of "MALLET" (MAchine Learning for LanguagE Toolkit).
   http://www.cs.umass.edu/~mccallum/mallet
   This software is provided under the terms of the Common Public License,
   version 1.0, as published by http://www.opensource.org.  For further
   information, see the file `LICENSE' included with this distribution. */

package cc.mallet.topics;

import java.util.ArrayList;

import org.junit.Test;
import static org.junit.Assert.*;

import cc.mallet.pipe.CharSequence2TokenSequence;
import cc.mallet.pipe.Pipe;
import cc.mallet.pipe.SerialPipes;
import cc.mallet.pipe.TokenSequence2FeatureSequence;
import cc.mallet.pipe.TokenSequenceLowercase;
import cc.mallet.pipe.iterator.StringArrayIterator;
import cc.mallet.types.InstanceList;
import cc.mallet.util.Randoms;

/**
 * Each sampler chooses a topic by drawing u in [0, 1) and walking down a
 * list of scores until u * total is used up. These tests feed the samplers
 * the extreme draws u = 0 and u = 1 - 2^-53, which used to leave the walk
 * index at -1 or past the end of the scores.
 */
public class TestSamplerWalks {

    /** Mostly ordinary draws, with regular draws at both ends of [0, 1). */
    static class EdgeRandoms extends Randoms {
        private int calls = 0;

        EdgeRandoms(int seed) {
            super(seed);
        }

        @Override
        public synchronized double nextUniform() {
            calls++;
            if (calls % 7 == 0) {
                return 0.0;
            }
            if (calls % 11 == 0) {
                return 1.0 - Math.ulp(1.0) / 2;
            }
            return super.nextUniform();
        }

        private static final long serialVersionUID = 1;
    }

    private static InstanceList buildCorpus() {
        ArrayList<Pipe> pipes = new ArrayList<Pipe>();
        pipes.add(new CharSequence2TokenSequence());
        pipes.add(new TokenSequenceLowercase());
        pipes.add(new TokenSequence2FeatureSequence());

        InstanceList instances = new InstanceList(new SerialPipes(pipes));
        instances.addThruPipe(new StringArrayIterator(TestParallelTopicModelRegression.DOCUMENTS));
        return instances;
    }

    private static void assertTotal(int[] tokensPerTopic, long expected) {
        long total = 0;
        for (int count : tokensPerTopic) {
            assertTrue(count >= 0);
            total += count;
        }
        assertEquals(expected, total);
    }

    @Test
    public void workerCallable() throws Exception {
        ParallelTopicModel model = new ParallelTopicModel(4, 4.0, 0.01);
        model.setRandomSeed(3);
        model.addInstances(buildCorpus());

        WorkerCallable worker = new WorkerCallable(model.numTopics, model.alpha, model.alphaSum, model.beta,
                                                   new EdgeRandoms(3), model.data,
                                                   model.typeTopicCounts, model.tokensPerTopic,
                                                   0, model.data.size());
        worker.makeOnlyThread();
        for (int iteration = 0; iteration < 30; iteration++) {
            worker.call();
        }
        assertTotal(model.tokensPerTopic, model.totalTokens);
    }

    @Test
    public void workerRunnable() {
        ParallelTopicModel model = new ParallelTopicModel(4, 4.0, 0.01);
        model.setRandomSeed(3);
        model.addInstances(buildCorpus());

        WorkerRunnable worker = new WorkerRunnable(model.numTopics, model.alpha, model.alphaSum, model.beta,
                                                   new EdgeRandoms(3), model.data,
                                                   model.typeTopicCounts, model.tokensPerTopic,
                                                   0, model.data.size());
        worker.makeOnlyThread();
        for (int iteration = 0; iteration < 30; iteration++) {
            worker.run();
        }
        assertTotal(model.tokensPerTopic, model.totalTokens);
    }

    @Test
    public void marginalProbEstimator() {
        ParallelTopicModel model = new ParallelTopicModel(4, 4.0, 0.01);
        model.setRandomSeed(3);
        model.setNumIterations(30);
        model.setTopicDisplay(0, 0);
        model.printLogLikelihood = false;
        model.addInstances(buildCorpus());
        try {
            model.estimate();
        } catch (java.io.IOException e) {
            fail(e.toString());
        }

        MarginalProbEstimator estimator = model.getProbEstimator();
        estimator.setRandom(new EdgeRandoms(5));
        for (boolean resampling : new boolean[] { false, true }) {
            double logLikelihood = estimator.evaluateLeftToRight(buildCorpus(), 5, resampling, null);
            assertTrue(logLikelihood < 0.0 && !Double.isInfinite(logLikelihood));
        }
    }

    @Test
    public void simpleLDA() throws Exception {
        SimpleLDA lda = new SimpleLDA(4, 4.0, 0.01, new EdgeRandoms(3));
        lda.addInstances(buildCorpus());
        lda.sample(30);
        assertTotal(lda.tokensPerTopic, buildCorpus().stream().mapToInt(i ->
            ((cc.mallet.types.FeatureSequence) i.getData()).getLength()).sum());
    }

    @Test
    public void ldaHyper() throws Exception {
        LDAHyper lda = new LDAHyper(4, 4.0, 0.01, new EdgeRandoms(3));
        lda.setTopicDisplay(0, 0);
        lda.addInstances(buildCorpus());
        lda.estimate(30);
        assertTotal(lda.tokensPerTopic, buildCorpus().stream().mapToInt(i ->
            ((cc.mallet.types.FeatureSequence) i.getData()).getLength()).sum());
    }

    @Test
    public void polylingual() throws Exception {
        PolylingualTopicModel model = new PolylingualTopicModel(4, 4.0, new EdgeRandoms(3));
        model.setTopicDisplay(0, 0);
        model.setNumIterations(30);
        model.addInstances(new InstanceList[] { buildCorpus(), buildCorpus() });
        model.estimate();

        int expected = buildCorpus().stream().mapToInt(i ->
            ((cc.mallet.types.FeatureSequence) i.getData()).getLength()).sum();
        for (int[] tokensPerTopic : model.languageTokensPerTopic) {
            assertTotal(tokensPerTopic, expected);
        }
    }
}
