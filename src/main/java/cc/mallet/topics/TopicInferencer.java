package cc.mallet.topics;

import cc.mallet.types.*;
import cc.mallet.util.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.io.*;

public class TopicInferencer implements Serializable {

    protected int numTopics; 

    // These values are used to encode type/topic counts as
    //  count/topic pairs in a single int.
    protected int topicMask;
    protected int topicBits;
    
    protected int numTypes;
    
    protected double[] alpha;
    protected double beta;
    protected double betaSum;
    
    protected int[][] typeTopicCounts;
    protected int[] tokensPerTopic;
    
    protected Alphabet alphabet;
    
    protected Randoms random = null;
    
    protected double smoothingOnlyMass = 0.0;
    protected double[] cachedCoefficients;

    // Not serialized; a deserialized inferencer uses one thread.
    protected transient int numThreads = 1;
    private transient Scratch sequentialScratch;
    
    public TopicInferencer (int[][] typeTopicCounts, int[] tokensPerTopic, Alphabet alphabet,
                            double[] alpha, double beta, double betaSum) {

        this.tokensPerTopic = tokensPerTopic;
        this.typeTopicCounts = typeTopicCounts;

        this.alphabet = alphabet;

        numTopics = tokensPerTopic.length;
        numTypes = typeTopicCounts.length;
        
        if (Integer.bitCount(numTopics) == 1) {
            // exact power of 2
            topicMask = numTopics - 1;
            topicBits = Integer.bitCount(topicMask);
        }
        else {
            // otherwise add an extra bit
            topicMask = Integer.highestOneBit(numTopics) * 2 - 1;
            topicBits = Integer.bitCount(topicMask);
        }

        this.alpha = alpha;
        this.beta = beta;
        this.betaSum = betaSum;

        cachedCoefficients = new double[numTopics];
        
        for (int topic=0; topic < numTopics; topic++) {
            smoothingOnlyMass += alpha[topic] * beta / (tokensPerTopic[topic] + betaSum);
            cachedCoefficients[topic] =  alpha[topic] / (tokensPerTopic[topic] + betaSum);
        }

        random = new Randoms();
    }
    
    public TopicInferencer() {}

    public void setRandomSeed(int seed) {
        random = new Randoms(seed);
    }

    /** The number of threads used by {@link #writeInferredDistributions}. */
    public void setNumThreads(int threads) {
        this.numThreads = Math.max(1, threads);
    }

    /**
     *  Working memory for sampling one document. Keeping it out of the
     *   inferencer's fields allows documents to be sampled concurrently,
     *   with one Scratch per thread.
     */
    protected static class Scratch {
        final double[] cachedCoefficients;
        final int[] localTopicCounts;
        final int[] localTopicIndex;
        final double[] topicTermScores;
        /** Per-document prior, for subclasses whose prior depends on the document. */
        final double[] documentAlpha;
        int[] topics = new int[256];

        Scratch(int numTopics) {
            cachedCoefficients = new double[numTopics];
            localTopicCounts = new int[numTopics];
            localTopicIndex = new int[numTopics];
            topicTermScores = new double[numTopics];
            documentAlpha = new double[numTopics];
        }

        int[] topics(int docLength) {
            if (topics.length < docLength) {
                topics = new int[Math.max(docLength, 2 * topics.length)];
            }
            return topics;
        }
    }

    /**
     *  The Dirichlet prior over topics for this instance. The default is the
     *   trained alpha. Subclasses with document-specific priors should write
     *   into <code>scratch.documentAlpha</code> and return it, rather than
     *   modifying shared fields.
     */
    protected double[] getAlpha(Instance instance, Scratch scratch) {
        return alpha;
    }

    /**
     *  Use Gibbs sampling to infer a topic distribution.
     *  Topics are initialized to the (or a) most probable topic
     *   for each token. Using zero iterations returns exactly this
     *   initial topic distribution.<p/>
     *  This code does not adjust type-topic counts: P(w|t) is clamped.<p/>
     *  This method uses the inferencer's shared random number generator and
     *   is not safe to call from more than one thread at a time. See
     *   {@link #getSampledDistribution(Instance, int, int, int, Randoms)}.
     */
    public double[] getSampledDistribution(Instance instance, int numIterations,
                                           int thinning, int burnIn) {
        if (sequentialScratch == null) {
            sequentialScratch = new Scratch(numTopics);
        }
        return getSampledDistribution(instance, numIterations, thinning, burnIn,
                                      random, sequentialScratch);
    }

