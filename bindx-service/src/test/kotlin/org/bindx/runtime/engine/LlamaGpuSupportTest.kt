package org.bindx.runtime.engine

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LlamaGpuSupportTest {
    @Test
    fun kernelCacheIsUnderFilesDirNotCacheDir() {
        val filesDir = File("/data/user/0/org.bindx.runtime/files")
        val dir = LlamaGpuSupport.kernelCacheDir(filesDir)
        assertEquals(File(filesDir, "opencl-kernel-cache"), dir)
        assertFalse(dir.path.contains("/cache"))
    }
}
