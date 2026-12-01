# #172 — Inventario vinculante de cierre AN-001–013

Orden del propietario del 30/11/2026. Este documento es el único inventario operativo de pendientes; sustituye listas parciales anteriores sin reducir el alcance aprobado en #172. No iniciar nuevos frentes ni nuevas ramas. Una sola PR (#173), una sola rama activa (`feat/reading-analytics-172`), un solo agente responsable. La anterior rama `feat/reading-analytics-172-next` queda congelada como referencia histórica, sin trabajo ni CI nuevos; todos sus commits están incorporados por fast-forward. Conservarla hasta verificar publicación y comprobar que no tiene trabajo exclusivo ni dependencias. Main de integración: f959c07d3fd8fb9dbb756a6346cb954f8926f957 (v0.1.260). No tocar ramas ajenas.

## Estado de partida y reglas

- HEAD anterior de PR d7623eb3: seis controles correctos; regresión global 46438139743 cancelada dos veces, no acreditada. El resultado previo 7/7 de 48cd067e es histórico, no prueba el nuevo árbol.
- Incorporados 83c98e77, bcb20d2d y 2b5a3658: índice de IDs remoto en SQLite, replay por lotes, integración de estados #179 y migración 8→9 sobre esquema publicado. Implementados, pendientes de CI del árbol consolidado.
- Las funciones ya implementadas y pruebas anteriores se reutilizan. «Por verificar» no significa reimplementar; comprobar la evidencia y cerrar, corregir únicamente defectos comprobados. No marcar completado por mera compilación.
- Estados por fila: PENDIENTE / EN CURSO / CERRADO (evidencia y SHA) / BLOQUEO (causa y alternativa). Mantener este listado cerrado; defectos descubiertos necesarios para satisfacer un criterio se registran dentro de su ID, sin añadir alcance. Aceptación física se registra separadamente tras publicación.
- Ejecutar en orden de dependencia. Cerrar el primer requisito pendiente con sus pruebas proporcionadas antes del siguiente; agrupar cambios coherentes antes de actualizar la rama. Si una prueba está ejecutándose, utilizar ese tiempo para revisar evidencia o preparar la siguiente unidad dependiente, no abrir otra rama ni iniciar frentes paralelos. No repetir controles verdes del mismo SHA. No cancelar pruebas sanas para cambios cosméticos.
- Usar pruebas JVM focalizadas, instrumentadas Room/EPUB/MOBI según riesgo y CI existente; reservar una regresión integral explícita para el candidato final. Los workflows automáticos y protecciones existentes se respetan: no se deshabilitan, falsean ni relajan. Si los disparadores automáticos ejecutan suites completas, no duplicarlas manualmente; agrupar commits y revisar la causa de los timeouts antes del gate final. No modificar infraestructura compartida sin justificación y coordinación.
- En cada ejecución el objetivo es cerrar al menos un ID con evidencia, no acumular commits. Si no es posible por un bloqueo real, acreditar el avance hacia su cierre y documentar causa, prueba y condición de desbloqueo; no inventar cierres. Registrar en #172 y actualizar estado vivo: ID, criterio, SHA, pruebas/resultado, pendientes y SIGUIENTE EJECUCIÓN (primer ID abierto, acción y éxito). No repetir informes de espera.
- Todos los requisitos deben quedar acreditados antes de fusionar/publicar. La prueba física del propietario queda pendiente de aceptación, no de desarrollo automático.

## Inventario cerrado (orden de ejecución)

