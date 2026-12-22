/* Copyright (C) 2002 Univ. of Massachusetts Amherst, Computer Science Dept.
   This file is part of "MALLET" (MAchine Learning for LanguagE Toolkit).
   http://www.cs.umass.edu/~mccallum/mallet
   This software is provided under the terms of the Common Public License,
   version 1.0, as published by http://www.opensource.org.  For further
   information, see the file `LICENSE' included with this distribution. */

package cc.mallet.topics;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Formatter;
import java.util.List;
import java.util.Locale;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

import cc.mallet.pipe.CharSequence2TokenSequence;
import cc.mallet.pipe.Pipe;
import cc.mallet.pipe.SerialPipes;
import cc.mallet.pipe.TargetStringToFeatures;
import cc.mallet.pipe.TokenSequence2FeatureSequence;
import cc.mallet.pipe.TokenSequenceLowercase;
import cc.mallet.types.FeatureSequence;
import cc.mallet.types.Instance;
import cc.mallet.types.InstanceList;
import cc.mallet.types.LabelSequence;

/**
 * Tests for multi-threaded determinism, state output, inference and DMR.
 */
public class TestTopicModelFixes {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private static final String[] DOCUMENTS = TestParallelTopicModelRegression.DOCUMENTS;

    private static InstanceList buildCorpus() {
        ArrayList<Pipe> pipes = new ArrayList<Pipe>();
        pipes.add(new CharSequence2TokenSequence());
        pipes.add(new TokenSequenceLowercase());
        pipes.add(new TokenSequence2FeatureSequence());

        InstanceList instances = new InstanceList(new SerialPipes(pipes));
        List<Instance> raw = new ArrayList<Instance>();
        for (int i = 0; i < DOCUMENTS.length; i++) {
            raw.add(new Instance(DOCUMENTS[i], null, "doc" + i, "source" + i));
        }
        instances.addThruPipe(raw.iterator());
        return instances;
    }

    private static ParallelTopicModel train(int threads, int seed, int optimizeInterval) throws Exception {
        ParallelTopicModel model = new ParallelTopicModel(4, 4.0, 0.01);
        model.setNumThreads(threads);
        model.setRandomSeed(seed);
        model.setOptimizeInterval(optimizeInterval);
        model.setBurninPeriod(10);
        model.addInstances(buildCorpus());
        model.setNumIterations(100);
        model.setTopicDisplay(0, 0);
        model.printLogLikelihood = false;
        model.estimate();
        return model;
    }

    @Test
    public void multiThreadedRunsAreDeterministic() throws Exception {
        for (int threads : new int[] { 2, 3 }) {
            ParallelTopicModel first = train(threads, 7, 20);
            ParallelTopicModel second = train(threads, 7, 20);
            assertEquals(first.modelLogLikelihood(), second.modelLogLikelihood(), 0.0);
            assertTrue(Arrays.deepEquals(first.getTypeTopicCounts(), second.getTypeTopicCounts()));
            assertArrayEquals(first.alpha, second.alpha, 0.0);
        }
    }

    @Test
    public void moreThreadsThanDocuments() throws Exception {
        ParallelTopicModel model = train(DOCUMENTS.length + 5, 7, 0);
        assertEquals(DOCUMENTS.length, model.numThreads);

        // Every token is still counted exactly once.
        int total = 0;
        for (int count : model.tokensPerTopic) {
            total += count;
        }
        assertEquals(model.totalTokens, total);
    }

    /** The format written by printState before it was rewritten for speed. */
    private static String formatterState(ParallelTopicModel model) {
        StringBuilder expected = new StringBuilder();
        for (int doc = 0; doc < model.data.size(); doc++) {
            FeatureSequence tokens = (FeatureSequence) model.data.get(doc).instance.getData();
            LabelSequence topics = model.data.get(doc).topicSequence;
            Object source = model.data.get(doc).instance.getSource();
            String sourceString = source == null ? "NA" : source.toString();
            Formatter output = new Formatter(new StringBuilder(), Locale.US);
            for (int pi = 0; pi < topics.getLength(); pi++) {
                int type = tokens.getIndexAtPosition(pi);
                output.format("%d %s %d %d %s %d\n", doc, sourceString, pi, type,
                              model.alphabet.lookupObject(type), topics.getIndexAtPosition(pi));
            }
            expected.append(output);
        }
        return expected.toString();
    }

    @Test
    public void printStateMatchesPreviousFormat() throws Exception {
        ParallelTopicModel model = train(1, 42, 0);

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bytes, false, "UTF-8");
        model.printState(out);
        out.flush();
        String state = bytes.toString("UTF-8");

        String body = state.substring(state.indexOf("#beta"));
        body = body.substring(body.indexOf('\n') + 1);
        assertEquals(formatterState(model), body);

