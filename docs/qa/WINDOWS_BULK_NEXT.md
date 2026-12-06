# #193 — continuidad activa (06/12/2026)

Objetivo activo en Codex: completar misión, no detener en este candidato. El
propietario autoriza prioridad de #193 sobre el encargo ANTERIOR #194 y hará prueba
física Windows 11 + dos Android cuando estén listos los ejecutables. No tocar datos
reales ni fusionar WIP. PR #195 borrador. Main sigue ddc8d06c.

## Estado exacto

- HEAD remoto de trabajo: f87edddbc1dd7b6df70b528ad129a6fdcf26874e.
- c66b538 pasó Windows 47635826657, quality 47635826538 y startup 47635826456.
  EXE descargado/verificado en `/workspace/deliverables/windows-bulk-candidate/`;
  SHA256 03f0459ff448d965f76fd9c12ad8c00696dd5e021a816558fa6a6984cf18dea3.
  Candidato anterior; no distribuir como final.
- f87eddd: anotaciones 47636668902 SUCCESS. Quality 47636668846,
  startup 47636668937 y regresión general 47636668888 seguían ejecutándose.
  Consultar estado exacto; conservar resultados Android si cambios posteriores solo
  afectan PC/documentación (sin eludir los gates del repositorio).
- Windows 47636668867 FALLÓ en test_foreign_database_is_rejected_without_writing,
  WinError 32 al limpiar fixture. `with sqlite3.connect` no cierra conexión.
  Corrección LOCAL pendiente de commit: `contextlib.closing` y transacción anidada;
  no cambia producción ni aserciones. Test focal local correcto. No volver a correr
  SHA fallido; publicar corrección cuando termine CI del SHA actual, comprobar nueva
  build/GUI/PNG. Leer logs reales si surge otro fallo, no relajar test.
- Nuevas pruebas Android están en BackupRestoreInstrumentedTest, incluida en
  scripts/android-startup-smoke.sh. Restauración consulta identidades en lotes de 400,
  conserva transacción/planificador. Todavía NO resuelve catálogo 10k/16 MiB.

## Ensayo intensivo terminado

Comando lanzado en sesión exec 58892:
`python3 -u bulk_stress.py --work /workspace/bibliotecaai-stress-193 --transfer`
Log: `/workspace/bibliotecaai-stress-193.log`. No volver a lanzarlo sobre la misma
ruta. Si la sesión ya terminó, leer resultado antes de repetir. Archivos sintéticos
pequeños, sin Drive. Ya pasó análisis de todos los niveles: 200.000 hashes distintos,
339.229.814 bytes originales, 158.416 carátulas extraídas, 40.000 ausentes y 1.584
dañadas; RSS máximo 42.876 KiB. 49.080.957 bytes de miniaturas en diario.
La copia local llegó a 100.000 originales verificados, proceso terminó con código
73 y fue relanzado automáticamente; resultado final 200.000 remote_pending.
Debe acabar 200.000 remote_pending y cero completed, todos los hashes fuente/destino
comparados sin muestreo. Leer results.json y errores, comprobar paquetes/duplicados,
exportar evidencia final a docs/qa con alcance exacto. No confundir con aceptación
remota o reinicio físico Windows. Las copias iniciales usan c66b538 y el arreglo
atómico de reserva de lote; reanudación usa f87eddd. Registrar ese alcance, no atribuir
la ejecución completa a un SHA único distinto. No se modificó el validador EPUB
entre fases; fixes posteriores de diario no cambian bytes transferidos.

## Evidencia del límite legado

Nuevo script LOCAL `tools/calibre-migrator/measure_legacy_catalogue.py`, pendiente
commit. Calcula bytes exactos de un estado v2 mínimo sin materializarlo completo.
Contrastado contra serialización real independiente de un libro (599 bytes).
`/workspace/bibliotecaai-stress-193/legacy-capacity.json`: 160k requieren al menos
78.210.409 bytes; 200k, 97.790.761, sin notas/argumentos/organización. Límite 16.777.216.
Añadir a informe y guardar script. No es benchmark Android ni prueba física.

## Trabajo pendiente, no ocultar