| ID | AN | Estado inicial | Trabajo de cierre y criterio verificable | Pruebas focalizadas / evidencia |
|---|---|---|---|---|
| C01 | AN-002, 007 | CERRADO — ae1735b5 + 9bbfccbe | Migración v7→8→9 y v8 oficial→9; preservar estados #179, favoritos, catálogo, posición, notas y eventos; schema 9 auténtico generado por KSP versionado; replay por lotes atómico y colisiones. | ReadingActivityStorageDeviceTest, BackupRestoreInstrumentedTest, schema KSP y quality. |
| C02 | AN-007, 002 | CERRADO — 3cbc4713, 7/7 controles | Captura EPUB nativo/original y MOBI: primer plano, pantalla/pausas, rotación, cierre, reloj/DST, escucha y actividad visual adaptativa; acreditar captura diferenciada de navegación/anotación sin contabilizar espera o generar avance ficticio; corrección manual conserva original. | ReadingCaptureSessionTest, AdaptiveReadingEstimateTest, ReadingAdvanceTrackerTest, ReadiumReadingViewportDeviceTest, recorridos EPUB/MOBI, ReadingCorrectionTest. |
| C03 | AN-002, 007 | CERRADO — 7a1ea2c8, regresión 164/164 | Reconciliar offline A/B y restauración en tercera instalación, bloques inmutables verificados, idempotencia, conflicto/corrupción y datos al retirar copia; caché e índice acotados, sin archivo por evento ni duplicar tiempos de dispositivos. Acreditar escala del recorrido de sincronización, no solo el agregado. | ReadingHistoryBlocksTest/CodecTest, SharedLibraryJourneyTest, índice SQLite y replay por lotes. |
| C04 | AN-002, 012 | CERRADO — 2571bd5e, 7/7 y 166/166 | ZIP único existente: exportar, reemplazar y restaurar historial por páginas/bloques sin cargar todos los eventos; conservar originales, datos y revisiones anteriores, lectura de v1/v2, integridad, rollback ante conflicto y ausencia de bloques. Sin truncamiento ni pérdida por escala; documentar límites efectivos y verificar camino completo. | ReadingHistoryZipTest, CompleteBackupRestoreInstrumentedTest; volumen sintético multipágina, error tardío y recuperación. |
| C05 | AN-003 | CERRADO — b3053c6e, 22/22 específicas | Hora local/DST, día/semana/mes/trimestre/semestre/año/histórico/personalizado, filtros cruzados de dimensiones, comparación equivalente, medias móviles y estacionalidad; desconocido no equivale a cero. | ReadingDashboardViewTest, ReadingDimensionsTest, ReadingHourFilterTest, ReadingPatternsTest, ReadingAggregateTest. |
| C06 | AN-004, 007 | EN CURSO — ritmo/diagnóstico y marcas Leído, CI pendiente | Acreditar tiempo, sesiones/frecuencia, intensidad, continuidad, diversidad, anotaciones, avance/relectura observado, ritmo y finalización con diagnóstico trazable. Concurrencia y ausencia de evidencia explícitas, no inferir comprensión, no inventar velocidad ni finalización. | ReadingDashboardFactsTest, ReadingTimeAnalyticsTest, ReadingInsightsTest, ReadingActivityStorageDeviceTest (barrido espacial), pruebas específicas de ritmo/finalización si faltan. |
| C07 | AN-008, 001 | Implementado por verificar | Dashboard móvil/tableta utilizable: filtros cruzados, detalle por período/libro, gráfico/tabla, configuración y vistas guardadas persistentes, acceso desde Inicio/ficha; consistencia de métricas y exportación filtrada. | ReadingDashboardDeviceTest, ReadingDashboardViewTest, ReadingAggregateTest; revisar layouts y recreación. |
| C08 | AN-010, 011 | Implementado por verificar | Cartera cinco estados #179, cobertura real, pendientes/abandono/relectura sin penalizar referencia; diario/biografía y registro voluntario/histórico, sin fabricar fecha o duración, edición y sincronización. | ReadingInsightsTest, HistoricalReadingTest, ManualReadingTest, SharedLibraryJourneyTest, recorrido UI. |
| C09 | AN-005 | Parcial | Cartografía por autor/categoría/etiqueta/idioma/época y relaciones; reutilizar el contrato de anotaciones compartido y compatibilidad real con #174. Coordinar con su responsable sin asumir su alcance ni modificar su rama; no duplicar modelos. | ReadingBibliographicProfileTest, ReadingBookRelationTest, AnnotationRelationTest, ReadingInsightsTest, recorrido Conocimiento y reconciliación. |
| C10 | AN-006, 013 | Implementado por verificar | Objetivos opcionales, planificación adaptativa, escenarios, incertidumbre, validación retrospectiva sin fuga ni datos inventados; UI y persistencia/sync de objetivos y semanas confirmadas. | ReadingPlanningTest, ReadingForecastTest, ReadingGoalSyncTest, SharedLibraryJourneyTest, recorrido UI. |
| C11 | AN-009, 012 | Parcial | Analista Gemini/Groq BYOK bajo demanda: hechos locales, referencias válidas, recomendaciones de catálogo propio, consentimiento y claves fuera de exportaciones. Informes CSV/XLSX/PDF/JSON/Markdown, modelo/plantillas, originales/correcciones paginados, informes periódicos opcionales, comprobar Worker y salida real. PDF solo exportación. | ReadingAnalystRequestTest, ReadingHistoryExportTest, ReadingCorrectionExportTest, ReadingReportTest/DeviceTest, ReadingPeriodicReportsTest y comprobación Worker. IA física con clave del propietario pendiente tras APK. |
| C12 | AN-001–013 | Pendiente | Auditoría final de C01–C11; regresión integral sobre candidato único actualizado respecto a main, corregir causa de timeout/cancelación del gate 46438139743 sin omitir pruebas; todos los controles obligatorios/pertinentes verdes, aceptación automatizada integral. Fusionar #173 respetando protecciones y verificar CI de main, publicación oficial completa, firma, versión superior, checksum, notas, enlace directo y detección de actualización. Entregar APK y pasos físicos A/B, registrar pendiente y desactivar automatización en esa ejecución. | Evidencia por SHA, runs, release y enlaces; no publicar WIP ni entregas parciales. |

