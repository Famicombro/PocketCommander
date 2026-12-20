package com.famicombro.pocketcommander.filesystem

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.EOFException

class FileChecksumsTest {
    @Test fun emptyFile() {
        assertEquals(FileChecksums(
            "00000000",
            "d41d8cd98f00b204e9800998ecf8427e",
            "da39a3ee5e6b4b0d3255bfef95601890afd80709",
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        ), computeChecksums(byteArrayOf().inputStream(), 0) {})
    }

    @Test fun singleByteWithLeadingZero() {
        var processed = -1L
        assertEquals(FileChecksums(
            "e8b7be43",
            "0cc175b9c0f1b6a831c399e269772661",
            "86f7e437faa5a7fce15d1ddcb9eaeaea377667b8",
            "ca978112ca1bbdcafac231b39a23dc4da786eff8147c4e72b9807785afee48bb"
        ), computeChecksums("a".byteInputStream(), null) { processed = it })
        assertEquals(1L, processed)
    }

    @Test(expected = EOFException::class)
    fun truncatedFileHasNoResult() {
        computeChecksums("a".byteInputStream(), 2) {}
    }
}
