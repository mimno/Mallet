package cc.mallet.topics;

import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import cc.mallet.types.Alphabet;

public class TestWordEmbeddings {

    @Test
    public void oversizedVocabularyThrowsClearIllegalArgumentException() {
        Alphabet oversized = new Alphabet() {
            private static final long serialVersionUID = 1L;

            @Override
            public int size() {
                return 10_000_000;
            }
        };

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> new WordEmbeddings(oversized, 300, 5));
        assertTrue(exception.getMessage().contains("3000000000"));
    }
}