1. Acreditar nuevo HEAD Android y corregir Windows; capturar/revisar imagen real
   del EXE. La herramienta Cloud Desktop falló por runtime; no hubo inspección UI
   local. El screenshot se genera ahora en self-test Windows mediante ImageGrab.
2. Hito 3 mayor: catálogo compartido por bloques/manifest, publicación recuperable,
   lecturas y reconciliación incrementales con memoria acotada; conservar datos,
   tombstones, snapshots antiguos, rollback y compatibilidad/migración. No limitarse
   a aumentar constantes 10k/16 MiB ni concatenar los bloques en memoria.
3. Coordinar escritores PC/Android (mantenimiento verificable o equivalente), sin
   inventar CAS/atomicidad de Drive ni convertir lock local en lock remoto.
4. Confirmación independiente de originales, catálogo y miniaturas desde Android;
   production transfer sigue rechazado en Journal.transfer. Rehearsal solo funciona
   en carpeta vacía marcada y separada de biblioteca real.
5. Paginación/rendimiento de Android a 160k, recuperación/carátulas remotas y
   metadatos ampliados; informes de auditoría completos y UI final. Existen campos
   en diario que el contrato Android actual aún no consume.
6. Pruebas finales/CI, integración main y EXE/APK con versión/firma/checksums. El
   propietario realizará aceptación física progresiva cuando estén listos; no usar
   biblioteca real de 160k como ensayo inicial. No declarar tarea completa antes.

Mantener GitHub fuente de verdad y registrar avances. No modificar rama ajena de
#194/#196; revisar su estado real para integrar sin perder lectura bajo demanda.

## Actualización posterior acreditada

Ensayo completo terminado con código 0: 200.000 originales (todos los SHA comparados),
6.250 paquetes y 158.416 miniaturas verificadas íntegramente. Evidencia permanente:
`docs/qa/WINDOWS_BULK_STRESS_20261206.md` y JSON adyacentes. No repetir el ensayo.
f87eddd: quality, startup y anotaciones SUCCESS. General 47636668888 falló 1/194:
SavedAnnotationModalDeviceTest.scrollingParentOpensNoteAfterChildConsumesTouchAndSpansDisappear,
NoMatchingViewException «Tu anotación». XML descargado e inspeccionado: TextView
seleccionable tiene foco, sin modal. Causa aún no acreditada; antecedente ya figura
en registro #172. No atribuirlo a BackupManager ni declarar corregido/reintentar
hasta verde sin diagnóstico. Windows: fixture corregido, 16/16 local.


## Último incremento preparado
1a034d8 publicado, Windows47638053573 SUCCESS; EXE y PNG descargados en
/workspace/deliverables/windows-1a034d8, checksum en estado vivo. PNG revela pie
solapado por barra de tareas; bulk_app ahora usa área útil y reserva pie/estado,
versióncandidate.2, pendiente nueva build. Conservar evidencia del fallo visible.
CataloguePages y sus ocho pruebas JVM correctas localmente (5,247s, Xmx192m).
No activado ni integrado con Room; siguiente paso concreto en
SHARED_CATALOGUE_PAGES.md. Prueba Android añadida al script startup, aún sin CI.
Compilador Kotlin2.0.21 y dependencias locales en /workspace/kotlin-check; clases
compiladas ahí. No Android SDK local. PlatformNoteTap solo añade diagnósticos para
fallo del modal, sin cambiar gesto/aserciones. No dar por resuelto por una pasada.


## Continuidad tras reconexión (06/12/2026)
El entorno se desconectó y recuperó sin perder el commit local 067c242. Se comprobó
HEAD local y remoto antes de repetir operaciones: remoto seguía 1a034d8, ningún
push interrumpido. Main permanece ddc8d06c. Publicar estos commits y validar nuevo
HEAD antes de dar por acreditados transporte Android o ajuste de pantalla.

