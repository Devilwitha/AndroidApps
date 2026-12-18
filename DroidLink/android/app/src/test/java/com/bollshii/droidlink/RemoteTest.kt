package com.bollshii.droidlink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator

/** Remote access helpers; the approval code must be the same as in DroidLink.exe (Remote.cs, RemoteSelfTest). */
class RemoteTest {
    @Test
    fun codeIsTheSameAsOnTheServer() {
        assertEquals("UEZ-ZSZ", Remote.code("0123456789abcdef", "00112233445566778899aabbccddeeff"))
    }

    @Test
    fun addresses() {
        assertEquals("203.0.113.5" to Remote.DEFAULT_PORT, Remote.parse("203.0.113.5"))
        assertEquals("example.org" to 1234, Remote.parse(" example.org:1234#AB12 "))
        assertEquals("::1" to Remote.DEFAULT_PORT, Remote.parse("::1"))
        assertEquals("::1" to 5, Remote.parse("[::1]:5"))
    }

    @Test
    fun linesLeaveRawDataInTheStream() {
        val input = "PENDING ABC-DEF\r\nOK\nraw".byteInputStream()
        assertEquals("PENDING ABC-DEF", Remote.readLine(input))
        assertEquals("OK", Remote.readLine(input))
        assertEquals('r'.code, input.read())
        assertEquals("raw".drop(1), Remote.readLine(input))
        assertNull(Remote.readLine(input))
        assertEquals("PC von Max", Remote.rest("ASK 0123 ABC-DEF PC von Max", 3))
    }

    @Test
    fun certificateForTheOwnAdbd() {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val c = SelfAdb.selfSigned(kp, "DroidLink")
        c.checkValidity()
        c.verify(kp.public)
        assertEquals(kp.public, c.publicKey)
        assertTrue(c.subjectX500Principal.name, c.subjectX500Principal.name.contains("CN=DroidLink"))
    }
}
