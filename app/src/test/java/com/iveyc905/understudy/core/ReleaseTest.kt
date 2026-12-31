package com.iveyc905.understudy.core

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ReleaseTest {
    private fun json(url: String) = """{"tag_name":"v3.1","assets":[{"name":"notes.txt","browser_download_url":"https://github.com/x"},
        {"name":"steadycast-3.1.apk","size":10744022,"digest":"sha256:abc1","browser_download_url":"$url"}]}"""

    @Test fun readsTheApk() {
        val url = "https://github.com/o/r/releases/download/v3.1/steadycast-3.1.apk"
        assertEquals(Release("3.1", url, 10_744_022, "abc1"), Release.parse(json(url)))
        assertEquals("No digest", "", Release.parse(json(url).replace("sha256:abc1", "")).sha256)
    }

    @Test fun refusesAnythingElse() {
        for (bad in listOf(json("http://github.com/a.apk"), json("https://example.com/a.apk"), """{"tag_name":"v3.1","assets":[]}""", """{"message":"Not Found"}""", "<html>", ""))
            assertThrows(bad, IOException::class.java) { Release.parse(bad) }
    }

    @Test fun comparesVersions() {
        for ((a, b) in listOf("3.1" to "3.0", "3.10" to "3.9", "4" to "3.9.9", "3.0.1" to "3.0")) {
            assertEquals("$a > $b", true, Release.isNewer(a, b))
            assertEquals("$b > $a", false, Release.isNewer(b, a))
        }
        assertEquals(false, Release.isNewer("3.0.0", "3.0"))
    }
}
