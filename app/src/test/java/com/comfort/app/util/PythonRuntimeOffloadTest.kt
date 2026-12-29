package com.comfort.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

class PythonRuntimeOffloadTest {

    @Test
    fun curlCffiSiteEntryMatchesOnlyCffiAndCurlCffi() {
        assertTrue(PythonRuntime.isCurlCffiSiteEntry("curl_cffi"))
        assertTrue(PythonRuntime.isCurlCffiSiteEntry("curl_cffi-0.17.1.dist-info"))
        assertTrue(PythonRuntime.isCurlCffiSiteEntry("curl_cffi.libs"))
        assertTrue(PythonRuntime.isCurlCffiSiteEntry("cffi"))
        assertTrue(PythonRuntime.isCurlCffiSiteEntry("cffi-2.0.0.dist-info"))
        assertTrue(PythonRuntime.isCurlCffiSiteEntry("_cffi_backend.cpython-314-arm-linux-androideabi.so"))

        assertFalse(PythonRuntime.isCurlCffiSiteEntry("certifi"))
        assertFalse(PythonRuntime.isCurlCffiSiteEntry("yt_dlp"))
        assertFalse(PythonRuntime.isCurlCffiSiteEntry("gallery_dl"))
        assertFalse(PythonRuntime.isCurlCffiSiteEntry("instaloader"))
        assertFalse(PythonRuntime.isCurlCffiSiteEntry("requests"))
        assertFalse(PythonRuntime.isCurlCffiSiteEntry("pycparser"))
    }

    @Test
    fun engineSiteEntryMatchesEachEngineCleanly() {
        assertTrue(PythonRuntime.isEngineSiteEntry(com.comfort.app.data.DownloadEngine.YT_DLP, "yt_dlp"))
        assertTrue(PythonRuntime.isEngineSiteEntry(com.comfort.app.data.DownloadEngine.YT_DLP, "yt_dlp-2026.10.26.dist-info"))
        assertTrue(PythonRuntime.isEngineSiteEntry(com.comfort.app.data.DownloadEngine.YT_DLP, "yt_dlp_ejs"))
        assertTrue(PythonRuntime.isEngineSiteEntry(com.comfort.app.data.DownloadEngine.YT_DLP, "yt_dlp_ejs-0.9.0.dist-info"))
        assertFalse(PythonRuntime.isEngineSiteEntry(com.comfort.app.data.DownloadEngine.YT_DLP, "gallery_dl"))

        assertTrue(PythonRuntime.isEngineSiteEntry(com.comfort.app.data.DownloadEngine.GALLERY_DL, "gallery_dl"))
        assertTrue(PythonRuntime.isEngineSiteEntry(com.comfort.app.data.DownloadEngine.GALLERY_DL, "gallery_dl-1.32.19.dist-info"))
        assertFalse(PythonRuntime.isEngineSiteEntry(com.comfort.app.data.DownloadEngine.GALLERY_DL, "yt_dlp"))

        assertTrue(PythonRuntime.isEngineSiteEntry(com.comfort.app.data.DownloadEngine.INSTALOADER, "instaloader"))
        assertTrue(PythonRuntime.isEngineSiteEntry(com.comfort.app.data.DownloadEngine.INSTALOADER, "instaloader-4.16.dist-info"))
        assertFalse(PythonRuntime.isEngineSiteEntry(com.comfort.app.data.DownloadEngine.INSTALOADER, "curl_cffi"))
    }

    @Test
    fun isCurlCffiPresentRequiresAllNativeAndPythonFiles() {
        val sp = Files.createTempDirectory("curl-cffi-present-test").toFile()
        try {
            assertFalse(PythonRuntime.isCurlCffiPresent(sp))
            File(sp, "curl_cffi/__init__.py").apply { parentFile?.mkdirs(); writeText("") }
            assertFalse("missing _wrapper.abi3.so and cffi", PythonRuntime.isCurlCffiPresent(sp))
            File(sp, "curl_cffi/_wrapper.abi3.so").writeBytes(byteArrayOf(0x7f))
            assertFalse("missing cffi package and backend", PythonRuntime.isCurlCffiPresent(sp))
            File(sp, "cffi/__init__.py").apply { parentFile?.mkdirs(); writeText("") }
            assertFalse("missing _cffi_backend .so", PythonRuntime.isCurlCffiPresent(sp))
            File(sp, "_cffi_backend.cpython-314-arm-linux-androideabi.so").writeBytes(byteArrayOf(0x7f))
            assertTrue(PythonRuntime.isCurlCffiPresent(sp))
        } finally {
            sp.deleteRecursively()
        }
    }

