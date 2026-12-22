# Changelog

## [Unreleased]

Changes prompted by the review in [#219](https://github.com/mimno/Mallet/issues/219) (thanks @simon-dedeo).

### Added
- `infer-topics --num-threads N`: documents are sampled in parallel. Each document now gets its own random stream derived from the seed and its position, so output is reproducible with `--random-seed` and identical for any number of threads. Inferred proportions differ from earlier versions for the same seed, within ordinary seed-to-seed variation.
- `TopicInferencer.getSampledDistribution(instance, iterations, thinning, burnIn, random)` can be called concurrently from several threads.

### Changed
- Writing the Gibbs state file (`--output-state`) is about 6x faster: per-token formatting is replaced with plain string appends, and gzip uses its fastest level. The decompressed content is unchanged; the compressed file is about 15-20% larger.
- Worker threads use an unsynchronized random number generator (`FastRandoms`) that produces the same sequence as `Randoms`. Single-threaded results are unchanged.
- With a fixed random seed, each sampling thread now gets its own random stream instead of every thread using the same seed. Multi-threaded runs remain deterministic for a given seed and number of threads, but results differ from earlier versions.
- If a sampling thread throws an exception, training now stops with an error instead of printing a stack trace and continuing from inconsistent counts.
- If `--num-threads` is larger than the number of documents, it is reduced to the number of documents.

### Fixed
- DMR (`DMRTopicModel`) training failed with a `NullPointerException` since 2.1.0.
- DMR inference never sampled from the smoothing-only bucket, because its mass was computed from an all-zero prior.
- The smoothing-only sampling walk could run off the end of the topic array (`ArrayIndexOutOfBoundsException: Index K out of bounds for length K`), most likely in long runs on large corpora. The running sum is now refreshed periodically and resynchronized if it overruns.
- Every topic sampler's walks are now bounded. A random draw of exactly 0, or rounding error, could leave the walk at index -1 or past the last topic. This affected `ParallelTopicModel`, `TopicInferencer`, `MarginalProbEstimator` (evaluate-topics), `PolylingualTopicModel`, `LDAHyper`, `SimpleLDA`, `LabeledLDA`, `NPTopicModel`, `WeightedTopicModel` and `WorkerRunnable`.
- `LDAHyper` (used by `Vectors2Topics`, `LDAStream` and `WeightedTopicModel`) crashed with `ArrayIndexOutOfBoundsException` since 2.1.0: it stored topic scores at hash-table slot positions but read topics from a dense list.
- With hyperparameter optimization, document-topic histograms were collected on every iteration after the first collection rather than every `saveSampleInterval` iterations.
- `SimpleTokenizer` and `FixedVocabTokenizer` dropped the end of any text containing characters outside the Basic Multilingual Plane, such as emoji.

## [2.1.1] - 2026-08-04

### Changed
- Reduced array writes when re-sorting topic counts during LDA sampling, improving performance especially for models with large numbers of topics ([#218](https://github.com/mimno/Mallet/pull/218), thanks @ghuls).

### Fixed
- CI: the Maven Central signing plugin was bound unconditionally, so every CI build (including release builds) failed at the sign step with no GPG key available. It's now gated behind a `release` Maven profile, activated explicitly for real releases.

## [2.1.0] - 2026-01-08

This is a serialization-breaking release due to the switch to HPPC, which affects feature alphabets. Note: this list is incomplete — it predates most of the Java 17 migration, Maven restructuring, and JShell work that also shipped in this release; see the [2.1.0 release notes](https://github.com/mimno/Mallet/releases/tag/v2.1.0) for the fuller picture.

### Added
- Nonnegative Matrix Factorization
- Word embeddings (word2vec clone)
- PagedInstanceList supports iteration correctly
- lebiathan added stratified sampling of InstanceList
- This file!

### Changed
- All merging and propagation of sampling statistics for topic modeling is now multi-threaded (if num-threads is more than 1), leading to a 5-10% speed boost.
- The primitive collections library (for example mapping String to int) has been changed from GNU trove to Carrotlabs HPPC. This change removes all GNU dependencies.
- The license has been changed from CPL to Apache.
- Use of VMID for unique identifier for serialized objects. (Breaks serialization!)
- Many small fixes suggested by ErrorProne.
- Unneeded imports removed.

### Removed
- The Matrix2 class has been removed.
- GRMM has been moved to a separate package.

### Fixed
- Te Rutherford fixed a bug where non-String instance IDs were being cast as Strings.
- The import functions (Csv2Vectors, Text2Vectors) have a case-sensitive flag, but this was not being passed to the stopword remover.

## [2.0.8] - 2016-05-03

### Changed
- The default format for document-topic proportions now prints values for all topics in order. The earlier file format (sparse listing of topic/proportion) can be restored using command line options.