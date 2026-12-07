# Catálogo compartido por páginas — #193 (WIP, no activado)

El límite de 10.000 recibos/16 MiB del estado compartido actual impide la misión.
`CataloguePages` implementa el transporte acotado del nuevo catálogo; **todavía no
se conecta a SharedLibrary ni sustituye el estado legado**. No autoriza producción
masiva. El protocolo definitivo requiere completar y verificar los pasos de abajo.

## Formato implementado

Un manifiesto v3 con `app=biblioteca-ia`, `pages` y `counts` enumera las páginas
exactas, ordenadas por sección y clave. Todas las secciones tienen recuento explícito,
incluidas las vacías. Cada referencia declara sección, SHA-256, bytes, cantidad de
filas y primera/última clave. Su nombre es `bia-catalog-page-v1-<sha256>.json`.
Una página contiene `version=1`, `section` y `rows`; cada fila conserva `key` y un
objeto `value`. El objeto transporta los campos existentes, sin abreviar ni eliminar
contenido de notas. CatalogueRows valida entidades y claves; la reconciliación global preparada se describe más abajo.

Máximos explícitos: 256 filas y 1 MiB por página, 2 MiB de manifiesto, 8.192 páginas
y 2 GiB de preparación por generación. Registros que excedan el límite se rechazan
con error, nunca se truncan. Los límites de una fila no se confunden con el total
de la biblioteca. Claves duplicadas, rangos solapados/desordenados, recuentos falsos,
versiones/secciones desconocidas, exceso de profundidad JSON, UTF-8 inválido y
bytes corruptos/truncados/sobrantes impiden aceptar la generación.

El productor consume una secuencia **ya ordenada** y conserva una página más una
fila adelantada; CatalogueExporter usa consultas por clave, no
`booksAll()` seguido de `asSequence()`. El lector prepara todos los bloques en un
directorio privado propio antes de devolver un catálogo reproducible. Una página
ausente no produce una importación parcial. Revalida el archivo local al entregar
cada página al consumidor. La limpieza se limita a ese directorio temporal.

Esto acredita integridad del transporte, no la existencia remota de un EPUB ni
una transacción de reconciliación. El consumidor debe envolver **todo** el replay en
una única transacción y conservar remapeos de identidad entre páginas. No se debe
llamar sin más a `restoreJson()` por página: relaciones y UUID equivalentes a hashes
locales requieren un mapa común; los efectos sobre archivos deben ocurrir después
del commit global. Una alteración local tardía debe deshacer toda la transacción.

## Integración que falta antes de activar

1. Exportador Room por clave y adaptadores del esquema existente para todas las
   entidades/relaciones, bajas, datos analíticos y recibos. Historial sigue usando
   bloques existentes, con cobertura completa y verificación conjunta.
2. Preparación/validación semántica indexada en disco, mapa de identidades común,
   reconciliación transaccional y pruebas A/B de conflictos y fallo en última página.
3. Rutas/listado de `_Sincronizacion`, recepción incremental y consulta por hash
   para preservar #194. Evitar reconstruir listas globales de páginas, libros y
   recibos en RAM. Caché verificada, publicación de manifiesto solo después de
   releer todas sus páginas, protección del estado anterior y ninguna limpieza de
   páginas huérfanas sin prueba de ausencia de referencias.
4. Migración con compatibilidad explícita. Los clientes anteriores desconocen v3:
   no pueden continuar publicando como si el catálogo v2 anterior fuera completo.
   Resolver anuncio/capacidades y coordinación de escritores antes de activar; no
   inventar CAS, locks distribuidos o consistencia fuerte de Drive/SAF.
5. Productor/lector Windows del mismo contrato, confirmación Android independiente,
   auditoría y recuperación integradas. Originales normales y nombres preservados.

## Pruebas

