package com.javierrb35.bibliotecaia.diag

import android.provider.DocumentsContract
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.javierrb35.bibliotecaia.sync.SharedLibrary
import org.junit.Test
import org.junit.runner.RunWith

/** Manual diagnostic (not in CI): read-only listing of the connected library tree. */
@RunWith(AndroidJUnit4::class)
class DriveListingProbe {
    @Test fun probe() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val tree = SharedLibrary.uri(context) ?: context.contentResolver.persistedUriPermissions.firstOrNull()?.uri ?: run { Log.i("BiaProbe", "no tree"); return }
        Log.i("BiaProbe", "tree=$tree perms=" + context.contentResolver.persistedUriPermissions.size)
        val root = DocumentsContract.getTreeDocumentId(tree)
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, root)
        for (attempt in 1..20) {
            val started = System.currentTimeMillis()
            val c = context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)
            if (c == null) { Log.i("BiaProbe", "attempt=$attempt null cursor"); Thread.sleep(3000); continue }
            c.use {
                val extras = it.extras
                val keys = extras?.keySet()?.joinToString { k -> "$k=${extras.get(k)}" }
                var dirs = 0; var catalogo: String? = null; var first = ""; var last = ""
                while (it.moveToNext()) {
                    val name = it.getString(1) ?: continue
                    if (first.isEmpty()) first = name
                    last = name
                    if (it.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) dirs++
                    if (name == "_Catalogo") catalogo = it.getString(0)
                }
                Log.i("BiaProbe", "attempt=$attempt ms=${System.currentTimeMillis() - started} count=${it.count} dirs=$dirs " +
                    "catalogo=${catalogo != null} first=$first last=$last extras=[$keys]")
                if (catalogo != null) {
                    val sub = DocumentsContract.buildChildDocumentsUriUsingTree(tree, catalogo)
                    context.contentResolver.query(sub, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { s ->
                        Log.i("BiaProbe", "catalogo count=${s.count} loading=${s.extras?.getBoolean(DocumentsContract.EXTRA_LOADING)}")
                    }
                }
            }
            Thread.sleep(3000)
        }
    }
}
