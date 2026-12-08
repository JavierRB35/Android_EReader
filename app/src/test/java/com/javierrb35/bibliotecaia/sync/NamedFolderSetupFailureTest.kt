package com.javierrb35.bibliotecaia.sync

import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class NamedFolderSetupFailureTest {
    @Test fun failedFolderProbeNeverClaimsSuccessfulAccess() {
        val failure = NamedFolderSetupFailure(NamedFolderSetupFailure.Stage.FOLDER_ACCESS,
            java.io.IOException("El proveedor no permite listar esta carpeta"))
        assertFalse(failure.userMessage().contains("ha superado"))
        assertTrue(failure.userMessage().contains("No se ha verificado el acceso completo"))
        assertTrue(failure.userMessage().contains("El proveedor no permite listar esta carpeta"))
    }
}