## Evidencia C01 — 30/11/2026

- HEAD ae1735b5776354e8f885b7da79664801a38f0005: quality 46475537420 SUCCESS, KSP debug/release. Artefacto 15404928182, schema 9 identityHash 6641f9e42f76ae89b79406be89de7f4b, SHA-256 bfb7ff1fabab033bd01fcb7cea73269fa87b4c7a4e01d6296e469cbcc6c68b46. Versionado en 9bbfccbe578422f4d86e2bcb28933ca84437ddd3; blob idéntico al artefacto 8938379945603513d9e7c98aeea144bd3592fc6c. Las 14 entidades v8 permanecen idénticas.
- Artefacto instrumental 15405288019 (run 46475537413): ReadingActivityStorageDeviceTest 11/11, BackupRestoreInstrumentedTest 7/7, CompleteBackupRestoreInstrumentedTest 2/2; migraciones v7/v8, reapertura, colisiones y rollback multipágina acreditados. Suite global 160/161, único fallo AutomaticDictionaryGestureDeviceTest; coordinar #175, no atribuir a C01 ni declarar gate global verde. Revalidar candidato final.

## Evidencia parcial C02 — 01/12/2026

- cb6f7a55: regresión general 161/161 (46523122835), Android 16 notas 7/7 (142216940836), quality/startup/editor/render verdes. Journeys 46523122810 falló por dependencias JUnit/Hamcrest no resueltas; API34 142216941372 cancelado tras 6/23. No atribuir fallos de infraestructura al código sin evidencia. No cerrar aún.
- Añadida prueba instrumental real MOBI de editor pasivo/activo y gesto horizontal con verificación Room. Pendiente CI exacta.

## Evidencia adicional C02 — 01/12/2026