1a034d8 terminó: Windows47638053573, quality47638053515, startup47638053593 y
anotaciones47638053714 SUCCESS. General47638053516 otra vez193/194, esta vez
AutomaticDictionaryGestureDeviceTest.longPressShowsPanelAndBackDismissesItWithoutLosingNativeSelectionActions:
«Back must dismiss the dictionary», el panel seguía presente. Antecedente idéntico
en REGRESSION_REGISTER #172/HEAD6dd69d6. El modal anterior no falló esta vez;
no deducir solución de una pasada. Diagnosticar foco/selección/back y tiempos sin
eliminar ni reintentar automáticamente las aserciones. Nuevo BiaTestTap registra
estos datos. Publicación de avance en #193, comentario7455943677; PR195actualizada.

Siguiente unidad: integrar exportación Room por clave y validación/reconciliación
atómica entre páginas; después lector/productor Windows del mismo contrato y
coordinación. No activar v3 ni producción con adaptadores incompletos. Ver diseño.
El objetivo Codex sigue activo. No hay bloqueo externo sostenido ni nueva aprobación
necesaria. Usuario hará aceptación física cuando los ejecutables completos estén listos.


## Último estado (exportación preparada)
Remoto b1bde3c terminó con 7/7 SUCCESS; todos los runs exactos en estado vivo. PNG Windows
corregido ya inspeccionado y copiado al repo. No hace falta repetir esa build sin
cambiar sus fuentes. Nuevos archivos CatalogueExporter, CatalogueRows y pruebas:
exportación acotada desde Room de metadatos dentro de transacción, no activada ni completa
sin recibos/historial. BackupDao añade 14 consultas por clave; comprobar compilador Room
acepta comparaciones de tuplas y EXPLAIN Android usa un índice. Encoder ahora permite
productor suspendido; ocho pruebas locales siguen correctas. Cinco pruebas JVM y tres Android
nuevas pendientes de CI. No hay SDK Android local; pruebas de app en CI. Mantener todos los
campos y contenido existentes, no activar v3 antes de remapeo global y rollback.


## Siguiente corrección en preparación
1293364: quality correcto; startup 128/129 por guardia SQL demasiado amplia,
no fallo de datos demostrado. Fuente Room 2.6.1 InvalidationTracker hace SELECT *
del registro interno de IDs sin LIMIT. Guardar toda comparación de datos/índices,
excluir únicamente room_table_modification_log; ahora se exige cobertura de las 14
tablas. Cancelación 0,226 s y escritor concurrente 0,602 s correctos en XML verificado.
General 47640317320 terminó 197/198: mismo único fallo de guardia SQL en
CatalogueExportDeviceTest. Ningún fallo adicional de gesto. Todos los workflows
de 1293364 han terminado; publicar corrección y partición estable juntas.

Encoder preparado con límites adicionales por prefijo (primeros 5 caracteres de
clave); evita desplazar páginas de otros grupos al insertar una obra. Suite9/9
local 5,321 s, incluido 200k. Cambio pendiente de CI. No repetir estrés de copias 200k.
Para siguiente integración: no invocar restoreJson por página sin mapa global ni
permitir borrados locales antes de commit global. BackupManager ejecuta limpieza
tras su propia transacción; anidar sin diferir efectos rompería rollback. Índice
local en disco para IDs/hashes/exclusiones, mapas de libros/categorías/etiquetas y
notas de libros dados de baja. Reutilizar RestoreIdentityPlanner, resolución de
conflictos y códecs, consultas dirigidas; conservar rutas privadas y tombstones.


## #193 — reconciliación paginada preparada (06/12/2026)