`CataloguePagesTest`: ocho pruebas JVM ejecutadas localmente con Kotlin 2.0.21,
bytecode objetivo 17, JRE 21 y heap máximo 192 MiB. Recorrido de 200.000 registros
en 782 páginas, lectura diferida, todas las claves y valores comprobados tras
preparación, partición por bytes con texto multibyte, fallos y aislamiento de
limpieza. Suite 5,247 s. No es benchmark de Room, Android, Drive ni catálogo completo.

`CataloguePagesDeviceTest`: preparado para el `org.json` real de Android,
1.001 notas Unicode/emoji/timestamp, fallo de última página y recuento fraccional.
Verificado en Android CI (startup/general de b1bde3c y siguientes). No cambia bibliotecas existentes.


## Exportador Room preparado (incremento posterior)
CatalogueExporter usa consultas por clave indexable, lotes SQL de 32 y Encoder
incremental: el límite de 256 filas del archivo no implica cargar 256 notas grandes
como DTO simultáneamente. Incluye la primera clave vacía histórica; evita OFFSET.
Una transacción mantiene consistente el conjunto entre consultas. Guarda solo en
staging privado propio, cancelable, y borra sus propios parciales si falla. Un
PreparedMetadata no es una biblioteca publicable: falta historia y recibos, además
de validación relacional y coordinación. No conectado a SharedLibrary.

Los valores usan exactamente los serializadores BackupCodec existentes. Claves de
entidad se derivan de sus campos; hex UTF-8 conserva orden SQL BINARY incluso con
identificadores suplementarios y tuplas de prefijos. El adaptador de lectura
reutiliza BackupCodec para validación por entidad; el reconciliador posterior añade remapeo entre páginas.
CatalogueExportDeviceTest compara todos los campos de 1.001 libros y relaciones,
conserva PDF histórico, bajas, datos analíticos y rutas locales; prueba cancelación,
consistencia frente a escritor concurrente y planes de consulta indexados. Las tres
pasan en Android sobre a6a08ae (XML de 47641289920 comprobado). CatalogueRowsTest
añade 5 pruebas de campos/identidades, quality correcto.


## Estabilidad de páginas al insertar
El encoder también corta al cambiar los primeros 5 caracteres de clave. En las
claves k+hex UTF-8 representan los dos primeros caracteres del SHA/UUID de origen.
La inserción puede cambiar páginas de ese prefijo, no las de prefijos ajenos.
No se cambia el formato ni se exige esta división al lector: estados anteriores
siguen verificables. Regresión con 1.200 filas verifica que las 6 páginas de otros 3
prefijos mantienen exactamente su SHA después de una alta. La relectura global
Room y la reutilización/caché de páginas en publicación siguen pendientes de
medir a 160k con metadatos representativos, junto con límites totales del manifiesto.


## Reconciliación global preparada, todavía no activada

CatalogueIdentityIndex valida las entidades y almacena identidades en un SQLite
privado temporal (caché de 4 MiB), con UUID/hash únicos y alias globales. Dentro de
una sola transacción Room se aplican primero las bajas, se resuelven identidades
contra el destino consistente y se reproducen las páginas verificadas. No se
materializa un mapa de los 160k libros en memoria. Padres y referencias usan los
alias de todas las páginas; las notas/versiones de libros excluidos no resucitan.
Las reglas de conciliación siguen en RestoreIdentityPlanner y BackupManager.

CatalogueRestorer es solo de metadatos: rechaza ORIGINALS y no sustituye el
historial independiente. Cada página se vuelve a verificar antes de su uso.
Cualquier fallo revierte la transacción completa. BackupManager difiere la
retirada de copias privadas al índice hasta que termina el commit global; nunca
retira originales remotos. Cancelación tras commit puede conservar una copia
privada sobrante, nunca justificar la pérdida de un original. El índice temporal
se elimina al cerrar y no funciona como diario remoto ni coordinador.

Siete pruebas Android preparadas cubren referencias cruzadas, repetición,
conservación de copias/notas, UUID ambiguos y rollback tardío con archivos.
Pendiente compilación y ejecución CI de este incremento. La integración con
SharedLibrary, compatibilidad entre dispositivos y mediciones Android a escala
siguen siendo condiciones anteriores a activar el formato.


