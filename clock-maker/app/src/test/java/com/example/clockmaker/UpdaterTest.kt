package com.example.clockmaker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpdaterTest {
    private val sha = "a".repeat(64)

    private fun release(tag: String, assets: String) = """{"tag_name":"$tag","draft":false,"body":"Notes here","assets":[$assets]}"""

    @Test fun parsesRelease() {
        val r = Updater.parse(release("v1.2.0",
            """{"name":"notes.txt","browser_download_url":"https://x/notes.txt","size":1},
               {"name":"ClockMaker.apk","browser_download_url":"https://github.com/o/r/releases/download/v1.2.0/ClockMaker.apk","size":15217910,"digest":"sha256:$sha"}"""))!!
        assertEquals("1.2.0", r.version)
        assertEquals("Notes here", r.notes)
        assertEquals("https://github.com/o/r/releases/download/v1.2.0/ClockMaker.apk", r.url)
        assertEquals(15217910L, r.size)
        assertEquals(sha, r.sha256)
    }

    @Test fun missingDigestIsFine() {
        val r = Updater.parse(release("1.2.0", """{"name":"app.APK","browser_download_url":"https://x/app.APK","size":5}"""))!!
        assertNull(r.sha256)
        assertEquals("1.2.0", r.version)
    }

    @Test fun noApkAsset() {
        assertNull(Updater.parse(release("v1.2.0", """{"name":"notes.txt","browser_download_url":"https://x/n","size":1}""")))
        assertNull(Updater.parse(release("v1.2.0", "")))
    }
}