- b68cedf2: 7/7 controles verdes, 162/162 global, 5/5 recorridos, 8/8 API36, 24/24 API34 interacción. Corrección del solapamiento verificada por la prueba instrumental MOBI original. Pendiente historia EPUB nativa/original y ciclo de vida.
- Nueva prueba `historyPersistsInBothEpubSurfacesAndExcludesStoppedActivity`, con SHA-256 real y persistencia Room. Pendiente CI. C02 permanece abierto.

## Cierre C02 — 01/12/2026

- HEAD 3cbc4713931dedc8ff51d53a70f1e736b54658ab, siete controles SUCCESS: 46603302021 (163/163), 46603301954 (6/6 recorridos), 46603301923 (API36 9/9 e interacción API34 verde), 46603302011 quality; resto verde. Cierre #172 comentario 7305151528. Pantalla apagada y TTS audible físicos pendientes de aceptación final. C01/C02 cerrados.

## Avance C03 — 01/12/2026

- Detectado riesgo: reconciliación publicaba filas faltantes incluso tras error de lectura/conflicto remoto; el índice incompleto no prueba ausencia de ID. Ahora no publica nuevos bloques si la lectura remota no es íntegra; mantiene filas locales y catálogo con HISTORY_PENDING. Nueva prueba instrumental real de 8194 eventos A/B y restauración en tercera Room, múltiples páginas/bloques, unión de tiempos, idempotencia, conflicto con bloque hash válido y recuperación. Pendiente CI, no cerrar C03 aún.

## Evidencia C03 — 01/12/2026, 10:12 CET

- HEAD d228ca75: 7/7 controles verdes, 164/164 regresión general 46610032615/job 142512574494; recorridos 6/6 tras reintento de dependencias, API36 9/9, API34 interacción 25/25, quality 46610032699. Acreditada reconciliación A/B de 8194 eventos, recuperación en tercera Room, conflicto sin publicación insegura ni pérdida y reintento idempotente. Índice SQLite 8193 IDs y replay multipágina acreditados en suite general.
- Cobertura restante: las pruebas de retirada anteriores comprobaban posición/nota pero no historial offline; el cache hit no comprobaba restauración que elimine una fila local. Se amplían las dos pruebas existentes (sin modificar producción) para exigir conservación del historial previamente publicado y pendiente al retirar el original, recuperación en otra Room, y replay de fila desde caché sin lectura remota. Pendiente CI del nuevo HEAD. No cerrar C03 hasta acreditarlo.

## Cierre C03 y avance C04 — 01/12/2026

- C03 cerrado técnicamente en 7a1ea2c8: 164/164 (46614541309), quality verde, API36 9/9, journeys verde tras HTTP429; interacción API34 cancelada, revalidar candidato final sin relajar gate. Cierre #7307265670. Drive real pendiente de aceptación física.
- C04: exportación ZIP lee Room por páginas de 4096 y prepara archivos temporales de bloques, mantiene solo descriptores y verifica cada bloque al escribir; importación previa a la escritura en transacción única con rechazo de colisión, preserva formato y rollback SAF. Prueba JVM 8195 eventos y daño de bloque temporal. Pendiente CI. Falta sustituir lectura/restauración del histórico completo por staging y replay acotados, incluyendo ZIP anterior y restauración en Drive. No cerrar C04 aún.

## Validación C04

C04 — 01/12/2026: HEAD 86e12187, quality 46623056083: 333 tests, 1 failed, 1 skipped; ReadingHistoryZipTest initializationError (InvalidTestClassError). La prueba expression-body infería retorno de assertThrows; se declara Unit explícito para JUnit4. Interacción API34 46623055773: ANR inesperado, preservado por el script; no se relaja control. Otros cinco workflows verdes. Pendiente validar nuevo SHA y completar staging/replay de restauración. INICIO #7308798559.

## Avance C04 — 01/12/2026, 12:19 CET