## Migración desde el catálogo anterior — candidato verificable (06/12/2026)
`SharedLibrary.publishLegacyMigrationCandidate` reutiliza el inventario legado verificado y su reconciliador, en una Room privada nueva en disco (no la base real del dispositivo). Rechaza secuencias ambiguas, inventarios incompletos y libros activos sin al menos un original comprobado por SHA-256/tamaño; conserva aliases verificables mediante índice SQLite. Reutiliza reconciliación de bloques de historial. Exporta/publica V4 mediante el transporte existente, sin retirar estados anteriores ni originales ni crear un puntero activo. Compara los documentos de estado observados antes/después; un listado estable NO demuestra exclusión de escritores ni CAS. Una modificación visible interrumpe la entrega del candidato. Las páginas inmutables ya escritas permanecen reutilizables. La función no se ejecuta automáticamente, ni habilita Windows de producción; falta migración coordinada y recepción/publicación rutinaria. Prueba `SharedLibraryJourneyTest.legacyMigrationCandidatePreservesTwoWritersOriginalsAndHistory`: dos escritores previos, EPUB/MOBI, nota/argumento/posición/historial, recuperación V4, original corrupto del mismo tamaño y cambio de listado, conservación por hash de todos los archivos previos. CI pendiente.


## Anuncios inmutables de escritor (candidato, no activado)
`SharedPagedHeads` publica un anuncio pequeño con identidad de escritor, secuencia y manifiesto, protegido por SHA-256 en el nombre. Publicar las páginas y releer el manifiesto antes del anuncio. Cada escritor conserva su propia secuencia; el lector selecciona la última de cada uno (no un ganador global). Rechazar secuencias duplicadas, anuncios dañados, versiones desconocidas o manifiestos ausentes. Los anuncios son declaraciones: el lector aún debe preparar y verificar cada generación y reconciliarla con Room y estados legados antes de publicar. No existe bloqueo distribuido ni prueba de actualización de otros dispositivos; conservar todos los anuncios históricos y no habilitar producción. Pruebas independientes A/B, repetición, interrupción, corrupción y ausencia de manifiesto. Pendiente CI e integración de reconciliación y coordinación de migración.


## Ciclo conjunto de reconciliación (candidato, no activado)
`SharedLibrary.reconcilePagedCandidate` conecta estados legados y las cabezas paginadas visibles en Room privada temporal; valida manifiestos y semántica, unifica recibos exactos en SQLite (conflictos de tamaño rechazados), descarta recibos de identidades no activas, exige original listado sin confundirlo con verificación de bytes y reconcilia historial antes de publicar. Comprueba cambios visibles de catálogo legado/cabezas. Conserva originales, estados y páginas históricos; no modifica Room real. Prueba conjunta con escritor legado y paginado, recibo repetido, nota/argumento/posición, repetición y manifiesto corrupto. Pendiente CI. No conecta todavía cola Windows, descargas ni publicación rutinaria: no activar producción.


## Recepción Windows explícita en ciclo paginado (candidato)
`reconcilePagedCandidate(..., pcHandoff=...)` acepta el paquete validado de hasta 32 identidades; excluye bajas y hashes ya existentes mediante consultas acotadas, verifica SHA/tamaño del nombre exacto de cada original nuevo, y añade únicamente los metadatos de nuevas identidades. Publica carátulas nuevas verificadas sin sustituir las anteriores. Prueba con el paquete real de la fixture Windows, ausencia/corrupción del original, alta, repetición, nota/argumento/posición y carátula anterior. Conserva el paquete original: no se retira ni se marca recibido por un dispositivo físico; falta integración con cola/Room real, protección de escritores antiguos y transferencia Windows de producción. CI pendiente.


