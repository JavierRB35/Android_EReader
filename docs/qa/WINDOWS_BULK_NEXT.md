# #193 — continuidad activa (06/12/2026)

Objetivo activo: completar el encargo de Texto pegado.txt, no detenerse en el
candidato. El propietario autorizó prioridad de #193 sobre #194 anterior y hará
aceptación física Windows 11 + dos Android cuando estén listos los ejecutables.
No tocar datos reales ni fusionar WIP. PR #195 borrador. Fuente única: GitHub.

## Estado de código

- Main incorporado: `a5c232c055ca6bedebd71eb261f15a9f72b54b00`, #196/#194.
  Código de lectura bajo demanda conservado íntegro; único conflicto documental
  resuelto manteniendo ambos registros.
- Remoto `feature/windows-bulk-160k-20261206`:
  `77d824d8b12767b5190f9ae7fe36ea2b0138538b`, verificado, PR sin conflictos.
- Commit local posterior `10489f1822c7c855a7a2ef837cf0ab1fa3ef576f`: benchmark Room
  opt-in y documentación actualizada. Pendiente push para no cancelar CI anterior.
- `scripts/__pycache__/` es caché local generada, no incorporar.
- Sin releases ni merge de #193. `Journal.transfer()` sigue bloqueando producción.

## CI y evidencia

- `b1bde3ce6afb7ca7e318dc7df8c05bf6ad576dbe`: 7/7 workflows SUCCESS.
  Windows 47639177199 con EXE candidate.2, self-test 16/16 y PNG inspeccionado:
  `docs/qa/evidence/windows-bulk-193/windows-b1bde3c.png`. No es entrega final.
- `1293364`: guardia SQL del test confundía SELECT interno de invalidación Room
  con lectura global del catálogo. Corregida únicamente esa excepción interna;
  todas las comparaciones de datos/índices se mantienen.
- `a6a08ae9e6e499e63fbcd9d9e3a20c6dad4fd905`: 6 workflows SUCCESS; general
  47641289920 termina 197/198. XML del exportador 3/3 correcto: comparación íntegra
  1.001 libros/14 tablas e índices 5,444 s; escritor concurrente 0,830 s;
  cancelación 0,253 s. Artefacto 15984487840 descargado y SHA comprobado:
  `d9950ab0e54d3e57fa05489eac936d56042a75dd47d02561f793e941fe8b3210`.
- Fallo general a6: SavedAnnotationModalDeviceTest.scrollingParentOpensNoteAfterChildConsumesTouchAndSpansDisappear.
  Traza: tap solicitado 320 ms, real 403 ms, despacho DOWN 82 ms, umbral largo
  400 ms. Helper dormía 320 ms adicionales al despacho; fe16fbf conserva el plazo
  absoluto de 320 ms, eventos reales y aserciones; detecta explícitamente exceso
  del umbral. Sin reintentos. Pendiente confirmar en nuevo CI.
- CI de 77d824d terminó 7/7 SUCCESS (XML general 208/208); runs: general 47643173538, quality 47643173526, startup
  47643173640, Scriptura 47643173518. Windows 47643173490, anotaciones
  47643173507 y lectura 47643173536 ya SUCCESS. Consultar resultados actuales.
- Local tras replay suspendido: CataloguePagesTest 9/9, 5,076 s, Kotlin 2.0.21,
  objetivo JVM17/JRE21, heap192 MiB. No equivale a Android/Drive.

## Trabajo Android preparado

CataloguePages: páginas 256 filas/1 MiB, manifiesto 2 MiB/8.192 páginas,
SHA-256, límites, staging/reverificación, prefijos que estabilizan páginas ajenas.
CatalogueRows: usa entidades y serializadores BackupCodec sin perder campos.
CatalogueExporter: 14 consultas por clave, lotes SQL32, una transacción Room,
fsync privado, cancelación segura. No activado en SharedLibrary.

CatalogueIdentityIndex y CatalogueRestorer (0128915, incluido en 77d824d):
índice SQLite privado temporal, UUID/hash únicos, alias globales y exclusión por
bajas, padres resueltos entre páginas, una transacción Room para todo el replay.
Consulta relaciones por IDs en lotes; rechaza versión UUID con contenido distinto.
Difiere retirada de copias privadas hasta commit global. Siete regresiones Android
nuevas en CatalogueRestoreDeviceTest; revisar XML y corregir antes de avanzar.
No hay integración de ORIGINALS/historial en esta ruta; rechazo explícito.