- HEAD anterior `a6a08ae9e6e499e63fbcd9d9e3a20c6dad4fd905`: Windows, quality Android, startup, anotaciones, lectura y Scriptura SUCCESS. General `47641289920` termina 197/198: reincide `SavedAnnotationModalDeviceTest.scrollingParentOpensNoteAfterChildConsumesTouchAndSpansDisappear`, falta «Tu anotación». No atribuirlo a catálogo ni considerarlo resuelto por los otros controles. Exportador supera la guardia SQL corregida; falta extraer XML individual.
- Implementado, aún pendiente de compilación/CI Android: CatalogueIdentityIndex temporal SQLite privado, alias globales de libros/categorías/etiquetas, exclusiones por bajas y notas; CatalogueRestorer reproduce metadatos completos en UNA transacción Room. Padres se resuelven antes de validar ubicaciones, incluso si vienen en otra página. Consultas de relaciones dirigidas y rechazo de UUID de versión con contenido distinto. No conectado a SharedLibrary; no modifica esquema ni biblioteca remota.
- Limpieza de copias privadas diferida hasta commit global: fallos tardíos/cancelación no pueden eliminar archivos de transacciones revertidas. Siete regresiones instrumentales nuevas: alias entre páginas/idempotencia/conflictos, bajas, UUID repetidos, relación tardía ausente, corrupción/cancelación tardía, versión incompatible y limpieza privada exacta. Pendiente ejecutarlas.
- Verificado localmente: CataloguePagesTest 9/9, 5,076 s, Kotlin 2.0.21, JVM objetivo 17, JRE 21, heap 192 MiB; sintaxis shell y diff sin errores. No es validación Android de las clases nuevas. Estrés PC 200k previo se conserva, no se repite.
- Pendiente: CI exacta del incremento, investigar diagnóstico del gesto intermitente, estrés Android real del catálogo, historial/recibos paginados, coordinación de escritores, migración compatible y publicación incremental, productor Windows/confirmación remota, UI final y aceptación física. PR #195 sigue WIP; no merge ni release parcial. #193 prioritario por autorización expresa; preservar #194 anterior.


## #193 — diagnóstico de gesto y actualización de base (06/12/2026)

Artefacto Android general a6a08ae `15984487840` verificado con SHA-256
`d9950ab0e54d3e57fa05489eac936d56042a75dd47d02561f793e941fe8b3210`.
XML: exportador 3/3 correcto (comparación íntegra/índices 5,444 s; concurrente
0,830 s; cancelación 0,253 s). Logcat del modal fallido: tap solicitado 320 ms,
real 403 ms, despacho DOWN 82 ms, umbral largo 400 ms. SavedMarkScrollView y
MarkedTextTap exigen duración menor que ese umbral. El helper sumaba el tiempo
de despacho a la espera completa. Se corrige la espera hasta el plazo absoluto
DOWN+duración solicitada; eventos reales, ruta de ventana y aserciones de modal
se conservan. Se añade fallo explícito si el runner excede el umbral corto;
no hay reintento ni timestamps ficticios. Pendiente CI de la corrección.

Reconciliador publicado en `012891586a54bb339f3cc397c413aa23ae7e8029`, remoto
verificado. No arrancó CI: PR en conflicto tras nuevo main `a5c232c` (#196,
lectura bajo demanda #194). Incorporar ese main preservando su código y ambos
registros; el encargo #193 sigue prioritario. No afirmar pruebas de 0128915.


## Medición Android preparada — siguiente incremento

`CatalogueStressDeviceTest` usa dos bases Room en disco y metadatos sintéticos
variados, identidades UUID/SHA distintas, notas/versiones, relaciones, categorías,
etiquetas, colecciones, posiciones, argumentos, clasificación, bajas y preferencias
analíticas. Inserta por lotes de 256, exporta, verifica staging, restaura, reexporta
comparando TODAS las referencias/rangos/recuentos/bytes/SHA y repite con cero altas.
No genera EPUB ni verifica Drive; no confundir con el estrés PC previo.

La suite general ejecutará 100 por defecto. Volúmenes 100/1k/10k/50k/160k/200k
opt-in mediante `android-startup-smoke.yml`, input `catalogue_volume`; `0` conserva
startup normal. El script específico exige resultado `passed` y volumen exacto,
recoge JSON, commit y diagnóstico. Registra tiempos por fase, bytes de páginas,
manifiesto, tablas y picos Java/PSS muestreados cada segundo (no máximo exhaustivo).
Preparado; aún no compilado ni ejecutado. Sintaxis shell/YAML y diff verificados.

HEAD combinado remoto `77d824d8b12767b5190f9ae7fe36ea2b0138538b`, PR sin conflictos.
CI en curso: general 47643173538, quality 47643173526, startup 47643173640,
lectura 47643173536, Scriptura 47643173518; Windows 47643173490 y anotaciones
47643173507 ya SUCCESS. No cancelar estos controles para publicar el benchmark;
revisar primero los resultados y corregir cualquier fallo del reconciliador.