## Recepción agrupada y replay Room (candidato, 07/12/2026)
`receivePagedWindowsCandidate` descubre los envíos visibles y ejecuta una única reconciliación/publicación para todos; cada ZIP se prepara y libera por separado, sin materializar todos los metadatos de entrada. Tras confirmar el anuncio, restaura la generación verificada en la Room suministrada (reconciliación normal, preservando posiciones más recientes). No elimina solicitudes, no las marca recibidas ni activa WorkManager. Un paquete corrupto impide anunciar un catálogo parcial; el reintento conserva todos los envíos y vuelve a comprobar los pendientes. Prueba de 66 envíos/526 libros, tamaños desconocidos, corrupción del último, una generación, 526 comprobaciones de bytes de originales nuevos, repetición sin duplicados y posición local posterior. Pendiente CI. Limitaciones: relectura de paquetes retenidos, reintento de lote completo ante corrupción, escritura local/descarga y coordinación de versiones antiguas todavía no conectadas; no activar en producción.


## Activación en la sincronización rutinaria (07/12/2026)
`syncMetadata` ejecuta, bajo el mismo mutex, el ciclo legado (mientras su estado
quepa: mantiene a los APK antiguos) y después `syncPagedStore`:
fusiona estados legados, todas las cabezas visibles, **la Room local** (exportada y
reproducida con el mismo transporte/restaurador verificado) y todos los envíos
Windows visibles en una Room privada; publica la cabeza de este dispositivo;
restaura la generación verificada en la Room real; reconcilia historial
(`SharedReadingHistory`, que también publica bloques locales) y retira los envíos
que este dispositivo puede retirar (`mayRetire`, cola IA del destinatario).
- Salto: huella de estados legados, cabezas, envíos, propietario y revisión local;
  sin cambios no se lee ni publica nada.
- Recibo de libro publicado por este dispositivo sin recibo previo: documento con
  nombre exacto y tamaño conocido idéntico (misma política que Windows; descarga verifica).
- Estado legado lleno: `LegacyCapacityExceeded`; el ciclo paginado pasa a ser la
  única ruta (sus errores bloquean como antes) y el trabajador Windows legado cede.
  Con el legado sano, un fallo paginado se registra en `paged_status` sin bloquear.
- Compatibilidad: el importador Windows sólo supera la capacidad legada cuando cada
  propietario con estado legado tiene cabeza íntegra (SHA y manifiesto visibles);
  un APK antiguo mantiene el tope legado. Límite paginado ofrecido: 200.000 libros.
- Pendiente: caché local de páginas por contenido (hoy cada ciclo con cambios
  descarga las páginas de las cabezas), medición en dispositivo real a 160k y
  búsqueda/lista Room paginada.
- Prueba: `productionPagedSyncPublishesLocalChangesAdoptsWindowsAndSkipsWhenUnchanged`
  (A/B, nota/posición/libro local, envío Windows adoptado sin leer originales y
  retirado, salto sin cambios, convergencia y conservación de originales).

## Caché verificada de páginas (07/12/2026)
Las páginas son inmutables y su nombre es su SHA-256. `SharedPagedCatalogue.pageCache`
(cacheDir/bia-catalog-pages, activa sólo durante `syncPagedStore`, máx. 768 MiB, LRU)
guarda copias que sólo se usan si tamaño y SHA coinciden; una copia dañada se ignora,
se borra y se descarga de nuevo. Publicar siembra la caché con las páginas propias.
La relectura previa al anuncio lee de Drive las páginas subidas en esa publicación;
las ya existentes (verificadas por quien las publicó) pueden validarse con la copia
local. Prueba `pagedSyncReusesVerifiedPageCacheAndOnlyDownloadsChangedPages`:
republicar sin cambios = 0 lecturas remotas; segundo dispositivo descarga una vez y
después sólo páginas cambiadas; copia dañada reparada; expulsión por tamaño.
Limitación previa, no introducida aquí: `MetadataReconciler` nunca sobrescribe
título/autor de un libro existente desde otro dispositivo (salvo valores genéricos),
igual que la sincronización legada; los títulos no tienen marca de tiempo.