- HEAD 55c9b411: 7/7 controles SUCCESS, calidad 46630608653, global 164/164 (46630608525); se acredita exportación paginada y corrección de JUnit. ANR anterior no reproducido en nuevo HEAD.
- Nuevo incremento: lectura ZIP de producción con staging por bloque, índice SQLite temporal para detectar IDs repetidos y conflicto con histórico legado antes de mutar Room; revalidación por bloque y replay de 256 filas dentro de la misma transacción de metadatos/ediciones. Integrado en reemplazo del ZIP previo, restauración local y migración Drive. Compatibilidad con lector de fixtures; historia inline antigua sigue limitada por codec. Nueva prueba instrumental 8195 eventos, original verificado, conflicto último evento, daño temporal tardío, rollback completo y reintento idempotente. Pendiente CI; C04 no cerrado.

## Cierre C04 e inicio C05 — 01/12/2026

- C04 CERRADO, SHA 2571bd5eeaab532dc237834129b6da8a7d778ef7, siete workflows SUCCESS. Regresión 46640824449/job 142619200111, artefacto 15485703991: XML original 166 tests, 0 failures, 0 errors, 0 skipped. replacementZipPreservesPreviousMultipageHistoryAndOriginalOnCollision (12.163 s), stagedHistoryRestoresMultipageAndRollsBackOnLateCollision (10.634 s), restoreZipPublishesIntoDriveWithoutInstallingLocalOriginals (7.128 s) comprobados individualmente. Quality 46640824382/artefacto 15485912882: ReadingHistoryZipTest 3/3, ReadingHistoryCodecTest 5/5, ReadingHistoryBlocksTest 3/3. Límites y compatibilidad documentados; Drive físico pendiente. Rectificación del FIN omitido de activación 13:44, #172 comentario 7312329343; no se atribuye trabajo posterior a aquella activación.
- C05 EN CURSO: XML del mismo quality: ReadingDashboardViewTest 3/3, ReadingDimensionsTest 1/1, ReadingHourFilterTest 4/4, ReadingPatternsTest 4/4, ReadingAggregateTest 4/4 y ReadingBibliographicProfileTest 4/4, sin errores/skip. Verificados filtros cruzados, DST, comparación equivalente, medias móviles, historial de 250003 eventos y ausencia de datos diferenciada de cero. Carencia de cobertura directa: todos los períodos calendario, año bisiesto y perfil mensual multianual con cobertura desigual. Se añaden dos pruebas deterministas sin cambios de producción, dependencias o alcance. Validación de nuevo HEAD pendiente. No cerrar C05 hasta acreditarlas.
- SIGUIENTE: revisar quality del nuevo HEAD y ambas pruebas concretas. Si verdes, cerrar C05 y pasar a C06, reutilizando evidencias acreditadas; no esperar artificialmente otro ciclo si hay trabajo disponible. 4/12 cerrados (33,3%). Sin merge ni APK parcial.

## Relevo vigente

SIGUIENTE EJECUCIÓN: C06, verificar nuevas pruebas de ritmo y marcas Leído, cerrar solo con evidencia; después C07. C01–C05 cerrados.

## Relevo inicial (histórico)

SIGUIENTE EJECUCIÓN: C01 únicamente. Revisar resultados del HEAD consolidado; recuperar esquema 9 genuino de KSP, comprobar migraciones y replay con pruebas pertinentes, corregir lo que falle y registrar cierre con SHA. Si el gate automático completo sigue pendiente, no relanzarlo ni cancelar por rutina; acreditar pruebas C01 y documentar bloqueo real si impide cierre. Solo entonces C02. No reabrir diseño, ampliar alcance ni reiniciar la planificación.

Al publicar, desactivar el agente aunque quede aceptación física. Mantener #172 con prueba física pendiente hasta confirmación del propietario; conservar datos y no pedir intervención ordinaria.

## 01/12 — C02: fallo reproducido y corrección pendiente de CI

