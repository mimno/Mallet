/* Copyright (C) 2002 Univ. of Massachusetts Amherst, Computer Science Dept.
   This file is part of "MALLET" (MAchine Learning for LanguagE Toolkit).
   http://www.cs.umass.edu/~mccallum/mallet
   This software is provided under the terms of the Common Public License,
   version 1.0, as published by http://www.opensource.org.  For further
   information, see the file `LICENSE' included with this distribution. */

package cc.mallet.pipe;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

import org.junit.Test;
import static org.junit.Assert.*;

import cc.mallet.types.Alphabet;
import cc.mallet.types.FeatureSequence;
import cc.mallet.types.Instance;

/**
 * Characters outside the Basic Multilingual Plane (emoji, many CJK
 * extensions) are two Java chars. The tokenizers used to stop after as many
 * chars as there were code points, dropping the end of the text.
 */
public class TestTokenizerCodePoints {

    @SuppressWarnings("unchecked")
    private static List<String> simpleTokens(String text) {
        Instance instance = new SimpleTokenizer(new HashSet<String>()).pipe(new Instance(text, null, null, null));
        return (ArrayList<String>) instance.getData();
    }

    @Test
    public void simpleTokenizerKeepsTextAfterEmoji() {
        assertEquals(Arrays.asList("hello", "world", "again"),
                     simpleTokens("hello \uD83D\uDE00 world again"));
        assertEquals(Arrays.asList("one", "two", "three", "four"),
                     simpleTokens("\uD83D\uDE00\uD83D\uDE00 one two \uD83C\uDF89 three four"));
    }

    @Test
    public void simpleTokenizerReadsSupplementaryLetters() {
        // U+20000 is a CJK ideograph (OTHER_LETTER) encoded as a surrogate pair.
        String ideograph = new String(Character.toChars(0x20000));
        assertEquals(Arrays.asList("a" + ideograph + "b", "c"), simpleTokens("a" + ideograph + "b c"));
    }

    @Test
    public void simpleTokenizerUnchangedForBasicText() {
        assertEquals(Arrays.asList("The", "cat", "sat"), simpleTokens("The cat, sat."));
    }

    @Test
    public void fixedVocabTokenizerKeepsTextAfterEmoji() {
        Alphabet alphabet = new Alphabet();
        alphabet.lookupIndex("hello");
        alphabet.lookupIndex("world");
        alphabet.lookupIndex("again");

        FixedVocabTokenizer tokenizer = new FixedVocabTokenizer(alphabet);
        Instance instance = tokenizer.pipe(new Instance("hello \uD83D\uDE00\uD83D\uDE00 world again", null, null, null));
        FeatureSequence tokens = (FeatureSequence) instance.getData();

        assertEquals(3, tokens.getLength());
        assertEquals("again", tokens.getObjectAtPosition(2));
    }
}
