// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import org.junit.Assert.assertEquals
import org.junit.Test

class AddressRuleTest {
    // the text before the cursor, whether it is an address (with the e-mail clause on, as after a period)
    private val addresses = listOf(
        "https://example.org", "see https://exam", "http://", "ftp://files.example.org/a", "x://y", "(https://example.org",
        "www.exam", "www.", "see www.example.org", "WWW.Example.org", "(www.example.org", "\"www.x",
        "example.org/", "example.org/page", "see example.org/page/two", "a.b.co/x", "sub.example.co.uk/a?b=c", "my-site.io/x",
        "example.org:8080/x", "Example.com/page",
        "john@ex", "john@example.org", "first.last@mail.example.org", "see john@ex",
    )
    private val notAddresses = listOf(
        "/test", "/", "see /test", "hello /start", "and/or", "and/or.", "km/h", "km/h.", "1/2", "1/2.", "w/o", "24/7", "yes/no",
        "e.g.", "see e.g.", "e.g./i.e", "i.e.", "a.m.", "3.5/2", "v1.2/3", "foo./bar", ".abc/def", "abc./def", "a..b/c",
        "@name", "@name.", "hi @name", "@", "5 @", "foo@", "@x.y",
        "example.org", "example.com", "hello.world", "snake_case", "mail.", "", " ", "hello ", "hello", "www", "ww.x/",
        "a.b/c", "x.y1/z", "-a.org/x", "a-.org/x", "https:/", "http:", "example.org :80/x", "10.0.0.1/24", "c:\\dir", "50%/year",
    )

    @Test fun addresses() {
        for (s in addresses) assertEquals("address expected: \"$s\"", true, AddressRule.isAddress(s, true))
    }

    @Test fun notAddresses() {
        for (s in notAddresses) assertEquals("no address expected: \"$s\"", false, AddressRule.isAddress(s, true))
    }

    @Test fun onlyTheLastRunCounts() {
        assertEquals(false, AddressRule.isAddress("https://example.org is nice and/or", true))
        assertEquals(true, AddressRule.isAddress("and/or https://example.org", true))
        assertEquals(false, AddressRule.isAddress("www.example.org\n/test", true))
        assertEquals(false, AddressRule.isAddress("john@ex.org then", true))
    }

    @Test fun emailClauseIsOptional() {
        assertEquals(true, AddressRule.isAddress("john@ex", true))
        assertEquals(false, AddressRule.isAddress("john@ex", false))
        assertEquals(true, AddressRule.isAddress("https://example.org", false))
        assertEquals(true, AddressRule.isAddress("example.org/x", false))
    }
}
