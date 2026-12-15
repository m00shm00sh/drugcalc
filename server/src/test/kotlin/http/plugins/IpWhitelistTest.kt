package com.moshy.drugcalc.server.http.plugins

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class IpWhitelistTest {
    @Test
    fun `matches exact IPv4 and IPv6 addresses`() {
        val whitelist = IpWhitelist(listOf("127.0.0.1", "::1"))
        assertTrue(whitelist.allows("127.0.0.1"))
        assertTrue(whitelist.allows("::1"))
        assertFalse(whitelist.allows("10.0.0.1"))
        assertFalse(whitelist.allows("not-an-ip"))
    }

    @Test
    fun `matches IPv4 and IPv6 CIDR ranges`() {
        val whitelist = IpWhitelist(listOf("10.0.0.0/8", "2001:db8::/32"))
        assertTrue(whitelist.allows("10.255.0.42"))
        assertTrue(whitelist.allows("2001:db8:1234::1"))
        assertFalse(whitelist.allows("11.0.0.1"))
        assertFalse(whitelist.allows("2001:db9::1"))
    }

    @Test
    fun `ignores surrounding brackets and zone ids`() {
        val whitelist = IpWhitelist(listOf("::1"))
        assertTrue(whitelist.allows("[::1]"))
        assertFalse(whitelist.allows("fe80::1%eth0"))
        assertTrue(whitelist.allows("::1%lo"))
    }

    @Test
    fun `rejects invalid whitelist entries`() {
        assertThrows<IllegalArgumentException> { IpWhitelist(listOf("not-an-ip")) }
        assertThrows<IllegalArgumentException> { IpWhitelist(listOf("127.0.0.1/33")) }
    }
}