Benchmark 10489f1: CatalogueStressDeviceTest, defecto 100 en suite general;
manual por android-startup-smoke.yml input catalogue_volume (0 = startup normal),
100/1k/10k/50k/160k/200k. Dos Room en disco, metadatos diversos y UUID/SHA distintos,
exportación/staging/restore/reexport/repetición; compara todas las referencias
rango/recuento/bytes/SHA. Registra fases, manifiesto, filas por sección y picos
Java/PSS muestreados cada segundo. No son EPUB ni SAF/Drive. Aún no ejecutado.
Script valida volumen/status, extrae evidencia y SHA del commit. Sintaxis shell,
YAML y diff verificados. No publicar cifras antes de ejecutar.

## Estrés PC ya completado — no repetir

`/workspace/bibliotecaai-stress-193`, log adyacente; todos los niveles de EPUB
pequeños reales 100/1k/10k/50k/160k/200k, 200k hashes distintos. 339.229.814 bytes,
158.416 carátulas extraídas, 40.000 ausentes y 1.584 dañadas; RSS42.876 KiB.
200k copias verificadas completas, muerte real tras100k y reanudación, comparación
de TODOS los hashes fuente/destino. 200k remote_pending, cero confirmados remotos.
6.250 ZIP, todas las entradas/metadatos y158.416 miniaturas comparados por hash.
Ver informe/evidencia permanente `WINDOWS_BULK_STRESS_20261206.md` y JSON en
`docs/qa/evidence/windows-bulk-193/`. Procedencia: análisis c66b538; primera copia
con reserva atómica corregida, reanudación f87eddd. No atribuir todo a HEAD nuevo.
Mínimo v2 para160k:78.210.409 bytes;200k:97.790.761 frente16 MiB, sin notas.

## Próximos pasos obligatorios

1. Revisar CI exacta77d824d; extraer XML siete pruebas nuevas y traza del tap.
   Corregir fallos; no deshabilitar pruebas ni inferir Drive físico de emulador.
2. Publicar benchmark cuando termine CI anterior, validar base100 y ejecutar
   progresivamente volúmenes grandes. Medir/revisar límites del manifiesto con
   metadatos representativos antes de activarlo. No repetir estrés PC200k.
3. Integrar recibos/historial, caché/índices de almacenamiento y lectura incremental;
   evitar inventarios globales repetidos y preservar lectura bajo demanda #194.
4. Resolver compatibilidad/migración y mantenimiento de escritores con acuses de
   dispositivos; SAF no ofrece CAS ni bloqueo distribuido. Conservar cambios
   offline/estados antiguos. Ningún marcador ignorado por clientes antiguos
   constituye exclusión acreditada.
5. Integrar Windows con el mismo contrato, confirmaciones remotas por identidad,
   auditoría/reparación/portadas, UI y recuperación completas. Windows no debe
   reescribir snapshots Android ni ser otra fuente de verdad.
6. Medir navegación/búsquedas/scroll/covers/descarga en Android160k; las consultas
   actuales de UI siguen materializando listas. Las pruebas Room no prueban UI.
7. Gates, ejecutables completos, versión/checksums/enlaces, aceptación física
   progresiva del propietario e integración/publicación según el encargo.

Objetivo Codex activo. No hay bloqueo externo sostenido ni aprobación técnica
ordinaria pendiente. Historia detallada en DEVELOPMENT_STATE/REGRESSION_REGISTER;
este documento conserva sólo el estado operativo vigente.


Último avance: 77d824d 7/7 SUCCESS, XML general208/208; siete reconciliaciones
correctas y modal corregido. Evidencia JSON permanente. Nuevos cambios PC por origen
Drive/local: stat temporal reintentable, estado previo conservado ante caída del
proveedor; dos pruebas sintéticas. Candidato .3. Publicar estos cambios con benchmark.

Nuevo contexto del propietario (conservar privado): origen Windows raíz en unidad
G: montada por Drive y posible copia local. Carpeta Drive autorizada sólo como
origen de consulta; inspección reveló biblioteca/autor y _Otros, con indice.csv.gz
que aporta filename/sha256sum/size/title/authors/description/labels/published/
pagecount/serie/serieseq/libid. Archivo privado descargado fuera del repo en
/workspace/private-source-inspection/indice.csv.gz; audit-summary.json y SQLite
local. Índice152.080 filas, hashes/rutas declarados distintos; NO verifica libros
reales ni inventario Drive. Integrar lector incremental validado en disco y
contraste por SHA/tamaño antes de aprovechar campos. No publicar CSV ni registros
reales en GitHub. No descargar el ZIP web de2,19 GB ni originales en masa.

## 07/12/2026 — importador Windows frente a la biblioteca real (550201e)

- Objetivo confirmado por el propietario: importación de ~160.000 libros
  (origen local completo: 152.080 EPUB, 151 GiB). Drive declara 400 GiB, 269 GiB libres.
