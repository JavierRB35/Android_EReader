package com.javierrb35.bibliotecaia.sync

import org.junit.Assert.assertEquals
import org.junit.Test

class SharedWriteAccessTest {
    @Test fun connectedWritableLibraryIsReadyWithoutIndependentBackup() {
        assertEquals(SharedWriteAccess.READY, SharedWriteAccess.evaluate(true, true))
    }

    @Test fun missingConnectionOrWriteGrantBlocksImport() {
        assertEquals(SharedWriteAccess.NOT_CONNECTED, SharedWriteAccess.evaluate(false, false))
        assertEquals(SharedWriteAccess.NO_WRITE_GRANT, SharedWriteAccess.evaluate(true, false))
    }
}
