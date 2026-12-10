package no.entur.http

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Which platform BufTools fetches buf and protoc for. */
class BufToolsPlatformTest {
    @Test
    fun `Linux x86_64 under either arch name`() {
        assertEquals(BufTools.Platform.LINUX_X86_64, BufTools.linuxPlatform("Linux", "amd64"))
        assertEquals(BufTools.Platform.LINUX_X86_64, BufTools.linuxPlatform("Linux", "x86_64"))
    }

    @Test
    fun `Linux aarch64 under either arch name`() {
        assertEquals(BufTools.Platform.LINUX_AARCH64, BufTools.linuxPlatform("Linux", "aarch64"))
        assertEquals(BufTools.Platform.LINUX_AARCH64, BufTools.linuxPlatform("Linux", "arm64"))
    }

    @Test
    fun `aarch64 fetches the aarch64 buf asset and protoc classifier`() {
        assertEquals("aarch64", BufTools.Platform.LINUX_AARCH64.bufArch)
        assertEquals("linux-aarch_64", BufTools.Platform.LINUX_AARCH64.protocClassifier)
    }

    @Test
    fun `other platforms are refused`() {
        assertFailsWith<IllegalStateException> { BufTools.linuxPlatform("Mac OS X", "aarch64") }
        assertFailsWith<IllegalStateException> { BufTools.linuxPlatform("Linux", "s390x") }
    }
}
