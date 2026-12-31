package dev.stade.beemio.interop

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.UserPrincipal
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private val onWindows = System.getProperty("os.name").lowercase().contains("windows")

private val creatingAndRemoving = setOf(
    AclEntryPermission.ADD_FILE,
    AclEntryPermission.ADD_SUBDIRECTORY,
    AclEntryPermission.DELETE_CHILD
)

private fun currentUser(folder: File): UserPrincipal =
    folder.toPath().fileSystem.userPrincipalLookupService.lookupPrincipalByName(System.getProperty("user.name"))

private fun AclEntry.isRefusalFor(user: UserPrincipal) =
    type() == AclEntryType.DENY && principal() == user && permissions() == creatingAndRemoving

private fun canCreateIn(folder: File): Boolean =
    runCatching { Files.delete(Files.createTempFile(folder.toPath(), "probe", null)) }.isSuccess

internal fun refuseWritesIn(folder: File) {
    if (onWindows) {
        val user = currentUser(folder)
        val view = Files.getFileAttributeView(folder.toPath(), AclFileAttributeView::class.java)
        val refusal = AclEntry.newBuilder()
            .setType(AclEntryType.DENY)
            .setPrincipal(user)
            .setPermissions(creatingAndRemoving)
            .build()
        view.acl = listOf(refusal) + view.acl
    } else {
        assertTrue(folder.setWritable(false))
    }
    assertFalse(canCreateIn(folder))
}

internal fun allowWritesIn(folder: File) {
    if (onWindows) {
        val user = currentUser(folder)
        val view = Files.getFileAttributeView(folder.toPath(), AclFileAttributeView::class.java)
        view.acl = view.acl.filterNot { it.isRefusalFor(user) }
    } else {
        assertTrue(folder.setWritable(true))
    }
    assertTrue(canCreateIn(folder))
}