    /**
     *  As {@link #getSampledDistribution(Instance, int, int, int)}, but drawing
     *   from the given generator. Concurrent calls are safe as long as each
     *   uses its own generator.
     */
    public double[] getSampledDistribution(Instance instance, int numIterations,
                                           int thinning, int burnIn, Randoms generator) {
        return getSampledDistribution(instance, numIterations, thinning, burnIn,
                                      generator, new Scratch(numTopics));
    }

    protected double[] getSampledDistribution(Instance instance, int numIterations,
                                              int thinning, int burnIn,
                                              Randoms generator, Scratch scratch) {

        double[] alpha = getAlpha(instance, scratch);
        double[] cachedCoefficients = scratch.cachedCoefficients;
        int[] localTopicCounts = scratch.localTopicCounts;
        int[] localTopicIndex = scratch.localTopicIndex;
        double[] topicTermScores = scratch.topicTermScores;

        FeatureSequence tokens = (FeatureSequence) instance.getData();
        int docLength = tokens.size();
        int[] topics = scratch.topics(docLength);

        // Initialize the smoothing-only bucket and coefficients. The
        //  denominator is clamped, so the smoothing-only mass does not
        //  change while sampling.
        double smoothingOnlyMass = 0.0;
        for (int topic=0; topic < numTopics; topic++) {
            smoothingOnlyMass += alpha[topic] * beta / (tokensPerTopic[topic] + betaSum);
            cachedCoefficients[topic] =  alpha[topic] / (tokensPerTopic[topic] + betaSum);
        }

        Arrays.fill(localTopicCounts, 0);
        Arrays.fill(topics, 0, docLength, 0);

        int type;
        int[] currentTypeTopicCounts;

        // Initialize all positions to the most common topic
        //  for that type.

        for (int position = 0; position < docLength; position++) {
            type = tokens.getIndexAtPosition(position);

            // Ignore out of vocabulary terms
            if (type < numTypes && typeTopicCounts[type].length != 0) {

                currentTypeTopicCounts = typeTopicCounts[type];

                // This value should be a topic such that
                //  no other topic has more tokens of this type
                //  assigned to it. If for some reason there were
                //  no tokens of this type in the training data, it
                //  will default to topic 0, which is no worse than
                //  random initialization.
                topics[position] =
                    currentTypeTopicCounts[0] & topicMask;

                localTopicCounts[topics[position]]++;
            }
        }

        // Build an array that densely lists the topics that have non-zero counts.
        int denseIndex = 0;
        for (int topic = 0; topic < numTopics; topic++) {
            if (localTopicCounts[topic] != 0) {
                localTopicIndex[denseIndex] = topic;
                denseIndex++;
            }
        }

        // Record the total number of non-zero topics
        int nonZeroTopics = denseIndex;

        //      Initialize the topic count/beta sampling bucket
        double topicBetaMass = 0.0;

        // Initialize cached coefficients and the topic/beta normalizing constant.

        for (denseIndex = 0; denseIndex < nonZeroTopics; denseIndex++) {
            int topic = localTopicIndex[denseIndex];
            int n = localTopicCounts[topic];

            //  initialize the normalization constant for the (B * n_{t|d}) term
            topicBetaMass += beta * n / (tokensPerTopic[topic] + betaSum);

            //  update the coefficients for the non-zero topics
            cachedCoefficients[topic] = (alpha[topic] + n) / (tokensPerTopic[topic] + betaSum);
        }

        double topicTermMass = 0.0;
        int i;
        double score;

        int oldTopic, newTopic;

        double[] result = new double[numTopics];
        double sum = 0.0;

        for (int iteration = 1; iteration <= numIterations; iteration++) {

            //  Iterate over the positions (words) in the document
            for (int position = 0; position < docLength; position++) {
                type = tokens.getIndexAtPosition(position);

                // ignore out-of-vocabulary terms
                if (type >= numTypes || typeTopicCounts[type].length == 0) { continue; }

                oldTopic = topics[position];
                currentTypeTopicCounts = typeTopicCounts[type];

                // Prepare to sample by adjusting existing counts.
                // Note that we do not need to change the smoothing-only
                //  mass since the denominator is clamped.

                topicBetaMass -= beta * localTopicCounts[oldTopic] /
                    (tokensPerTopic[oldTopic] + betaSum);

                // Decrement the local doc/topic counts

                localTopicCounts[oldTopic]--;

                // Maintain the dense index, if we are deleting
                //  the old topic
                if (localTopicCounts[oldTopic] == 0) {

                    // First get to the dense location associated with
                    //  the old topic.

                    denseIndex = 0;

                    // We know it's in there somewhere, so we don't
                    //  need bounds checking.
                    while (localTopicIndex[denseIndex] != oldTopic) {
                        denseIndex++;
                    }

                    // shift all remaining dense indices to the left.
                    while (denseIndex < nonZeroTopics) {
                        if (denseIndex < localTopicIndex.length - 1) {
                        localTopicIndex[denseIndex] =
                            localTopicIndex[denseIndex + 1];
                        }
                        denseIndex++;
                    }

                    nonZeroTopics --;
                } // finished maintaining local topic index

                topicBetaMass += beta * localTopicCounts[oldTopic] /
                    (tokensPerTopic[oldTopic] + betaSum);

                // Reset the cached coefficient for this topic
                cachedCoefficients[oldTopic] =
                    (alpha[oldTopic] + localTopicCounts[oldTopic]) /
                    (tokensPerTopic[oldTopic] + betaSum);

                int index = 0;
                int currentTopic, currentValue;

                topicTermMass = 0.0;

                while (index < currentTypeTopicCounts.length &&
                       currentTypeTopicCounts[index] > 0) {
                    currentTopic = currentTypeTopicCounts[index] & topicMask;
                    currentValue = currentTypeTopicCounts[index] >> topicBits;

                    score =
                        cachedCoefficients[currentTopic] * currentValue;
                    topicTermMass += score;
                    topicTermScores[index] = score;

                    index++;
                }

                int numScores = index;

                double sample = generator.nextUniform() * (smoothingOnlyMass + topicBetaMass + topicTermMass);

                //  Make sure it actually gets set
                newTopic = -1;

                if (sample < topicTermMass) {

                    // Subtracting the scores one by one can round differently
                    //  than summing them, so do not walk past the last score.
                    //  Always take at least the first score, in case sample is 0.
                    i = 0;
                    sample -= topicTermScores[0];
                    while (sample > 0 && i < numScores - 1) {
                        i++;
                        sample -= topicTermScores[i];
                    }

                    newTopic = currentTypeTopicCounts[i] & topicMask;
                }
                else {
                    sample -= topicTermMass;

                    if (sample < topicBetaMass) {

                        sample /= beta;

                        for (denseIndex = 0; denseIndex < nonZeroTopics; denseIndex++) {
                            int topic = localTopicIndex[denseIndex];

                            sample -= localTopicCounts[topic] /
                                (tokensPerTopic[topic] + betaSum);

                            if (sample <= 0.0) {
                                newTopic = topic;
                                break;
                            }
                        }

                        // Rounding error: the draw belongs to the last topic.
                        if (newTopic == -1 && nonZeroTopics > 0) {
                            newTopic = localTopicIndex[nonZeroTopics - 1];
                        }

                    }
                    else {
                        sample -= topicBetaMass;

                        sample /= beta;

                        newTopic = 0;
                        sample -= alpha[newTopic] /
                            (tokensPerTopic[newTopic] + betaSum);

                        // The sum of the terms can differ from smoothingOnlyMass
                        //  in the last bits, so do not walk past the last topic.
                        while (sample > 0.0 && newTopic < numTopics - 1) {
                            newTopic++;
                            sample -= alpha[newTopic] /
                                (tokensPerTopic[newTopic] + betaSum);
                        }

                    }

                }

                if (newTopic == -1) {
                    // Only reachable if all three buckets are empty.
                    newTopic = oldTopic;
                }

                topics[position] = newTopic;

                topicBetaMass -= beta * localTopicCounts[newTopic] /
                    (tokensPerTopic[newTopic] + betaSum);

                localTopicCounts[newTopic]++;

                // If this is a new topic for this document, add the topic to the dense index.
                if (localTopicCounts[newTopic] == 1) {

                    // First find the point where we should insert the new topic by going to
                    //  the end (which is the only reason we're keeping track of the number of non-zero
                    //  topics) and working backwards

                    denseIndex = nonZeroTopics;

                    while (denseIndex > 0 &&
                           localTopicIndex[denseIndex - 1] > newTopic) {

                        localTopicIndex[denseIndex] =
                            localTopicIndex[denseIndex - 1];
                        denseIndex--;
                    }

                    localTopicIndex[denseIndex] = newTopic;
                    nonZeroTopics++;
                }

                //  update the coefficients for the non-zero topics
                cachedCoefficients[newTopic] =
                    (alpha[newTopic] + localTopicCounts[newTopic]) /
                    (tokensPerTopic[newTopic] + betaSum);

                topicBetaMass += beta * localTopicCounts[newTopic] /
                    (tokensPerTopic[newTopic] + betaSum);

            }

            if (iteration > burnIn &&
                (iteration - burnIn) % thinning == 0) {

                // Save a sample
                for (int topic=0; topic < numTopics; topic++) {
                    result[topic] += alpha[topic] + localTopicCounts[topic];
                    sum += alpha[topic] + localTopicCounts[topic];
                }
            }
        }

        if (sum == 0.0) {
            // Save at least one sample
            for (int topic=0; topic < numTopics; topic++) {
                result[topic] = alpha[topic] + localTopicCounts[topic];
                sum += result[topic];
            }
        }

        // Normalize
        for (int topic=0; topic < numTopics; topic++) {
            result[topic] /= sum;
        }

        return result;
    }

