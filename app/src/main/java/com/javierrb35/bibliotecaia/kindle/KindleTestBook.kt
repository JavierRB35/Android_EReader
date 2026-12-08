package com.javierrb35.bibliotecaia.kindle

import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * EPUB 3 mínimo y válido para la prueba del asistente. Se genera en el
 * teléfono (nunca sale de la biblioteca del usuario) y pesa pocos KB. Cada
 * prueba lleva un identificador y la hora para distinguirla en el Kindle.
 */
object KindleTestBook {
    const val FILE_NAME = "Prueba Biblioteca IA.epub"

    fun write(out: OutputStream, now: Date = Date(), id: String = UUID.randomUUID().toString()) {
        val stamp = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale("es", "ES")).format(now)
        val modified = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(now)
        val title = "Prueba de Biblioteca IA ($stamp)"
        ZipOutputStream(out).use { zip ->
            // OCF: «mimetype» primero y sin comprimir.
            val mimetype = "application/epub+zip".toByteArray(Charsets.US_ASCII)
            zip.putNextEntry(ZipEntry("mimetype").apply {
                method = ZipEntry.STORED
                size = mimetype.size.toLong()
                compressedSize = mimetype.size.toLong()
                crc = CRC32().apply { update(mimetype) }.value
            })
            zip.write(mimetype)
            zip.closeEntry()
            fun put(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            put("META-INF/container.xml", """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles>
    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
  </rootfiles>
</container>
""")
            put("OEBPS/content.opf", """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid" xml:lang="es">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="uid">urn:uuid:$id</dc:identifier>
    <dc:title>$title</dc:title>
    <dc:creator>Biblioteca IA</dc:creator>
    <dc:language>es</dc:language>
    <meta property="dcterms:modified">$modified</meta>
  </metadata>
  <manifest>
    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
    <item id="c1" href="prueba.xhtml" media-type="application/xhtml+xml"/>
  </manifest>
  <spine>
    <itemref idref="c1"/>
  </spine>
</package>
""")
            put("OEBPS/nav.xhtml", """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="es" lang="es">
<head><title>Índice</title></head>
<body>
  <nav epub:type="toc" id="toc"><ol><li><a href="prueba.xhtml">Prueba</a></li></ol></nav>
</body>
</html>
""")
            put("OEBPS/prueba.xhtml", """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="es" lang="es">
<head><title>Prueba</title></head>
<body>
  <h1>¡Funciona!</h1>
  <p>Si estás leyendo esto en tu Kindle, «Enviar a Kindle» está bien configurado.</p>
  <p>Ya puedes mandar cualquier libro EPUB desde su ficha en Biblioteca IA.</p>
  <p>Enviado el $stamp.</p>
</body>
</html>
""")
        }
    }
}
