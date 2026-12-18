package com.moshy.drugcalc.cmdclient

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission

private val GROUP_OR_OTHER_PERMISSIONS = setOf(
    PosixFilePermission.GROUP_READ,
    PosixFilePermission.GROUP_WRITE,
    PosixFilePermission.GROUP_EXECUTE,
    PosixFilePermission.OTHERS_READ,
    PosixFilePermission.OTHERS_WRITE,
    PosixFilePermission.OTHERS_EXECUTE,
)

private val PERMISSION_BITS = mapOf(
    PosixFilePermission.OWNER_READ to 0x100,
    PosixFilePermission.OWNER_WRITE to 0x80,
    PosixFilePermission.OWNER_EXECUTE to 0x40,
    PosixFilePermission.GROUP_READ to 0x20,
    PosixFilePermission.GROUP_WRITE to 0x10,
    PosixFilePermission.GROUP_EXECUTE to 0x8,
    PosixFilePermission.OTHERS_READ to 0x4,
    PosixFilePermission.OTHERS_WRITE to 0x2,
    PosixFilePermission.OTHERS_EXECUTE to 0x1,
)

/** Returns a warning if [file] exists and grants any POSIX permission to group or others.
 *
 * Returns null when the file is absent, already restricted to the owner, or POSIX permissions
 * are unavailable.
 */
internal fun insecureConfigPermissionsWarning(file: File): String? {
    if (!file.exists())
        return null
    val permissions = try {
        Files.getPosixFilePermissions(file.toPath())
    } catch (_: UnsupportedOperationException) {
        return null
    } catch (_: IOException) {
        return null
    } catch (_: SecurityException) {
        return null
    }
    if (permissions.none { it in GROUP_OR_OTHER_PERMISSIONS })
        return null
    val mode = permissions.sumOf { PERMISSION_BITS.getValue(it) }
    val octal = mode.toString(8).padStart(4, '0')
    return "warning: ${file.path} has insecure permissions ($octal); it may contain credentials. " +
        "Restrict access with: chmod 600 ${file.path}"
}

/** Restricts [file] to owner read/write on POSIX filesystems; no-op elsewhere. */
internal fun restrictConfigFilePermissions(file: File) {
    try {
        Files.setPosixFilePermissions(
            file.toPath(),
            setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
        )
    } catch (_: UnsupportedOperationException) {
    } catch (_: IOException) {
    } catch (_: SecurityException) {
    }
}