- b2de6c98: solapamiento detectado por prueba real MOBI en API34/API36. Ajuste conservador del reloj UTC y del límite de intervalos de la sesión, con tres pruebas deterministas. C02 permanece abierto hasta acreditar corrección instrumental y requisitos restantes. Próximo paso: verificar HEAD y resultados de las pruebas, corregir cualquier fallo causalmente; no iniciar C03.

## C04 — verificación de reemplazo y migración multipágina

- 5c1fa6cd: regresión general 46635608921/job 142601164389 completada 165/165, quality y otros cuatro workflows SUCCESS; interacción API34 pendiente al consultar. La suite incluye la restauración multipágina y rollback tardío. No confundir emulador con Drive real.
- Añadida prueba instrumental de reemplazo de ZIP por ContentResolver con FileProvider restringido existente (sin cambios de permisos): preservación del ZIP anterior ante colisión tardía, historial local, historial de bloques e inline legado, dos reemplazos idempotentes, recuperación en Room nueva y bytes del original. Ampliada la migración existente a bloques reales, dos Room y reintentos, sin instalación local adicional. Pendiente CI del nuevo HEAD; C04 sigue abierto.
- Límites de seguridad vigentes: bloques hasta 4096 eventos/4 MiB; manifiesto/JSON hasta 16 MiB, máximo 10.000 libros, 512 MiB por original y 4 GiB de originales; historial inline legado hasta 500.000 eventos y 6 MiB empaquetados. El historial particionado se reproduce por páginas de 256 y no se trunca silenciosamente. La capacidad efectiva depende del tamaño del manifiesto y del espacio de almacenamiento temporal. No afirmar capacidad física ilimitada.
- SIGUIENTE: acreditar ambas pruebas instrumentales, cerrar C04 con resultados exactos y pasar a C05. No publicar parcial.

## Cierre C05 e inicio C06 — 01/12/2026

- C05 CERRADO técnicamente, HEAD b3053c6e95141b5d7600bc75760b001879ad6e76: XML JVM 15491298943 (quality 46654624397) 337 casos, 0 errores/fallos, 1 skip global; 22/22 específicas sin skip (DashboardView 4, Patterns 5, Dimensions 1, HourFilter 4, Aggregate 4, BibliographicProfile 4). Incluidas las dos nuevas pruebas calendario/estacionalidad. Regresión general 166/166 sin skip (46654624439, artefacto 15494196450); seis workflows verdes, interacción 46654624320 API36 verde, API34 cancelada, log «The operation was canceled», no se atribuye causa sin evidencia. No repetir controles verdes del mismo SHA; C12 exige control integral. Cierre #7314833417, inicio manual #7314812242.
- C06 EN CURSO: XML del mismo SHA: Facts 2/2, TimeAnalytics 6/6, Insights 3/3 y ReadingActivityStorageDeviceTest 11/11; incluye barrido espacial y resumen Room. Detectada carencia: avance/repetición sin denominador de ritmo, finalizaciones sin lectura de readingStatusUpdatedAt, diagnóstico de intensidad/diversidad/anotaciones disperso. Se añade cálculo conservador de cobertura UTF-16/h exclusivamente para observaciones completas no solapadas, con muestra temporal explícita y supresión si se recortan o solapan; no representa velocidad lectora. El catálogo conserva solo último estado, por lo que las marcas Leído fechadas se distinguen de marcas sin fecha y de un historial de finalizaciones (no disponible). Métricas compartidas dashboard/informes; pruebas JVM y Room para concurrencia, filtros, correcciones ya cubiertas, ausencia y estados. Sin cambios de esquema, datos, dependencias o infraestructura.
- SIGUIENTE: acreditar las nuevas pruebas ReadingDiagnosticsTest, ReadingInsightsTest.completionUsesOnlyExplicitCurrentStateStampAndRespectsFilters y ReadingActivityStorageDeviceTest.traversalRateUsesOnlyCompleteNonOverlappingEvidence; revisar resultados del nuevo HEAD y corregir defectos. C06 no cerrado, 5/12 (41,7%). No publicar parcial.