    /**
     *  Infer topics for the provided instances and
     *   write distributions to the provided file.
     *  <p>
     *  Each document is sampled with its own generator, seeded from a single
     *   draw from this inferencer's generator and the document's position.
     *   Output is therefore reproducible after {@link #setRandomSeed}, and does
     *   not depend on the number of threads (see {@link #setNumThreads}).
     *
     *  @param instances
     *  @param distributionsFile
     *  @param numIterations The total number of iterations of sampling per document
     *  @param thinning      The number of iterations between saved samples
     *  @param burnIn        The number of iterations before the first saved sample
     *  @param threshold     The minimum proportion of a given topic that will be written
     *  @param max           The total number of topics to report per document]
     */
    public void writeInferredDistributions(InstanceList instances,
                                           File distributionsFile,
                                           int numIterations, int thinning, int burnIn,
                                           double threshold, int max) throws IOException {

        PrintWriter out = new PrintWriter(new BufferedWriter(new FileWriter(distributionsFile), 1 << 16));

        out.print ("#doc name topic proportion ...\n");

        IDSorter[] sortedTopics = new IDSorter[ numTopics ];
        for (int topic = 0; topic < numTopics; topic++) {
            // Initialize the sorters with dummy values
            sortedTopics[topic] = new IDSorter(topic, topic);
        }

        if (max < 0 || max > numTopics) {
            max = numTopics;
        }

        long baseSeed = random.nextLong();
        int threads = Math.max(1, Math.min(numThreads, instances.size()));
        int numDocs = instances.size();

        // Sample documents in blocks so that memory use does not grow with
        //  the size of the collection.
        int blockSize = Math.max(1024, 64 * threads);
        double[][] distributions = new double[Math.min(blockSize, Math.max(1, numDocs))][];
        Scratch[] scratches = new Scratch[threads];
        for (int t = 0; t < threads; t++) {
            scratches[t] = new Scratch(numTopics);
        }

        ExecutorService executor = threads > 1 ? Executors.newFixedThreadPool(threads) : null;
        StringBuilder builder = new StringBuilder();

        try {
            for (int blockStart = 0; blockStart < numDocs; blockStart += blockSize) {
                int blockEnd = Math.min(numDocs, blockStart + blockSize);

                if (executor == null) {
                    sampleBlock(instances, blockStart, blockEnd, 0, 1, baseSeed,
                                numIterations, thinning, burnIn, scratches[0], distributions);
                }
                else {
                    List<Callable<Void>> tasks = new ArrayList<Callable<Void>>();
                    for (int t = 0; t < threads; t++) {
                        final int offset = t;
                        final int stride = threads;
                        final int start = blockStart;
                        final int end = blockEnd;
                        final Scratch scratch = scratches[t];
                        tasks.add(() -> {
                            sampleBlock(instances, start, end, offset, stride, baseSeed,
                                        numIterations, thinning, burnIn, scratch, distributions);
                            return null;
                        });
                    }
                    try {
                        for (Future<Void> future: executor.invokeAll(tasks)) {
                            future.get();
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException("Topic inference was interrupted", e);
                    } catch (ExecutionException e) {
                        throw new IOException("Topic inference failed", e.getCause());
                    }
                }

                for (int doc = blockStart; doc < blockEnd; doc++) {
                    Instance instance = instances.get(doc);
                    double[] topicDistribution = distributions[doc - blockStart];

                    builder.setLength(0);
                    builder.append(doc);
                    builder.append("\t");

                    if (instance.getName() != null) {
                        builder.append(instance.getName());
                    }
                    else {
                        builder.append("no-name");
                    }

                    if (threshold > 0.0) {
                        for (int topic = 0; topic < numTopics; topic++) {
                            sortedTopics[topic].set(topic, topicDistribution[topic]);
                        }
                        Arrays.sort(sortedTopics);

                        for (int i = 0; i < max; i++) {
                            if (sortedTopics[i].getWeight() < threshold) { break; }

                            builder.append("\t" + sortedTopics[i].getID() +
                                           "\t" + sortedTopics[i].getWeight());
                        }
                    }
                    else {
                        for (int topic = 0; topic < numTopics; topic++) {
                            builder.append("\t" + topicDistribution[topic]);
                        }
                    }
                    out.println(builder);
                }
            }
        }
        finally {
            if (executor != null) {
                executor.shutdownNow();
            }
            out.close();
        }
    }

    /** Sample documents <code>start + offset, start + offset + stride, ...</code> below <code>end</code>. */
    private void sampleBlock(InstanceList instances, int start, int end, int offset, int stride,
                             long baseSeed, int numIterations, int thinning, int burnIn,
                             Scratch scratch, double[][] distributions) {
        for (int doc = start + offset; doc < end; doc += stride) {
            Randoms generator = new FastRandoms(FastRandoms.streamSeed(baseSeed, doc));
            distributions[doc - start] =
                getSampledDistribution(instances.get(doc), numIterations, thinning, burnIn,
                                       generator, scratch);
        }
    }

    // Serialization

    private static final long serialVersionUID = 1;
    private static final int CURRENT_SERIAL_VERSION = 0;
    private static final int NULL_INTEGER = -1;

    private void writeObject (ObjectOutputStream out) throws IOException {
        out.writeInt (CURRENT_SERIAL_VERSION);

        out.writeObject(alphabet);

        out.writeInt(numTopics);

        out.writeInt(topicMask);
        out.writeInt(topicBits);

        out.writeInt(numTypes);

        out.writeObject(alpha);
        out.writeDouble(beta);
        out.writeDouble(betaSum);

        out.writeObject(typeTopicCounts);
        out.writeObject(tokensPerTopic);

        out.writeObject(random);

        out.writeDouble(smoothingOnlyMass);
        out.writeObject(cachedCoefficients);
    }

    private void readObject (ObjectInputStream in) throws IOException, ClassNotFoundException {

        int version = in.readInt ();

        alphabet = (Alphabet) in.readObject();

        numTopics = in.readInt();

        topicMask = in.readInt();
        topicBits = in.readInt();

        numTypes = in.readInt();

        alpha = (double[]) in.readObject();
        beta = in.readDouble();
        betaSum = in.readDouble();

        typeTopicCounts = (int[][]) in.readObject();
        tokensPerTopic = (int[]) in.readObject();

        random = (Randoms) in.readObject();

        smoothingOnlyMass = in.readDouble();
        cachedCoefficients = (double[]) in.readObject();
    }

    public static TopicInferencer read (File f) throws Exception {

        TopicInferencer inferencer = null;

        ObjectInputStream ois = new ObjectInputStream (new FileInputStream(f));
        inferencer = (TopicInferencer) ois.readObject();
        ois.close();

        return inferencer;
    }
        
}