        // The gzipped file round-trips into an equivalent model.
        File stateFile = folder.newFile("state.gz");
        model.printState(stateFile);
        ParallelTopicModel restored = new ParallelTopicModel(4, 4.0, 0.01);
        restored.addInstances(buildCorpus());
        restored.initializeFromState(stateFile);
        assertTrue(Arrays.deepEquals(model.getTypeTopicCounts(), restored.getTypeTopicCounts()));
    }

    private static String infer(TopicInferencer inferencer, InstanceList instances, int threads,
                                File output) throws Exception {
        inferencer.setRandomSeed(11);
        inferencer.setNumThreads(threads);
        inferencer.writeInferredDistributions(instances, output, 50, 5, 10, 0.0, -1);
        return new String(Files.readAllBytes(output.toPath()), "UTF-8");
    }

    @Test
    public void inferenceDoesNotDependOnThreadCount() throws Exception {
        ParallelTopicModel model = train(1, 42, 0);
        TopicInferencer inferencer = model.getInferencer();
        InstanceList instances = buildCorpus();

        String one = infer(inferencer, instances, 1, folder.newFile("one.txt"));
        String again = infer(inferencer, instances, 1, folder.newFile("again.txt"));
        String four = infer(inferencer, instances, 4, folder.newFile("four.txt"));

        assertEquals(one, again);
        assertEquals(one, four);
        assertEquals(DOCUMENTS.length + 1, one.split("\n").length);
    }

    @Test
    public void inferencerIsReentrant() throws Exception {
        ParallelTopicModel model = train(1, 42, 0);
        TopicInferencer inferencer = model.getInferencer();
        InstanceList instances = buildCorpus();

        double[][] sequential = new double[instances.size()][];
        for (int doc = 0; doc < instances.size(); doc++) {
            sequential[doc] = inferencer.getSampledDistribution(instances.get(doc), 50, 5, 10,
                                                                new cc.mallet.util.Randoms(doc));
        }

        double[][] concurrent = new double[instances.size()][];
        Thread[] threads = new Thread[4];
        for (int t = 0; t < threads.length; t++) {
            final int offset = t;
            threads[t] = new Thread(() -> {
                for (int doc = offset; doc < instances.size(); doc += threads.length) {
                    concurrent[doc] = inferencer.getSampledDistribution(instances.get(doc), 50, 5, 10,
                                                                        new cc.mallet.util.Randoms(doc));
                }
            });
            threads[t].start();
        }
        for (Thread thread : threads) {
            thread.join();
        }

        for (int doc = 0; doc < instances.size(); doc++) {
            assertArrayEquals(sequential[doc], concurrent[doc], 0.0);
        }
    }

    @Test
    public void smoothingOnlyOverrunStaysInBounds() throws Exception {
        ParallelTopicModel model = new ParallelTopicModel(4, 4.0, 0.01);
        model.setRandomSeed(3);
        model.addInstances(buildCorpus());

        // Exaggerate the drift of the running smoothing-only sum, so that many
        //  draws land past the end of the smoothing-only walk.
        WorkerCallable worker = new WorkerCallable(model.numTopics, model.alpha, model.alphaSum, model.beta,
                                                   new cc.mallet.util.Randoms(3), model.data,
                                                   model.typeTopicCounts, model.tokensPerTopic,
                                                   0, model.data.size()) {
            @Override
            protected double exactSmoothingOnlyMass() {
                return 1000.0 * super.exactSmoothingOnlyMass();
            }
        };
        worker.makeOnlyThread();
        for (int iteration = 0; iteration < 20; iteration++) {
            worker.call();
        }

        int total = 0;
        for (int count : model.tokensPerTopic) {
            assertTrue(count >= 0);
            total += count;
        }
        assertEquals(model.totalTokens, total);
    }

    private static InstanceList buildDMRCorpus() {
        ArrayList<Pipe> pipes = new ArrayList<Pipe>();
        pipes.add(new TargetStringToFeatures());
        pipes.add(new CharSequence2TokenSequence());
        pipes.add(new TokenSequenceLowercase());
        pipes.add(new TokenSequence2FeatureSequence());

        InstanceList instances = new InstanceList(new SerialPipes(pipes));
        String[] groups = { "animals", "food", "music" };
        List<Instance> raw = new ArrayList<Instance>();
        for (int i = 0; i < DOCUMENTS.length; i++) {
            raw.add(new Instance(DOCUMENTS[i], groups[i % 3], "doc" + i, null));
        }
        instances.addThruPipe(raw.iterator());
        return instances;
    }

    @Test
    public void dmrTrainsAndInfers() throws Exception {
        for (int threads : new int[] { 1, 2 }) {
            DMRTopicModel model = new DMRTopicModel(4);
            model.setRandomSeed(5);
            model.setNumThreads(threads);
            model.setTopicDisplay(0, 0);
            model.printLogLikelihood = false;
            model.addInstances(buildDMRCorpus());
            model.setNumIterations(60);
            model.setOptimizeInterval(20);
            model.setBurninPeriod(20);
            model.estimate();

            int total = 0;
            for (int count : model.tokensPerTopic) {
                total += count;
            }
            assertEquals(model.totalTokens, total);

            DMRInferencer inferencer = model.getInferencer();
            InstanceList instances = buildDMRCorpus();
            String one = infer(inferencer, instances, 1, folder.newFile("dmr1-" + threads + ".txt"));
            String three = infer(inferencer, instances, 3, folder.newFile("dmr3-" + threads + ".txt"));
            assertEquals(one, three);

            double[] distribution = inferencer.getSampledDistribution(instances.get(0), 20, 5, 5);
            double sum = 0.0;
            for (double p : distribution) {
                assertTrue(p > 0.0);
                sum += p;
            }
            assertEquals(1.0, sum, 1e-9);
        }
    }
}
