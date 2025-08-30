package com.tag.stocktrading.nlp;

import edu.stanford.nlp.pipeline.*;
import java.util.Properties;

/**
 * SentimentService
 * - Pipeline: tokenize, ssplit, pos, lemma, parse, sentiment
 * - Score range: -1.0 .. +1.0
 *
 * Notes:
 * 1) Ensure the CoreNLP English models JAR is on the runtime classpath
 *    (contains: edu/stanford/nlp/models/lexparser/englishPCFG.ser.gz).
 *    If running in Eclipse, consider unpacking models with maven-dependency-plugin.
 * 2) The pipeline is heavy; reuse the singleton for performance.
 */
public final class SentimentService {

    // ----- Singleton pipeline (thread-safe for concurrent annotate calls) -----
    // CoreNLP's StanfordCoreNLP is threadsafe for read/annotate after construction.
    private static final StanfordCoreNLP PIPELINE = buildPipeline();

    private static StanfordCoreNLP buildPipeline() {
        Properties props = new Properties();

        // Minimal set required by the sentiment annotator
        // (sentiment depends on parse; parse depends on pos/lemma)
        props.setProperty("annotators", "tokenize,ssplit,pos,lemma,parse,sentiment");

        // Optional: faster tokenization & avoid over-escaping
        props.setProperty("tokenize.options", "ptb3Escaping=false");

        // Optional: skip extremely long sentences (can hurt performance/memory)
        props.setProperty("parse.maxlen", "60");

        // If you want deterministic behavior across runs:
        // props.setProperty("randomSeed", "0");

        // Helpful: check that the parser model is actually resolvable at runtime
        var res = SentimentService.class.getClassLoader()
                .getResource("edu/stanford/nlp/models/lexparser/englishPCFG.ser.gz");
        if (res == null) {
            System.err.println("[SentimentService] WARNING: CoreNLP parser model not found on classpath. " +
                    "Make sure 'stanford-corenlp:models-english' is available at runtime.");
        }

        return new StanfordCoreNLP(props);
    }

    // ----- Public API -----

    /**
     * Scores text sentiment in the range [-1, +1].
     * Empty/null text returns 0.0 (neutral).
     */
    public double score(String text) {
        if (text == null || text.isBlank()) return 0.0;

        CoreDocument doc = new CoreDocument(text);
        PIPELINE.annotate(doc);

        double weightedSum = 0.0;
        double tokenCount = 0.0;

        for (CoreSentence s : doc.sentences()) {
            // Sentiment labels: Very negative, Negative, Neutral, Positive, Very positive
            String lab = s.sentiment();
            double score0to4 =
                    "Very negative".equalsIgnoreCase(lab) ? 0 :
                    "Negative".equalsIgnoreCase(lab)       ? 1 :
                    "Neutral".equalsIgnoreCase(lab)        ? 2 :
                    "Positive".equalsIgnoreCase(lab)       ? 3 :
                    "Very positive".equalsIgnoreCase(lab)  ? 4 : 2;

            int len = s.tokens().size();
            weightedSum += score0to4 * len;
            tokenCount += len;
        }

        if (tokenCount == 0) return 0.0;

        // Map 0..4 → -1..+1
        double avg0to4 = weightedSum / tokenCount;
        return (avg0to4 - 2.0) / 2.0;
    }
}