    @Test
    fun curlCffiTarEntryMatchesNestedRuntimePaths() {
        assertTrue(PythonRuntime.isCurlCffiTarEntry("usr/lib/python3.14/site-packages/curl_cffi/_wrapper.abi3.so"))
        assertTrue(PythonRuntime.isCurlCffiTarEntry("./usr/lib/python3.14/site-packages/cffi/__init__.py"))
        assertTrue(PythonRuntime.isCurlCffiTarEntry("usr/lib/python3.14/site-packages/_cffi_backend.cpython-314-aarch64-linux-android.so"))
        assertTrue(PythonRuntime.isCurlCffiTarEntry("usr/lib/python3.14/site-packages/curl_cffi-0.17.1.dist-info/METADATA"))

        assertFalse(PythonRuntime.isCurlCffiTarEntry("usr/lib/libffi.so"))
        assertFalse(PythonRuntime.isCurlCffiTarEntry("usr/lib/libpython3.14.so"))
        assertFalse(PythonRuntime.isCurlCffiTarEntry("usr/lib/python3.14/site-packages/certifi/cacert.pem"))
    }

    @Test
    fun untarToFilterSkipsExcludedEntriesWithoutCorruptingStream() {
        val tarBytes = buildUstarTar(
            listOf(
                "usr/lib/keep1.txt" to "hello-1".toByteArray(),
                "usr/lib/python3.14/site-packages/curl_cffi/_wrapper.abi3.so" to ByteArray(1500) { (it % 251).toByte() },
                "usr/lib/python3.14/site-packages/cffi/__init__.py" to "cffi-data".toByteArray(),
                "usr/lib/keep2.txt" to "hello-after-skip".toByteArray(),
            ),
        )
        val tmp = Files.createTempDirectory("untar-filter-test").toFile()
        try {
            // 1. Unpack skipping curl_cffi entries (when impersonation is off).
            PythonRuntime.untarTo(ByteArrayInputStream(tarBytes), tmp) { !PythonRuntime.isCurlCffiTarEntry(it) }
            assertEquals("hello-1", File(tmp, "usr/lib/keep1.txt").readText())
            assertEquals("hello-after-skip", File(tmp, "usr/lib/keep2.txt").readText())
            assertFalse(File(tmp, "usr/lib/python3.14/site-packages/curl_cffi/_wrapper.abi3.so").exists())
            assertFalse(File(tmp, "usr/lib/python3.14/site-packages/cffi/__init__.py").exists())

            // 2. Targeted restore of ONLY curl_cffi entries leaves existing files intact.
            File(tmp, "usr/lib/keep1.txt").writeText("modified-existing")
            PythonRuntime.untarTo(ByteArrayInputStream(tarBytes), tmp) { PythonRuntime.isCurlCffiTarEntry(it) }
            assertEquals("modified-existing", File(tmp, "usr/lib/keep1.txt").readText())
            assertEquals(1500L, File(tmp, "usr/lib/python3.14/site-packages/curl_cffi/_wrapper.abi3.so").length())
            assertEquals("cffi-data", File(tmp, "usr/lib/python3.14/site-packages/cffi/__init__.py").readText())
        } finally {
            tmp.deleteRecursively()
        }
    }

    private fun buildUstarTar(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        for ((path, data) in entries) {
            val header = ByteArray(512)
            fun put(offset: Int, text: String) {
                val bytes = text.toByteArray(Charsets.UTF_8)
                System.arraycopy(bytes, 0, header, offset, bytes.size)
            }
            put(0, path)
            put(100, "0000644\u0000")
            put(108, "0000000\u0000")
            put(116, "0000000\u0000")
            put(124, "%011o\u0000".format(data.size))
            put(136, "00000000000\u0000")
            for (i in 148 until 156) header[i] = ' '.code.toByte()
            header[156] = '0'.code.toByte()
            put(257, "ustar\u0000")
            put(263, "00")
            val chksum = header.sumOf { it.toInt() and 0xFF }
            put(148, "%06o\u0000 ".format(chksum))
            out.write(header)
            out.write(data)
            val pad = (512 - (data.size % 512)) % 512
            if (pad > 0) out.write(ByteArray(pad))
        }
        out.write(ByteArray(1024))
        return out.toByteArray()
    }
}
