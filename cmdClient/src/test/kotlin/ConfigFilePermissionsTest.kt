package com.moshy.drugcalc.cmdclient

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermission.*

internal class ConfigFilePermissionsTest {
    @TempDir
    lateinit var tempDir: Path

    private fun fileWithPermissions(permissions: Set<PosixFilePermission>): File {
        val path = Files.createTempFile(tempDir, "dc-client", ".json")
        try {
            Files.setPosixFilePermissions(path, permissions)
        } catch (_: UnsupportedOperationException) {
            assumeTrue(false, "filesystem does not support POSIX permissions")
        }
        return path.toFile()
    }

    @Test
    fun `owner-only permissions do not warn`() {
        assertNull(insecureConfigPermissionsWarning(fileWithPermissions(setOf(OWNER_READ, OWNER_WRITE))))
        assertNull(insecureConfigPermissionsWarning(fileWithPermissions(setOf(OWNER_READ))))
    }

    @Test
    fun `group-readable file warns with mode and chmod hint`() {
        val warning = insecureConfigPermissionsWarning(
            fileWithPermissions(setOf(OWNER_READ, OWNER_WRITE, GROUP_READ, OTHERS_READ))
        )
        assertNotNull(warning)
        assertTrue(warning!!.contains("0644"), warning)
        assertTrue(warning.contains("chmod 600"), warning)
    }

    @Test
    fun `group or others access warns`() {
        assertNotNull(
            insecureConfigPermissionsWarning(
                fileWithPermissions(setOf(OWNER_READ, OWNER_WRITE, GROUP_WRITE))
            )
        )
        assertNotNull(
            insecureConfigPermissionsWarning(
                fileWithPermissions(setOf(OWNER_READ, OWNER_WRITE, OTHERS_WRITE))
            )
        )
    }

    @Test
    fun `missing file does not warn`() {
        assertNull(insecureConfigPermissionsWarning(File(tempDir.toFile(), "dc-client.json")))
    }

    @Test
    fun `restrictConfigFilePermissions narrows file to owner read write`() {
        val file = fileWithPermissions(
            setOf(OWNER_READ, OWNER_WRITE, GROUP_READ, OTHERS_READ)
        )

        restrictConfigFilePermissions(file)

        assertEquals(setOf(OWNER_READ, OWNER_WRITE), Files.getPosixFilePermissions(file.toPath()))
        assertNull(insecureConfigPermissionsWarning(file))
    }
}