- Inspección de solo lectura de la biblioteca real (`pc_importer.py --inspect`, 0,9 s,
  sin hashes, descargas ni escrituras): 1 propietario, generación 292, 524 libros,
  524/524 recibos visibles por nombre y tamaño, 0 originales sin recibo, 4 bajas,
  estado 1.669.507 bytes (3.187 bytes/libro). **Capacidad del contrato legado: 4.213 libros.**
- Consecuencia: `import_selection` se detiene antes de copiar más libros de los que
  admite el estado monolítico Android (16 MiB · 0,9 / 10.000 recibos, contando
  envíos pendientes); reintentar reanuda sin duplicar. Prueba permanente.
- Eficiencia: un índice de destino por ejecución; originales publicados se aceptan
  por recibo nombre+tamaño sin releer bytes (#138; `verify_existing` para auditoría);
  metadatos sólo de libros enviados. Medido con 1.169 EPUB reales en destino local
  aislado: 112,9 s → 50,2 s; repetición 34,2 s → 3,4 s. `Journal.refresh_destination`
  aplica la misma confianza en recibos (`full_hash` conserva la auditoría).
- 50 pruebas Python locales OK; autocomprobación GUI OK. No se ha escrito en la biblioteca real.

### Camino crítico para 160.000 (no resuelto)

1. Activar en producción el catálogo paginado (#206–#208 hoy sólo `internal`/pruebas):
   sincronización rutinaria, descargas y publicación de cambios locales.
2. Compatibilidad: un APK antiguo sólo lee el estado legado. Antes de superar la
   capacidad legada, todos los Android deben tener la versión paginada; el importador
   debe exigir cabecera paginada acreditada y no limitarse al tope legado.
3. Interfaz Android a 160k: `searchDocuments`/`LibrarySearch` materializan y filtran
   todo en memoria; requiere consulta/paginación en Room (FTS) antes de la importación.
4. Ejecutables, versión, aceptación física (Windows + dos Android) por lotes crecientes.

### Hecho a continuación: adopción Windows sin descarga (decisión del propietario 07/12)
- Android acepta originales Windows por nombre exacto + tamaño conocido sin leerlos
  (legado y paginado); la descarga verifica SHA-256. Windows declara el nombre instalado.
  Ver REGRESSION_REGISTER. Siguiente en el camino crítico: punto 1 (activación del
  catálogo paginado en sincronización/descargas/publicación) y punto 3 (búsqueda Room).
- 07/12: catálogo paginado conectado a `syncMetadata` (ver SHARED_CATALOGUE_PAGES
  «Activación»); puerta Windows por cabezas de todos los escritores legados.
  Biblioteca real hoy: modo legado, 1 dispositivo sin cabeza (se publicará al
  instalar la nueva APK). Siguiente: caché de páginas y búsqueda Room paginada.

### 07/12 — biblioteca grande en Android (capa de datos; pantalla pendiente)
Medición Pixel 7a API 34 emulador, heap app 192 MiB (`LibraryScaleDeviceTest`,
`-e libraryVolume`): flujo actual `searchDocuments`+`LibrarySearch` a 20k = carga
1,8 s, índice 16,5 s, 90 MiB; **a 160k OOM**. `LibraryIndex` (FTS4 unicode61 sin
diacríticos + tabla de orden indexada, ambas mantenidas por triggers, fuera del
esquema Room, reconstruibles): 160k en caliente inicio 17 ms, «garcia» 22 ms, término
casi universal 300 ms, recuentos ≤40 ms, heap ≈0; en frío primera consulta 0,7–2,2 s.
Construcción inicial 33 s; con triggers activos durante la carga 160k: 163 s frente a
82 s (+~0,5 ms/libro, una vez). `LibraryIndexDeviceTest`: acentos, prefijos, 9 filtros,
relevancia, triggers (incluye renombre de etiqueta y borrado), ventanas sin duplicados,
reconstrucción. Modo grande (>5.000 libros) sin tolerancia a erratas ni subcadenas
internas; bibliotecas pequeñas conservan LibrarySearch íntegro.
Siguiente: conectar MainActivity (ventanas al hacer scroll, opciones de filtros por
consulta, ediciones agrupadas por ventana, modo central) y mejora visual.
- 07/12 b55043b + siguiente: pantalla de biblioteca conectada (vista completa >5.000
  libros por ventanas de 300 al hacer scroll; vista del dispositivo sólo copias
  locales con LibrarySearch íntegro; filtros por SQL; ausentes por lotes).
  Ajustes visuales: título autoajustable, cabecera compacta, texto de biblioteca
  vacía actualizado (sin PDF). Captura: evidence/windows-bulk-193/library-home-20261207.png.
  UI 29/29 en emulador. Pendiente: caché de páginas, APK y aceptación física.
