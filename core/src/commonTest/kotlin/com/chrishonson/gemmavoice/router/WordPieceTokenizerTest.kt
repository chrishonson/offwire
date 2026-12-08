package com.chrishonson.gemmavoice.router

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class WordPieceTokenizerTest {
    private val vocab = parseVocab(
        listOf("[PAD]", "[UNK]", "[CLS]", "[SEP]", "remember", "the", "gate", "code", "un", "##aff", "##able", ",",
            "!", "x", "##x", "東").joinToString("\n")
    )
    private val tokenizer = WordPieceTokenizer(vocab, decompose = { it }, maxTokens = 8)

    @Test
    fun truncateLeavesAMessageThatFitsAsItIs() {
        assertEquals("Remember THE gate, code!", tokenizer.truncate("Remember THE gate, code!"))
    }

    @Test
    fun truncateWritesTheFirstPiecesBackOutAsText() {
        // 8 tokens leave 6 pieces: remember un ##aff ##able , zebra([UNK]) | the
        assertEquals("remember unaffable , zebra", tokenizer.truncate("Remember unaffable, zebra! the gate"))
        // A cut inside a word keeps the pieces before it, joined.
        assertEquals("the the the the unaff", tokenizer.truncate("the the the the unaffable"))
        assertContentEquals(
            tokenizer.encode("the the the the unaffable"),
            tokenizer.encode(tokenizer.truncate("the the the the unaffable"))
        )
    }

    @Test
    fun truncateKeepsAWordWithNoPieceSoItStaysOneToken() {
        val long = "zebra zebra remember the gate code zebra the"
        val cut = tokenizer.truncate(long)
        assertEquals("zebra zebra remember the gate code", cut)
        // Untruncated, the cut text is still 6 pieces: each zebra is one [UNK], not "[ unk ]".
        val uncapped = WordPieceTokenizer(vocab, decompose = { it }, maxTokens = 100)
        assertContentEquals(intArrayOf(2, 1, 1, 4, 5, 6, 7, 3), uncapped.encode(cut))
        assertContentEquals(tokenizer.encode(long), uncapped.encode(cut))
    }

    @Test
    fun vocabIdsAreLineNumbers() {
        assertEquals(4, vocab["remember"])
        assertEquals(15, vocab["東"])
    }

    @Test
    fun wrapsInClsAndSepAndLowercases() {
        assertContentEquals(intArrayOf(2, 4, 5, 6, 7, 3), tokenizer.encode("Remember THE gate code"))
    }

    @Test
    fun punctuationIsItsOwnWordAndPiecesContinue() {
        assertContentEquals(intArrayOf(2, 8, 9, 10, 11, 12, 3), tokenizer.encode("unaffable,!"))
    }

    @Test
    fun aWordWithNoPieceIsOneUnknown() {
        assertContentEquals(intArrayOf(2, 1, 4, 3), tokenizer.encode("zebra remember"))
    }

    @Test
    fun chineseCharactersAreSpacedOut() {
        assertContentEquals(intArrayOf(2, 4, 15, 4, 3), tokenizer.encode("remember東remember"))
    }

    @Test
    fun controlCharactersAreDroppedAndWhitespaceSplits() {
        assertEquals(listOf("the", "gate"), tokenizer.preTokenize(tokenizer.normalize("the\u0000\tgate​")))
    }

    @Test
    fun cutsToMaxTokensKeepingSep() {
        val ids = tokenizer.encode("x x x x x x x x x x")
        assertEquals(8, ids.size)
        assertEquals(2, ids.first())
        assertEquals(3, ids.last())
    }

    @Test
    fun aWordOverAHundredCharactersIsUnknown() {
        assertContentEquals(intArrayOf(2, 1, 3), tokenizer.encode("x".repeat(101)))
        assertEquals(100, tokenizer.wordPiece("x".repeat(100)).size)
    }
}
