# ADR-010 — Dispositivos independientes y catálogo publicado por Windows

- Estado: **aceptada por el propietario el 07/12/2026**. Sustituye a ADR-009 (biblioteca única coordinada) y a la sincronización entre dispositivos de #103/#193 en lo que se oponga.
- Contexto medido: con el catálogo paginado (#206–#208) un Android real tardó más de 4 h en publicar 1.034 páginas para 524 libros a través del proveedor SAF de Google Drive (≈10–20 archivos/min) y no llegó a cerrar la generación. Con 150.000 libros el diseño «Android único publicador + envíos Windows de 8 libros» exige ~18.500 envíos y miles de páginas por cada cambio. El propietario lee 10–15 libros; necesita ver, buscar y descargar cualquiera, sin saturar el móvil.

## Decisión

1. **Sin sincronización entre dispositivos.** Cada Android es independiente: posiciones, notas, marcas, favoritos, estado de lectura, categorías, etiquetas personales, colecciones, clasificación IA e historial quedan sólo en el dispositivo (Room local) y en su copia de seguridad separada y opcional (que se conserva).
2. **Drive = originales + catálogo de sólo lectura.** La carpeta compartida contiene los originales EPUB/MOBI con su nombre (importables por otros lectores) y la carpeta técnica `_Catalogo/`, que **sólo escribe Windows**. Android nunca escribe en la carpeta de la biblioteca.
3. **Windows publica el catálogo** en pocos archivos grandes e inmutables:
   - `bia-pack-v1-<sha256>.json.gz`: hasta 4.000 libros (hash, tamaño, archivo, formato, título, autores, argumento, etiquetas, serie, fecha, páginas, ID del índice, fragmento de carátula).
   - `bia-covers-v1-<sha256>.zip`: miniaturas JPEG de hasta 1.000 libros.
   - `bia-catalogo-v1-<secuencia>-<sha256>.json`: puntero con la lista de paquetes y fragmentos. Android usa el de mayor secuencia cuyo SHA-256 verifica.
   Al añadir libros sólo cambian el último paquete y el último fragmento; el resto se reutiliza. Windows mantiene su estado en `%LOCALAPPDATA%\BibliotecaAI\catalogo.sqlite`.
4. **Android lee el catálogo**: descarga sólo paquetes nuevos (verificados por SHA-256), los incorpora a Room como libros no descargados y alimenta el índice de búsqueda local. Las carátulas se descargan por fragmentos bajo demanda con caché limitada. Los originales se descargan al abrir/descargar un libro y se verifica SHA-256 y tamaño.
5. **IA sólo bajo demanda.** Los libros del catálogo no se encolan para clasificación automática.

## Consecuencias

- Se dejan de usar `bia-state`, catálogo paginado, cabeceras, envíos `bia-pc-import`, historial compartido, posiciones por archivo SAF y carátulas `bia-cover-v1`. **No se borran** de Drive sin confirmación expresa del propietario.
- Migración: Windows genera el primer catálogo a partir del último `bia-state` (524 libros), de los envíos pendientes (4.213) y de los originales visibles, sin releer los EPUB ya identificados. Los datos personales del Android actual permanecen en su Room.
- Entrega por incrementos: (1) generador Windows; (2) Android independiente + lector del catálogo; (3) retirada del código y pruebas de sincronización, registrando cada prueba retirada en `docs/qa/REGRESSION_REGISTER.md` con su motivo.
- Se mantienen: permisos SAF, verificación SHA-256 de originales, lectura bajo demanda, copia de seguridad separada, índice de búsqueda para 160.000+ libros y el resto de funciones de lectura/IA.


## Enmienda 07/12/2026 — originales en subcarpetas

Medición con Google Drive real: el proveedor de documentos entrega a las apps solo los primeros 200 hijos de una carpeta (carpetas primero) y mantiene `EXTRA_LOADING` indefinidamente. Una raíz plana con decenas de miles de originales no puede leerse desde Android. Por ello:

- Los originales se guardan en `_Libros/NN/MM/<nombre original>`, con `NN = byte0(SHA-256) >> 2` y `MM = byte1 >> 2` (64 × 64 carpetas; ≤ ~60 libros por carpeta con 250.000 libros). Los nombres originales se conservan y nunca se sobrescriben (`Nombre (2).epub`).
- El paquete del catálogo añade `p` (carpeta relativa) a cada libro; `n` sigue siendo el nombre. Sin `p`, el original está en la raíz (compatibilidad).
- Windows reubica la raíz existente con renombrados dentro de la misma unidad (sin copia, re-subida ni borrado) y actualiza el catálogo tras cada movimiento.
- Android localiza `_Catalogo` y `_Libros` en la primera página de la raíz y solo lista carpetas pequeñas. La conexión y la comprobación de acceso son de solo lectura.

## Enmienda 07/12/2026 — Android añade libros a la biblioteca

Decisión del propietario: la carga masiva desde Windows es puntual y única; la vía habitual es añadir uno o dos libros desde Android, que deben incorporarse a la biblioteca y al catálogo automáticamente. Sustituye en lo incompatible al punto 2 («Android nunca escribe»):

- Al importar un libro con la biblioteca conectada, Android sube el original verificado a `_Libros/NN/MM/<nombre original>` (misma regla que Windows), lo relee y comprueba SHA-256 y tamaño. Nunca sobrescribe: reutiliza un archivo idéntico o usa `Nombre (2).epub`. Solo borra un archivo que él mismo acaba de crear y no ha superado la verificación.
- Cada dispositivo publica su propio catálogo `_Catalogo/_Dispositivos/bia-dispositivo-v1-<dispositivo>-<secuencia>-<sha256>.json.gz` (mismo formato de libro que los paquetes de Windows, con `cv64`: miniatura JPEG ≤ 24 KB en base64) con todos los libros que ha añadido. Tras escribir y verificar uno nuevo borra solo sus propias versiones anteriores; nunca toca archivos de Windows ni de otros dispositivos.
- Todos los dispositivos leen el catálogo de Windows (si existe) y el último archivo verificado de cada otro dispositivo. Un archivo aún incompleto no retira los libros ya conocidos de ese dispositivo.
- Si la subida falla, el libro queda pendiente en el dispositivo (se conserva su copia local) y se reintenta en la siguiente actualización del catálogo.
- Siguen siendo locales posiciones, notas, marcas, colecciones e historial; las etiquetas, categorías y argumento se publican solo como metadatos iniciales del libro añadido.
- La conexión y «Comprobar acceso» siguen siendo de solo lectura.
- 08/12/2026: los archivos de dispositivo van en la subcarpeta `_Catalogo/_Dispositivos`, porque `_Catalogo` ya tiene ~199 archivos de Windows (3 punteros, paquetes y carátulas) y Drive solo lista 200 hijos por carpeta en Android. Se siguen leyendo los archivos de dispositivo antiguos de `_Catalogo`; el propio dispositivo los sustituye por uno en la subcarpeta al publicar de nuevo.

## Nota 08/12/2026 — metadatos del índice en Android

Android aprovecha de los paquetes de Windows: año («año de publicación» o «fecha de publicación»), serie y número, y géneros (lista fija tomada de la taxonomía de las etiquetas, como categorías; las etiquetas se conservan). Se derivan en el dispositivo, sin IA y sin cambiar el formato publicado por Windows. Los libros añadidos desde Android publican también año y serie en su catálogo de dispositivo. No se usan «editorial» (es la web de origen) ni «idioma» (casi todo en español).

## Paso 3 — 08/12/2026

Retirado el código de sincronización entre dispositivos y el interruptor `SharedLibrary.SYNC_DISABLED`: estado `bia-state`, catálogo paginado y cabeceras, envíos `bia-pc-import`, historial compartido, carátulas `bia-cover-v1`, contenedores ZIP por dispositivo, canal JSON de posiciones y sus trabajos de WorkManager (que se cancelan al arrancar). `SharedLibrary` queda como conexión a la carpeta sobre `PcCatalogue`; la identidad del dispositivo (`DeviceIdentity`) conserva la preferencia anterior. Las pruebas retiradas y su motivo están en `docs/qa/REGRESSION_REGISTER.md`. Los archivos antiguos de Drive no se tocan.
- 15/12/2026: el índice local (esquema 4) registra a qué dispositivo y secuencia pertenece cada catálogo leído (`device_files`). El archivo anterior de un dispositivo y sus libros solo se olvidan cuando se ha leído el nuevo de ese mismo dispositivo. Un archivo que falla al abrirse, o una carpeta `_Dispositivos` que no aparece en el listado, nunca borran lo ya leído. Cada fallo se informa con su fase. Los libros quitados en un dispositivo siguen quitados aunque estén en el catálogo; solo se recuperan por decisión expresa desde el diagnóstico.
