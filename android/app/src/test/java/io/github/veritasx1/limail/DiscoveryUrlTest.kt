package io.github.veritasx1.limail

import io.github.veritasx1.limail.mail.Discovery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI
import java.net.URLDecoder

/**
 * Card 2dd41117 (Michelle, Richard's cases): the autoconfig URL carries the address encoded, so the server reads
 * exactly the address – a raw „+“ became a space, „&“ and „#“ cut the parameter, „%41“ turned into „A“.
 */
class DiscoveryUrlTest {
    private val addresses = listOf("erika@beispiel.test", "erika+liste@beispiel.test", "a&b=c@beispiel.test", "erika#x@beispiel.test",
        "an na@beispiel.test", "erika%41@beispiel.test", "erika?x=1@beispiel.test", "jörg@beispiel.test")

    @Test
    fun serverReadsExactlyTheAddress() {
        for (address in addresses) {
            val urls = mutableListOf<String>()
            Discovery(fetch = { urls.add(it); null }, mx = { emptyList() }, srv = { emptyList() }).find(address)
            val first = urls.first()
            assertTrue("$address → $first: only ASCII, no space", first.all { it.code < 128 } && ' ' !in first)
            val uri = URI(first)
            assertEquals("$address → $first: no fragment", null, uri.rawFragment)
            val params = uri.rawQuery.split('&').map { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
            assertEquals("$address → $first", listOf("emailaddress" to address), params)
        }
    }
}
