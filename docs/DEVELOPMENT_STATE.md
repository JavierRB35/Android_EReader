# DEVELOPMENT_STATE — Estado vivo del desarrollo

> **Mantenimiento (25/11/2026):** las entradas antiguas son historial, no tareas vigentes. La cabecera #103 y AGENTS.md prevalecen. Supabase/gateway y OAuth propio quedan definitivamente retirados, sin borrar servicios ni datos.

> **Regla de continuidad:** todo agente debe (1) leer este documento al iniciar, (2) actualizarlo y hacer push al terminar cada sesión o unidad funcional verificable. La continuidad se reconstruye desde este documento + Git, nunca desde conversaciones previas. El «último commit» de una rama es, por definición, el commit que porta este documento.

## #172 — Análisis de lectura (29/11/2026)
- Incremento 17: caché de bloques verificados por instancia Room, URI, nombre, tamaño y fecha de modificación SAF. Auditoría completa tras 15 minutos, sin confianza si proveedor omite fecha, límite de 100.000 eventos cacheados. Se invalida por listado/cambio; no se persiste confianza tras reinicio. Regresión de lectura incremental, corrupción y conservación local en SharedLibraryJourneyTest. Sigue pendiente consulta paginada para históricos grandes; caché no equivale a escala ilimitada. HEAD 0e6004d: 5/7 CI verdes, 2 pendientes.
- Control adicional: ReadingReportDeviceTest comprueba PDF nativo real con múltiples páginas y encabezado PDF (PdfRenderer exclusivamente en androidTest para verificar el archivo, no lector de usuario). Aserciones de relaciones por categorías y etiquetas en ReadingInsightsTest. PdfDocument se cierra explícitamente. Se prepara integración fast-forward de next en PR #173 tras fallo JVM de 7c1c107 corregido en df1cd74. CI de todo el nuevo HEAD pendiente.
- Decimoquinto incremento: informes filtrados Markdown, Excel OOXML real y PDF nativo de exportación mediante SAF; indicadores locales compartidos, cartera, modalidades, dimensiones y diario, observaciones metodológicas, valores desconocidos en blanco y texto no ejecutable en Excel. ReadingReportTest valida XML/estructura, celda numérica, protección fórmulas y datos ausentes. Falta prueba PDF/SAF instrumental y plantillas/periodicidad configurable. No publicar WIP.
- Decimocuarto incremento: registro voluntario de sesiones con fecha/hora/duración reales, rechazo DST ambiguo/futuro y duplicados exactos, Room y sincronización existente. Reflexión voluntaria usa NOTE sin inventar fecha de lectura ni duración (creación real; Conocimiento compartido). Relaciones por etiquetas/categorías reales, no inferencias ni grafos paralelos. Analista IA bajo demanda con vista previa de hechos agregados y candidatas del catálogo propio, BYOK/fallback existente, referencias numeradas, sin enviar citas/notas, IDs, historial granular ni claves en el prompt. Pruebas ManualReadingTest y ReadingAnalystRequestTest. Pendiente edición/corrección de sesión, histórico sin fecha conocida estructurado, relaciones manuales #174, informes avanzados, CI/aceptación.
- Decimotercer incremento: pantalla de objetivos y simulación conectada a actividad Room real; objetivo en minutos con fechas y ritmo necesario, escenario manual, selección explícita de semanas completas, cuartiles empíricos y backtest del motor existente. Preferencias del plan locales al dispositivo (pendiente sincronización de objetivos si procede). Corregido fallo JVM de ReadingInsightsTest en 7c1c107 (46380548905, ClassCastException, comparador mezclaba Long/Int al ordenar ausencia de registro; usar -1L). No debilitar prueba. Nuevo CI pendiente. Permanecen diario voluntario, relaciones intelectuales, IA e informes avanzados.
- Duodécimo incremento: ZIP completo único incorpora bloques history/ declarados por nombre/recuento en manifiesto, validados SHA-256 y sin sección monolítica en JSON; rechaza faltantes, repetidos, alterados o no declarados. Recuperación y migración Drive entregan los eventos adicionales a la misma transacción Room de metadatos, conserva compatibilidad de lectura de ZIP antiguos y une historial previo antes de reemplazar el respaldo. Test instrumental de ZIP particionado sin libros actualizado, más regresión JVM de omisión/corrupción. Clientes anteriores no pueden restaurar ZIP con bloques (rechazo explícito por entradas inesperadas, no pérdida silenciosa); actualizar todos antes de restaurar. Aún falta escalabilidad de consultas/lectura incremental y prueba real A/B. No publicar.
- Undécimo incremento en rama next: conexión de bloques a SharedStore/SAF de carpeta nombrada, aislados en _Sincronizacion, validación de identidad/recuento/hash y restauración Room por bloque. Publicación solo de eventos no verificados remotamente; catálogo sin sección de historial creciente. Si un bloque falla se conserva Room, se informa sincronización parcial y no se compactan estados de recuperación; no se sobrescribe ni borra ningún bloque. Clientes antiguos pueden seguir leyendo catálogo/originales sin procesar nuevos bloques. Test A/B ampliado para tercera instalación y reintentos sin más archivos. Falta caché de verificación/lectura incremental para bibliotecas de muchos años, ZIP particionado, prueba coexistencia y fallo físico. No certificar escala completa. Dashboard d3bcae4 7/7 verde; 7c1c107 en CI de #173; este incremento no altera HEAD bajo prueba.
- Décimo incremento en rama propia next: cartera por estados reales del catálogo y cobertura de actividad; cartografía por autores/categorías/etiquetas existentes, unión de tiempos por dimensión (sin sumar dimensiones solapadas); diario de actividad y anotaciones por fechas observadas, acceso a detalle diario. No inventa autor, duración o abandono. ReadingInsightsTest verifica solapamientos, ausencia de datos, obras sin ficha, filtros y anotaciones sin tiempo. Falta diario voluntario/importación histórica, idiomas/épocas/relaciones, planificación UI, IA/informes y transporte/backup de bloques. No se certifica alcance integral.
- Noveno incremento independiente en feat/reading-analytics-172-next desde d3bcae4 mientras se ejecuta su CI. Bloques inmutables por mes UTC con máximo 4096 eventos, contenido SHA-256, tamaño/recuento/identidad verificados, determinismo y recuperación sin truncado; el límite antiguo se conserva solo en el codificador de instantánea. ReadingHistoryBlocksTest cubre corrupción, colisiones, meses y múltiples bloques. Aún no conectado a Drive/ZIP: no declarar escala resuelta. ReadingPlanning calcula objetivos adaptativos, escenarios explícitos y semanas completas confirmadas para el motor de previsión, con pruebas. Pendiente UI y persistencia de objetivos/confirmaciones. Integrar esta rama propia mediante fast-forward tras validar d3bcae4; no cancelar sus controles ni publicar intermedio.
- Octavo incremento (30/11): dashboard real accesible desde Inicio, consulta Room por intervalos, filtros período/libro/modalidad, gráfico accesible con detalle de períodos, comparativa equivalente sin inventar cobertura y exportación SAF CSV/JSON de eventos originales del ámbito seleccionado. Conserva filtros al recrear y restaura el ámbito de exportación sin incluir anotaciones ni claves. Pruebas JVM ReadingDashboardViewTest y prueba instrumental ReadingDashboardDeviceTest incorporada a startup. HEAD previo d99cffe4 7/7 verdes (46307497908, 46307497861, 46307497869, 46307497893, 46307497871, 46307497887, 46307497859). Nuevo CI pendiente. No publicar intermedio: falta escala/compatibilidad, objetivos/diario/cartera/cartografía/IA/informes completos y aceptación física. #174 reserva Conocimiento, #170 splash; no se modifican esos archivos.
- HEAD 32113a1b: 7/7 CI verdes (46301907011, 46301906996, 46301906998, 46301907079, 46301907045, 46301906997, 46301907027). Séptimo incremento parcial AN-012: exportación CSV/JSON de eventos a Writer, esquema versionado, UTC y zona, deduplicación, rechazo de colisiones antes de escribir, protección CSV contra fórmulas; JSON conserva identidad. Pruebas ReadingHistoryExportTest pendientes. Falta conectar selector SAF/UI y demás formatos. Escala del historial sigue bloqueando release. No tocar ramas ajenas.
- HEAD 63e2a66d: 7/7 CI verdes (quality 46296280579, startup 46296280595, regression 46296280599, journeys 46296280581, rendering 46296280582, editor 46296280643, interaction 46296280614). Sexto incremento independiente AN-013: ReadingForecast, escenarios empíricos por cuartiles, mínimo cuatro semanas con cobertura confirmada, ritmo cero sin fecha ficticia, backtest rolling-origin sin fuga temporal. Pruebas ReadingForecastTest pendientes de CI. No se presume cobertura histórica; falta integrar UI y mecanismo de cobertura. Escala del historial sigue bloqueando publicación.
- HEAD d94dee2f: 7/7 CI verdes confirmados. Quinto incremento parcial independiente: ReadingDashboardFacts y pruebas JVM de filtros, concurrencia, ausencia de observaciones y comparación de ventanas locales equivalentes. Sin UI todavía. Escalabilidad y compatibilidad del historial siguen pendientes y bloquean publicación.
- Mandato: implementar AN-001–012 C; AN-013 C asumido por continuidad y orden de implementación. Especificación y criterios en #172. Rama `feat/reading-analytics-172`, base c5f09516. No interferir con las ramas P0/Conocimiento/splash.
- Primer incremento parcial: `analytics/ReadingTimeAnalytics.kt` (771ea81), reloj puro con tiempo monotónico, límite de latido e inactividad, descarte de saltos de reloj; unión de intervalos UTC, deduplicación por ID, recorte de período y agrupación por fecha local respetando DST. `ReadingTimeAnalyticsTest` (0ead608) cubre inactividad, pausa, salto de reloj, solapamiento, retransmisión, conflicto y medianoche/DST. Parámetros provisionales: 180 s de inactividad, 30 s de máximo entre muestras; no afirman adaptación ni lectura observada.
- CI del primer HEAD e6ae0bb5: 4/4 correctos ([JVM](https://github.com/JavierRB35/Android_EReader/actions/runs/46270890451), [arranque](https://github.com/JavierRB35/Android_EReader/actions/runs/46270890478), [EPUB/MOBI](https://github.com/JavierRB35/Android_EReader/actions/runs/46270890459), [notas](https://github.com/JavierRB35/Android_EReader/actions/runs/46270890395)). No repetir sobre ese SHA.
- Segundo incremento parcial: Room v7→v8 aditiva, `reading_activity` sin FK al catálogo, SHA-256 del original, sesión/evento/dispositivo, UTC, zona y modalidad; DAO transaccional e idempotente, conflicto de ID revierte lote sin sobrescritura, consulta por intervalo y libro. Prueba instrumental `ReadingActivityStorageDeviceTest` reconstruye esquema v7 versionado, comprueba catálogo/posición, reabre persistencia y rechaza colisión; se incorpora a startup smoke. CI del nuevo HEAD pendiente. Schema v8 debe recuperarse del resultado de KSP y versionarse antes de integrar; no inventar identityHash. No activar captura todavía.
- Segundo HEAD 6d1e6b25 confirmado 4/4: [JVM](https://github.com/JavierRB35/Android_EReader/actions/runs/46275480551), [arranque/migración](https://github.com/JavierRB35/Android_EReader/actions/runs/46275480535), [EPUB/MOBI](https://github.com/JavierRB35/Android_EReader/actions/runs/46275480552), [notas](https://github.com/JavierRB35/Android_EReader/actions/runs/46275480734). Artefacto 15316375494 verificado SHA-256 a6e846e9e0c77d922da3131d564d7f566b1fe5a47d3306376e0f0cde87ea0794. Esquema v8 generado KSP incorporado (identityHash 775a7aac81be01edfef3a34b47875c56); no cambia tablas anteriores.
- Tercer incremento WIP: captura local conectada a EPUB nativo/Readium y MOBI mediante ReaderActivityCapture y ReadingCaptureSession, heartbeat 10 s y límite 180 s provisional; solo primer plano con foco, contenido visible y pantalla interactiva; excluye selección, carga/reflow, arranque TTS y diálogos con pérdida de foco. Escucha mediante callbacks reales de locución, no petición TTS. Cierre/pause persiste muestra por scope independiente, retries con mismo ID; proceso muerto puede perder cola todavía no escrita/última muestra. No altera posiciones, no crea archivos Drive, no envía IA. Pruebas JVM de estado y dos recorridos lectores; controles del nuevo HEAD pendientes. No distribuir hasta backup/reconciliación.
- Tercer HEAD 3641860c: 7/7 controles superados, incluyendo captura en EPUB/MOBI ([calidad](https://github.com/JavierRB35/Android_EReader/actions/runs/46282914577), [arranque](https://github.com/JavierRB35/Android_EReader/actions/runs/46282914511), [regresión](https://github.com/JavierRB35/Android_EReader/actions/runs/46282914584), [recorridos](https://github.com/JavierRB35/Android_EReader/actions/runs/46282914537), [notas](https://github.com/JavierRB35/Android_EReader/actions/runs/46282914556), [renderizado](https://github.com/JavierRB35/Android_EReader/actions/runs/46282914508), [interacción](https://github.com/JavierRB35/Android_EReader/actions/runs/46282914697)).
- Cuarto incremento parcial: historial opcional v2 comprimido gzip con recuento y límites, unión inmutable por ID dentro de la restauración Room; conserva eventos sin ficha, snapshots existentes y backup ZIP, no añade documentos Drive. Reemplazo de ZIP combina historial previo verificado; agenda sincronización existente tras cola de escrituras al salir. IDs nuevos secuenciales por sesión; compatible con UUID previos. Pruebas ReadingHistoryCodecTest, SharedLibraryJourneyTest.readingHistoryConvergesAfterOfflineReadingWithoutNewFilesPerEvent y CompleteBackupRestoreInstrumentedTest.fullZipPreservesActivityWithoutCatalogueAndRestoresAdditively. CI pendiente. Límite 500k eventos / 6 MiB comprimidos, además de 16 MiB de estado existente; NO truncar, no ampliar límites a ciegas ni declarar retención indefinida. Antes de release, resolver partición/crecimiento y verificar convivencia de clientes antiguos; no publicar si el historial puede bloquear el catálogo. 
- Pendiente inmediato: completar captura adaptativa, avance real, anotaciones, sincronización y respaldo. (Detalle anterior: integrar capturador con EPUB/MOBI solo cuando contenido visible y lector activo; usar reloj monotónico del sistema, heartbeat acotado, pausa y pérdida de foco, no contar navegación programática/IA; implementar sesión, persistencia Room aditiva (actual v7), identidad libro SHA-256, eventos estables, sincronización y backup existentes. Persistencia local validada; captura solo en rama, no publicar antes de integrar backup y reconciliación. No generar archivos por evento ni reintroducir PDF/OCR, OAuth/Supabase. No hay registro histórico acreditado.
- Después: dashboard, filtros, vistas y exportación, diario, objetivos, predicción, cartografía y análisis BYOK bajo demanda según #172. No cerrar hasta completar alcance, CI, publicación firmada y aceptación física. Captura local conectada, sin UI analítica ni sincronización/backup; no publicar ni fusionar este WIP.

## #142 — Importación excepcional ChatGPT (29/11/2026)
- Rama `feat/one-off-catalog-patch-142`. El propietario pide aplicar una sola vez el JSON privado de catalogación, incluidas etiquetas; no cambiar la catalogación habitual. Se descarta editar directamente Drive: `SharedLibrary` verifica SHA-256, generación e identidad de los estados por dispositivo; no introducir escritor externo.
- `OneOffCatalogPatch`: lectura acotada del formato v1, hash único, coincidencia título/autor, exclusión de bajas y clasificaciones ya finalizadas, solo campos ausentes, argumentos preliminares visibles y revisión. Vista previa y revalidación transaccional tras actualizar catálogo; agenda sincronización existente. Acción temporal en Ajustes→IA, se oculta tras aplicar en esa instalación; retirar tras aceptación física. No se suben datos privados.
- Catalogación automática de altas y descargas confirmada en los hooks existentes, condicionada al interruptor y proveedor disponible; se conserva su valor y default.
- Pruebas permanentes añadidas a `ClassificationSyncDeviceTest`: omisión de bajas/desconocidos, conservación, repetición, conflicto de vista previa, revisión de borradores y sincronización A/B. CI y APK pendientes; no afirmar importación física ni aplicación en Drive hasta evidencia.

## #154 — Refinamiento editorial autorizado (28/11/2026)
- Rama existente design/editorial-ui-ux-audit-20261127; base main 49c093a; se preserva la auditoría WIP histórica, no se autoriza rediseño integral. #156 ya integrado; #153 y #164 reservados.
- Incremento: menú de tamaño abierto en EPUB/MOBI, cambio inmediato y persistente, paleta común y barras por tema, marco tonal, objetivos EPUB 48dp, chips seleccionados visibles. Sin cambios de gestos, Room, Drive, sincronización o dependencias.
- Segundo incremento: splash grafito/oro preservando logotipo violeta, superficies tonales y radios centralizados, tipografía y miniaturas de tarjetas existentes, icono vectorial importar. No cambiar la tercera vista en desarrollo #164 ni introducir nuevos gestos.
- Tercer incremento: fuentes originales Inter/Literata OFL, mismo asset serif en ambos lectores y Readium; títulos seleccionados, vector volver EPUB. Sin red ni nuevas dependencias; peso de binarios 2,734 MB, tamaño APK y renderizado pendientes de CI. Ver docs/ui-ux/font-sources.md.
- Cuarto incremento: cuadrícula 2:3 con cap 172dp, ajuste MOBI en el mismo bloque, protección EPUB de ancla pendiente, icono vectorial Ajustes y pruebas visuales de fuentes/cubiertas/paleta. CI de aa69f8f: 3 éxitos, 1 fallo de descarga HTTP 429 Maven y 4 cancelados por nuevo HEAD. No certificar CI nuevo hasta completarlo. Se difieren animaciones adicionales sin medición y se coordinan zonas #153/#164.
- Pruebas permanentes: EpubReaderLaunchTest y MobiReadingJourneyDeviceTest amplían el recorrido de tamaño repetido. Gates y prueba física pendientes; no fusionar WIP. Resto del alcance aprobado en docs/ui-ux/refinamiento-aprobado-20261128.md; continuar por incrementos sin duplicar #156 ni #164.

## #166 — Ampliación bidireccional de biblioteca (29/11/2026)
- Rama fix/library-scroll-bidirectional-20261129, desde main bd18f241 (#164 integrado). El listener anterior ocultaba controles después de 24dp al bajar y los reabría al subir, cambiando el origen de RecyclerView durante el gesto. Ahora el primer arrastre vertical de cualquier signo amplía antes de desplazar; cancela el flujo antiguo y reanuda el mismo dedo tras layout con coordenadas/velocidad nuevas. Botón explícito recupera controles; selección, pulsaciones y long press conservados. Sin cambios de catálogo, adaptador, Drive ni dependencias.
- Prueba permanente LibraryHomeUxDeviceTest.verticalDragExpandsBothWaysWithoutMovingTheFirstBookDuringResize (startup smoke): ambos sentidos, límite superior, ancla, continuidad y ausencia de clic accidental. Gates, APK y aceptación física pendientes. #153/#154 conservan sus ramas.


**Última actualización:** 2026-11-29 — Defecto de marcadores corregido: «Ir al texto» ya no sobrescribe la posición de lectura y la compactación de bia-state corre en toda publicación.

## Defecto de marcadores y retención de estados técnicos (29/11/2026)
- Rama fix/bookmark-navigation-20261129. Reporte físico del propietario: los marcadores «se pierden a menudo» y al abrirlos «no se dirige directamente al marcador sino que recorre marcaciones anteriores».
- Causa raíz acreditada: (1) «Ir al texto» navegaba con recordPosition=true (por defecto) y readiumNavigationArmed=true → la visita regrababa la posición de lectura con la del marcador; tras cerrar, el libro abría en la marca y las posiciones iban derivando (el marcador «se pierde»). (2) La compactación de bia-state solo corría con errors.isEmpty() en syncStore completo: cada salida del lector publica un estado y cualquier error transitorio de originales (p. ej. «original no listado») dejaba la compactación saltada indefinidamente → proliferación de archivos técnicos; también empeoraba la percepción de posiciones que «derivan» al multiplicar snapshots por reconciliar.
- Corrección EPUB: showNativeChapter(chapterIndex, point.offset, recordPosition=false) en la visita; nueva readiumVisitedLocator que muestra el pasaje en Readium sin armar persist(); el guardado solo ocurre con scroll real del usuario tras la visita (contrato nativo existente nativeMoved).
- Corrección sincronización: compactación movida DENTRO de publish() — corre en toda publicación correcta (también con errores transitorios y en el early-return sin cambios de contenido, que antes saltaba la retención); PublishOutcome.RETENTION_PENDING preserva el error visible «Compactación pendiente» que exige la prueba de escritores simultáneos. compactManagedStates sigue conservando KEEP=3 generaciones verificadas por dispositivo y sin tocar peers/históricas.
- Pruebas: EpubReaderLaunchTest.visitingBookmarkJumpsToItWithoutOverwritingTheReadingPosition (nueva, startup smoke): abre en posición guardada (capítulo 10, offset medio), visita marcador lejano (capítulo 22 largo, offset 2/3), comprueba línea exacta y que ni tras 1,6 s de debounce ni al cerrar cambia la posición guardada. SharedLibraryJourneyTest 21/21 (incluida bounded-states y simultaneous-writers con el nuevo contrato). Regresión en emulador local: EpubReaderLaunchTest 5/5, MobiReadingJourney 2/2, AnnotationEditor 2/2, JVM completa en verde.
- **Publicada (29/11):** PR #169 fusionada por squash en bdc0988 (8/8 gates de PR en verde; el único fallo de scriptura-marked-notes fue infraestructura del runner —errores GPU ColorBuffer a los 9 s— y pasó limpio al reintento de jobs fallidos; gates de main quality + startup smoke en verde). **APK oficial v0.1.247 (versionCode 100247)** firmada con el certificado original, verificada por aapt2 y SHA-256 del asset descargado (90c8d83b…3732e); notas de release del fragmento bookmark-visit-retention-20261129.
- Pendiente: prueba física del propietario (marcadores reales con la biblioteca física y Drive A/B; confirmar que la carpeta técnica deja de crecer).

## Biblioteca compacta y clasificación asíncrona — 28/11/2026
- Rama feat/compact-library-async-classification-20261128: tres modos persistentes (cuadrícula, tarjetas y renglones con carátula), cabecera compactada con búsqueda y acciones recuperables por botón o desplazamiento; progreso de catálogo en una línea. Conserva selección múltiple y carga de carátulas existente.
- Clasificación individual reutiliza WorkManager; envío independiente del ciclo de vida de la ficha y exclusión mutua en encolado. Observación por etiqueta al regresar. No altera Room, Drive, claves ni reglas del motor.
- Pruebas permanentes LibraryViewModeTest, LibraryHomeUxDeviceTest y AutoCatalogEngineTest (cancelación del observador). CI, integración, APK y comprobación física pendientes; entorno actual sin acceso a clon Git ni SDK, no se acredita build local.

## #162 — clasificación IA desde ficha (28/11/2026)
- Rama feat/single-book-classification-162. Botón «Clasificar con IA» al lado de categorías, reutiliza AutoCatalogQueue y AutoCatalogEngine; petición explícita individual admite reprocesar y añadir género conservando asignaciones anteriores, evita leer original si ya hay argumento; no cambia sincronización, Room ni archivos. Estado de progreso y recarga al terminar. Sin clave abre configuración existente.
- Pruebas AutoCatalogEngineTest (repetición, preservación, revisión, cola anterior) en startup y BookDetailOrganizationDeviceTest (botón visible sin scroll). Gates y APK pendientes. No certificar IA física hasta prueba con clave del propietario.

## P0 #160 — recuperación directa de posición (28/11/2026)
- Mandato propietario: agente único, mantener intacta la arquitectura de archivos de estado por dispositivo; corregir saltos visibles, compilar y publicar.
- Rama fix/reader-position-160: EPUB nativo prepara layout oculto y aplica scroll en pre-draw antes de revelar; guarda solo después de restaurar, evita repintado redundante y emisiones iniciales Readium sin gesto/navegación explícita. No se cambia Room, SharedLibrary, SAF, retención, formatos ni originales. MOBI ya abre bloque desde offset absoluto; comprobación física pendiente.
- Prueba permanente EpubReaderLaunchTest.firstVisibleNativeFrameIsAtSavedPositionWithoutChangingIt (incluida en startup smoke). CI, integración, publicación y aceptación física aún pendientes; no certificar hasta evidencia. Próximo: validar gates exactos, resolver fallos y publicar por workflow habitual.

## #142 — catalogación automática de la biblioteca (28/11/2026)
- Rama feat/auto-catalog-142. Argumento visible directamente en la ficha bajo «Argumento» (ampliar/editar/copiar/exportar/borrar, sin diálogos para leer); acción «Obtener argumento» solo cuando falta: genera con IA si hay copia local, encola catalogación (metadatos del original sin instalarlo) si el libro no está descargado, edición manual en PDF.
- Motor AutoCatalogEngine: argumento por prioridad guardado→dc:description/EXTH del original verificado→IA solo con copia local (fragmentos acotados, nunca el libro completo); categorías solo si faltan (vocabulario existente + máx. UNA nueva sin dudas), etiquetas solo si faltan (misma validación que manual); nunca sobrescribe argumentos, categorías, etiquetas ni ediciones. Casos dudosos→REVIEW; sin información→PENDING reintentable; fichas CLASSIFIED/REVIEW no se reprocesan (idempotencia).
- Room v7: tabla book_classifications (status/basis/provider/processedAt, PK bookId), limpieza en BookDeletion; BackupCodec v2 añade sección opcional bookClassifications (copia antigua sigue abriéndose; recuento validado), restore aditivo y merge por processedAt al sincronizar (A/B por SHA-256).
- Worker AutoCatalogWorker + cola persistente propia (patrón LibraryBatchQueue): única cadena serializada, petición atómica privada, marcador .stop cooperativo, lotes 24 fichas/240 s con reintentos (máx. 60), reanudación, aplazamiento por libro ante errores transitorios, IA deshabilitada en la ejecución ante clave/permiso/modelo/parseo o 3 fallos transitorios, publish por SharedLibrary.schedule al terminar. Lectura del original por SharedLibrary.withStoreSession (copia local válida o extracción temporal verificada por SHA-256 borrada tras usarla); sin carpeta compartida usa solo copias locales.
- UI: acción rápida «Catalogación automática» en Biblioteca completa + tercera acción en la barra de selección múltiple; tira de progreso con Detener/historial; Ajustes→IA interruptor «Catalogar automáticamente los libros nuevos» (off por defecto) con hooks tras importación y descarga (MainActivity y LibraryBatchWorker). Estado de clasificación (revisión/pendiente) visible junto al argumento.
- Pruebas: JVM BookCatalogTest (9: prompt/parse/pies finales/nombres ilegales/evidencia), ClassificationCodecTest (5: roundtrip, snapshot antiguo, recuento, valores inválidos) — 235 JVM en verde. Instrumentadas en emulador local (Pixel_6): AutoCatalogEngineTest 7/7 (conservación de argumento/ediciones, metadatos sin IA, clasificación desde argumento sin copia local ni descargas, DUDOSO→revisión, idempotencia, PENDING reintentado, sin IA en PDF ni sin copia local), ClassificationSyncDeviceTest 2/2 (A/B gana processedAt más reciente; baja arrastra clasificación), BookSynopsisDeviceTest 3/3 y BookSynopsisActionDeviceTest 2/2 actualizadas a la sección visible. Regresión: BackupRestore 4/4, BookDeletionJourney 1/1, MetadataMigrationJourney 2/2; arranque sin fallos en emulador.
- **Publicada (28/11):** PR #159 fusionada por squash en 9bb641c (5 gates de PR en verde, incluido compact-detail tras compactar la sección sin argumento a una fila; gates de main quality + startup smoke en verde). **APK oficial v0.1.227 (versionCode 100227)** firmada con el certificado original, verificada por aapt2 y SHA-256 del asset descargado (1b53e35b…f4bc62); notas de release tomadas del fragmento auto-catalog-142-20261128. Avance registrado en #142.
- Pendiente: prueba física del propietario (catalogación real con claves IA, Drive A/B, revisión de casos DUDOSO). Importación puntual controlada de JSON de metadatos (apartado original de #142) no incluida en este incremento.

**Fase actual:** Núcleo funcional 1.0 operativo sin registro: lectura EPUB/MOBI, cuaderno, backup/restauración con versiones, revinculación por hash, IA BYOK (Gemini/Groq) con asistente guiado y prueba real. Pendiente: verificación IA con claves del propietario, accesibilidad, AndroidIDE.
**Remoto canónico:** `https://github.com/JavierRB35/Android_EReader.git`


## #152 — cuaderno de conocimiento (27/11/2026)
- HEAD a3833973 acreditado 4/4 SUCCESS: quality 46026831856, startup 46026831987, EPUB/MOBI 46026831876, annotation 46026831833. Incremento 4: pulsación larga, selección múltiple por ID restringida a resultados visibles, seleccionar todas/cancelar, exportación individual/lote/cuaderno mediante SAF en Markdown o texto; ámbito explícito conservado en recreación, sin ampliar una selección vacía a todo el cuaderno. Pruebas KnowledgeExportTest y AnnotationEditorDeviceTest ampliada. CI del incremento pendiente. No ejecutar papelera masiva hasta preservar subrayados independientes; faltan filtros/metadatos/relaciones/IA y posición. No tocar módulos compartidos sin coordinación. No fusionar WIP.
- HEAD 6abaf12e corrige referencia `author` -> `authors` de BookEntity; cuatro gates a2356cf fallaron por compilación. Nueva CI 46026345154/46026345068/46026345391/46026345313 estaba en curso al iniciar este incremento. No reutilizar esos resultados para HEAD nuevo.
- Incremento 3: ficha individual desplazable con origen/autor, cita y reflexión separadas, fecha, acceso al origen por ReaderRouter, editar, copiar/compartir, historial y confirmación de papelera/recuperación. Reutiliza flujo de descarga existente en ReaderRouter; pendiente acreditar conservación de posición. Ordenación por modificación, creación, libro y relevancia, limpiar filtros, restaurar orden al recrear. Pruebas KnowledgeBookIndexTest.ordersNotesDeterministicallyWithoutChangingIdentity y AnnotationEditorDeviceTest.newNotebookNoteSavesAndCanBeEdited ampliada. CI del nuevo HEAD pendiente.
- Pendientes: selección y exportación individual/múltiple, filtros/agrupación restantes, etiquetas/favoritos/relaciones sincronizados, IA puntual, preservación de subrayado independiente, navegación sin alterar posición, pruebas de UI/sync. No cambiar esquema o codec compartido sin coordinar P0. Mantener #153 draft hasta cumplir #152 completo; no fusionar/publicar por solo compilar.
- Primer HEAD fe277346: cuatro gates verdes (46018070677, 46018070490, 46018071530, 46018070763). Segundo incremento: búsqueda local por autor, título, cuerpo y cita con normalización Unicode y términos combinados; prueba searchesAuthorTitleAndQuoteTogetherWithoutChangingNotes. CI nueva pendiente. Sin cambios en almacenamiento. Pendientes ficha, metadatos sincronizados, relaciones, selección, exportación y demás alcance.
- Rama `feature/knowledge-ux-152`, primer incremento WIP: cabecera compacta, pestañas horizontales Todo/Notas/Fragmentos/Marcadores/Ideas, menú de exportación/papelera/ajustes, contador, tarjetas compactas y estado de filtros al recrear Activity. Sin cambios de persistencia ni Drive.
- KnowledgeBookIndexTest.distinguishesBookmarksFromNotesAndFragments comprueba separación de tipos y conservación del listado; CI pendiente. Las notas independientes siguen siendo ideas en el modelo existente.
- Siguiente: ficha individual, búsqueda y filtros combinables, selección múltiple, etiquetas/favoritos, exportación, relaciones manuales, IA bajo demanda compatible, navegación al origen sin pérdida de posición, pruebas instrumentadas y regresión de sincronización. Revisar alcance completo de #152; mantener PR draft hasta completar y validar. #138 sigue prioritario; coordinar publicación única con agente P0. No declarar APK ni aceptación física.
 

## Incremento 1 UI editorial — sistema visual común (27/11/2026)
- PR #156 fusionada por squash (8b2829a) sobre la dirección visual aprobada de #154. Contenido: tokens DEC-002 (bia_outline_interactive #777168, bia_error, bia_success), TextAppearance.BibliotecaIA.* (DEC-003), dimens.xml + override sw320dp (DEC-004), Widget.BibliotecaIA.Button/.Outlined/DialogButton y ShapeAppearance de diálogo (CMP-003/010), overlays materialAlertDialogTheme + alertDialogTheme (UX-008), navegación flexible mínima 64 dp con iconos 24 y etiquetas 12sp (CMP-002/UX-006) y campo de búsqueda radio 12 con borde interactivo y foco dorado (CMP-004). Exclusivamente recursos visuales: sin lógica, dependencias ni cambios de comportamiento; motores EPUB/MOBI, Conocimiento (#152/#153), Room/SAF/backup intactos.
- Aprendizajes registrados en la PR: outlinedButtonStyle y materialAlertDialogShapeAppearance son attrs de MaterialComponents inexistentes en el tema Material3; el estilo de materialAlertDialogTitleTextStyle debe heredar de MaterialAlertDialog.Material3.Title.Text porque el layout m3_alert_dialog_title toma de él los layout_width/height obligatorios (su ausencia rompía la inflación de todos los MaterialAlertDialog; detectado por gates de emulador y corregido en f96cc77).
- Gates verdes en f96cc77 (quality, annotation, startup, EPUB/MOBI funcionales) y en main tras fusión; publicada v0.1.217 (versionCode 100217) con APK + checksum verificado localmente. Validación física pendiente del propietario. Próximo: Incremento 2 (biblioteca y cabecera) sobre esta base, coordinando capturas de evidencia con el experto UI/UX (#154).

## P0 #155 — migración Calibre: metadatos, portadas y reparación (27/11/2026)
- Rama fix/metadata-migration-155. Causa raíz acreditada en migrador Windows: modo carpeta usaba nombre de carpeta/carpeta superior para todos los libros. Reescrito scan()/build_snapshot: jerarquía por campo (catálogo db / OPF externo inequívoco → interno EPUB/MOBI EXTH → nombre de archivo), portadas y sinopsis al ZIP (covers/<hash>.jpg, bookSynopses provider «calibre»), bookExtendedMetadata para campos no representables, informe ampliado, elección de formato por registro bibliográfico. 14 pruebas Python.
- Android: MetadataReconciler + placeholders; restoreJson repara fichas existentes por SHA-256 sin tocar ediciones del usuario (contrato #142) y cuenta booksRepaired; sinopsis importada nunca reemplaza texto existente; CompleteBackupArchive acepta covers/ con validación; migrateZipStore publica portadas del ZIP vía SharedCoverArt (sin reabrir originales); repairCatalogBatchStore repara los 483 registros ya importados leyendo el original verificado una sola vez por hash (lotes 16/60 s, idempotente, reanudable), disparada tras migración/sincronización/descarga y propagada por la sincronización existente. Pruebas: MetadataReconciliationTest (JVM), CompleteBackupArchiveTest ampliada, MetadataMigrationJourneyTest (instrumentado, emulador). Pruebas instrumentadas en emulador local: journey #155 2/2, SharedLibraryJourneyTest 32/32, BackupRestore 11/11, CompleteBackupRestore 1/1, Integrity 3/3, SingleFile 2/2, BookDeletionJourney 1/1.
- **Publicada (27/11):** PR #157 fusionada en aed01eb1 (5/5 gates de PR verdes; CI de main 2/2); **APK oficial v0.1.219 (versionCode 100219)** firmada, con notas en español, verificada por aapt2 y SHA-256 del asset descargado; migrador Windows publicado como pre-release `migrador-calibre-2` con EXE + sha256 verificados contra el checksum de Actions (nunca será «Latest» para los dispositivos); rama fusionada eliminada tras verificar integración completa.
- Pendiente explícito: prueba física del propietario en dos dispositivos (reparación de los 483 registros desde los originales o reimportación con el migrador nuevo, portadas, convergencia A/B); Pillow en el workflow del migrador requiere scope `workflow` (sin Pillow el flujo es funcional). #155 no se cierra hasta aceptación física.
## #150 — buscador local inteligente (27/11/2026)
- Base v0.1.212 / ca4e80c5. P1: proyección observable Room de título/autor/nombre original, categorías/etiquetas/colecciones y argumento; índice Unicode en memoria reconstruible sin migración, sin leer archivos de Drive. AND de términos en distinto orden, coincidencia exacta/prefijo/parcial, errores conservadores por distancia, relevancia ponderada y recencia como desempate; búsquedas vacías conservan orden habitual.
- Filtros combinables, ordenación, sugerencias contextuales mientras el buscador tiene foco, estado restaurado al recrear, protección de selección obsoleta y conservación de identidad/ámbito local/remoto. No alterar sincronización, operaciones destructivas ni formato de originales.
- Pruebas: LibrarySearchTest y LibraryHomeUxDeviceTest.searchProjectionIncludesRelationsAndChangesWithoutOriginals. Gates y medición física de latencia pendientes. FTS persistente aplazado hasta evidencia de necesidad. P2 historial/búsquedas guardadas, IA opcional y conocimiento; P3 contenido local indexado siguen pendientes en #150; no anunciarlos en esta release.

## #147 — eliminación definitiva de biblioteca (27/11/2026)
- Selección individual y múltiple en biblioteca completa, confirmación explícita de títulos/formatos y pérdida de datos de lectura. Variantes no seleccionadas permanecen. Cola WorkManager existente, identidad y generación capturadas; publicación y relectura de tombstone antes de tocar originales; borrado SAF solo documentos directos de la carpeta con identidad, tamaño y SHA-256 comprobados, permiso de borrado y verificación de ausencia. Las copias históricas externas no se modifican.
- Si falla antes de la baja no se inicia borrado; si falla tras entrar en fase irreversible, la cola conserva la petición y reintenta, incluso si ya no hay ficha. Detener afecta a los libros aún no iniciados. La sincronización de peers es eventual y SAF no ofrece atomicidad distribuida; probar Drive real en dos equipos compatibles. El proveedor puede usar papelera. No borrar datos reales para validar. CI pendiente; no fusionar hasta verde.

## #131 — modo contextual compacto (27/11/2026)
- #149 fusionada 7d8baffb, cuatro gates verdes y APK v0.1.210 publicada. Cabecera contextual y acciones inferiores, búsqueda/filtros y sombreado sin checks. Aceptación visual física comunicada mediante captura con solicitud de añadir borrado.
- #148 integra ambas acciones en la barra inferior; etiquetas breves y color de error para eliminación, manteniendo confirmación, formato preferido y guardia SAF. Cinco gates del HEAD anterior superados; revalidación del conjunto integrado y prueba física de borrado pendientes. Pruebas LibraryHomeUxDeviceTest.contextualSelectionReplacesNormalChromeAndRestoresIt y contextualActionsDistinguishDownloadGlobalDeletionAndLocalRemoval.

## #145 — operaciones múltiples en segundo plano (27/11/2026)
- Reporte físico: 4 retiradas ~15 s. Cola WorkManager serial y persistente para descargar, guardar y retirar en carpeta nombrada SAF. Petición privada atómica fuera del límite de 10 KB, conexión y hash fijados; no cancelar cadena por error de un lote. Navegación y selección disponibles, progreso y resultados no modales, detención segura. Se conserva el flujo heredado no nombrado.
- Se mantiene verificación remota completa previa a la primera retirada y luego retirada progresiva, nunca borrar originales Drive. Descarga cancelable, guardado/retirada cooperativos; la ejecución depende de Android y proveedor, no se promete ejecución durante detención forzada ni menor duración de Drive. Pruebas instrumentadas de 537 entradas, rechazo de conexión cambiada, continuidad tras fallo, cancelación progresiva, navegación/recreación. CI y medición física pendientes.

## P0 #143 — apertura intermitente de libros (27/11/2026)
- Rama fix/reader-offline-opening-143, código y pruebas guardados en GitHub. ReaderRouter navega con Room y archivo local sin aguardar SAF; refresco independiente coalescido, guardia contra doble pulsación, errores de disponibilidad explícitos. DiffUtil y payload de carátula evitan invalidación global de catálogo; sin cambios en originales, almacenamiento ni sincronización existente. 
- EpubReaderLaunchTest y LibraryHomeUxDeviceTest ampliados, gate startup existente. CI 7/7, integrada 773badc88 y release v0.1.206 acreditada por API; validación física EPUB/MOBI A/B y posición efectiva pendientes. No competir con trabajos de #138/#135; prueba física no acreditada.

## P0 #138 — repetición de ZIP lenta en v0.1.200 (26/11/2026)
- La PR #139 se fusionó en 76bebec9 y v0.1.200 se publicó con cinco gates verdes y 19/19 pruebas locales. El propietario comunica que la repetición de ZIP se demora en «Integrando el catálogo compartido».
- Causa de código: migrateZipStore llamaba availableHashes() y reabría todos los originales remotos. Nueva ruta: ZIP validado localmente, recibos inequívocos con tamaño exacto se reutilizan sin relectura; originales nuevos/ausentes/ambiguos comprobados por SHA-256. No se promueve un listado a auditoría de bytes. Se conserva auditoría explícita, no se borra ningún original ni se altera el formato de catálogo.
- Regresión instrumentada: repetir ZIP sin lecturas remotas de originales ni duplicados; recuperar uno ausente sin leer los demás, preservar descargas y posición. Pendiente CI y prueba física. No reiniciar biblioteca ni repetir importaciones en producción mientras se valida.

## P0 #138 — recuperación de operatividad tras prueba v0.1.198 (26/11/2026)
- PR #139: descargas individuales y múltiples con una sesión verificada, cancelación y navegación no bloqueada, importación/guardado/retirada dirigida a los originales seleccionados; sincronización ordinaria basada en metadatos, sin auditoría de originales ya listados.
- Carátulas EPUB/MOBI EXTH 201/202, worker independiente, caché derivada; agrupación visual reversible de par EPUB/MOBI de título/autor no ambiguos. Selector de alternativas y datos por original intactos. Búsqueda excluida por el propietario.
- Pruebas de regresión en SharedLibraryJourneyTest, LibrarySelectionTest, MobiCoverSourceTest y BibliographicEditionsTest. CI y prueba física pendientes; conservar los 537 registros de catálogo y los ZIP. No restablecer ni borrar Drive. #135 sigue vigente para optimizaciones restantes y medición.
- No declarar publicación hasta gates del HEAD y APK firmada acreditados.

## #136 — retirada de PDF/OCR (26/11/2026)
- Retirados lector PDF, servicio, extracción de portada, OCR, ML Kit y tests exclusivos; se mantiene compatibilidad del esquema y recuperación de originales/locators PDF históricos. Importador rechaza PDF por contenido, ficha histórica no abre lector/IA. Conversión de pruebas compartidas a EPUB/MOBI; conserva persistencia y portadas.
- Gate emulador renombrado y cobertura funcional conservada. Cancelación de run antiguo 45839227254 confirmada. CI y medición de APK pendientes.

## P0 — #137 restauración masiva en Drive (26/11/2026)
- Recuperar una copia y migrar Calibre reutilizan SharedLibrary.migrateZip; exigir conexión compartida, publicar originales y catálogo, preservar descargas previas, sin restaurar paths locales del ZIP. Staging temporal privado eliminado, ZIP fuente intacto. Integrar estados de pares antes de publicar y mostrar progreso/avisos.
- Prueba permanente restoreZipPublishesIntoDriveWithoutInstallingLocalOriginals y acceso desde Ajustes; 15 originales, reintento idempotente, posición en segundo Room, descarga previa conservada. CI y físico pendientes. No borrar datos del propietario: catálogo de 542 recibos, listado visible de 540.

## P0 — #103 preparación lenta de biblioteca (26/11/2026)
- Reporte físico: 540 originales visibles en Drive, sin nueva instantánea de catálogo tras finalizar subida. Causa concreta en código: listados repetidos y doble lectura SHA-256 por original en auditoría final; no hay telemetría del proceso físico en curso.
- Reutilizar listado del inventario para originales ya existentes, conservar consulta fresca antes de creación y comprobación de identidad/bytes, auditar catálogo recién publicado con una lectura completa por original y mostrar fases/contadores reales. Sin cambios de protocolo, permisos, datos reales ni publicación parcial por lotes; los originales quedan intactos.
- Prueba instrumental permanente largeNamedCatalogueReusesInventoryAndAuditsEachOriginalOnce: 40 originales existentes, límite de listados, contador de lecturas, avance y corrupción del mismo tamaño. Gates pendientes y medición física A/B con biblioteca grande pendiente.

## #131 — selección múltiple (26/11/2026)
- Rama feat/library-multi-select-20261126, base 5dad7975. Incremento independiente de #128/#129: UI, sombreado sin checks, operaciones seguras por lote, selección filtrada y cancelación entre libros. Reutiliza BackupRoutine/SharedLibrary, sin cambios a sincronización. Guardar publica el catálogo normal completo y verifica los hashes seleccionados. 
- B15 pendiente: BookDeletion.apply borra notas/posiciones y deleteEverywhere no retira el original remoto; no activar su uso masivo. Pendientes CI, integración, APK y prueba física; no cerrar #131.
- Pruebas LibrarySelectionTest y LibraryHomeUxDeviceTest ampliada; CI inicial 2f75d05: 2/4 gates verdes, 39/40 startup y 93/94 lector/OCR; mismo fallo de preparación del RecyclerView sin LayoutManager. Fixture corregida con gestor de diseño por modo y reset de selección; nueva CI pendiente. Ver #132 y registro de regresiones.
- CI del HEAD c00a09b1: 4/4 controles superados (quality 45832028292, anotaciones 45832028241, startup 45832028547, lector/OCR 45832028186). Integración sobre main 300329c5 resuelve exclusivamente los dos documentos solapados, conserva los cambios de #128/#129 y Windows. Revalidación del conjunto integrado pendiente. B15, prueba física A/B y publicación de #132 pendientes. Mantener publicación automática de originales importados en Dispositivo según decisión del propietario #131; prioridad física: retirada de los casi 600 libros sin perder originales o conocimiento.

## P0 — #103 retención de estados de lectura (26/11/2026)

- Rama fix/bounded-reading-state-20261126, base 5dad7975. Guardado Room intacto; modo carpeta agrupa publicaciones 30 s y conserva salida inmediata. Retención de tres generaciones nuevas verificadas por propietario de estado, únicamente en subcarpeta técnica y por URI exacta; UUID v8 distingue las publicaciones gestionadas de las históricas v4, que se conservan. No se toca Drive real ni se añaden servicios. Pruebas A/B simultáneas con barrera, recuperación desde generación anterior propia y rechazo/reintento de compactación añadidas; gates pendientes, no fusionar sin evidencia. La limpieza histórica preexistente queda fuera de esta intervención no destructiva; proveedor que rechaza borrado o datos dudosos: compactación pendiente.
- Siguiente: CI exacta, corregir fallos, integrar, publicación oficial y aceptación física A/B.

## P0 — #126 catálogo rápido y carátulas compartidas (26/11/2026)

- Base main 018aec36 (#125 integrada tras 4/4 controles). Propietario autoriza resolver tres síntomas conjuntamente; compatibilidad tablet antigua despriorizada.
- Rama fix/shared-covers-fast-catalogue-20261126: índice de navegación separado de hashes verificados; vista inmediata desde último catálogo y actualización de metadatos sin leer originales. Mantener verificaciones de integridad en operaciones originales. Miniaturas JPEG por hash de libro + imagen en _Sincronizacion, caché local, sin negativo por original remoto. Backfill progresivo por worker, limitado a 16 candidatos/60 s entre operaciones, sin descargar originales al navegar. No prometer portadas MOBI ni libros sin portada.
- Pruebas Android de carga tras descarga y limpieza RAM, miniatura reutilizada y corrupción, catálogo sin streams originales y separación de verificación. CI y prueba física A/B pendientes. No fusionar sin gates verdes.

## P0 — Diagnóstico de carpeta tras prueba física v0.1.181 (26/11/2026)

- #124 integrada f5bd06c y publicada v0.1.181; propietario consigue elegir un archivo Drive pero falla al pasar a carpeta. No se ha confirmado permiso de árbol. Causa de opacidad: showIssue oculta detalles y connectNamedFolder comprueba avance legado antes de destino.
- Rama fix/drive-setup-stage-errors-20261126: primero probe de carpeta; diagnóstico por etapa con detalle visible; mantener recuperación anterior obligatoria, no borrar ni reactivar ZIP/OAuth. Pruebas JVM e instrumentada añadidas; CI pendiente. Siguiente: gates exactos, fusionar y publicar; probar acceso A/B y registrar error concreto si persiste.

## P0 — Regresión de acceso a Drive (26/11/2026)

- Base main ac0e9418, release v0.1.179 con importación sin backup obligatorio. Auditoría #95/#103: #96 (9019da52, v0.1.127) recuperó acceso a un documento ZIP; 8e5993e (#119, presente en v0.1.175) eliminó intencionalmente esa ruta y sus pruebas al pasar a árbol único. No hay evidencia de permiso de carpeta Drive real en ese historial.
- Rama fix/drive-provider-selection-20261126: buscar proveedor mediante ACTION_OPEN_DOCUMENT sin abrir ni persistir el archivo; reintentar árbol con URI inicial; comprobar permiso persistente R/W exacto y no activar documento individual; conservar conexión previa si falla. Sin OAuth, ZIP, gateway ni cambios en datos reales.
- Contrato y validación en docs/architecture/GOOGLE_DRIVE_ACCESS.md; nuevas pruebas de intents/cancelación/navegación en SharedSettingsJourneyDeviceTest, gate startup existente. CI y Drive físico pendientes. Si el proveedor no ofrece árbol, no se puede declarar biblioteca conectada ni recuperar el acceso completo por esta vía.

## P0 — Importación directa sin copia obligatoria (26/11/2026)

- Base main b148a660, #119 y #120 fusionadas. Rama fix/shared-import-no-backup-20261126: se confirman tres dependencias heredadas del backup en MainActivity (selector, recepción y publicación). Se elimina el requisito de ZIP y se comparte el criterio de permisos/identidad entre Ajustes, asistente e importación; la última sincronización comprobada se distingue del permiso de escritura persistente para permitir staging offline.
- Conservados BookImporter, SHA-256, publicación con verificación de originales, cola de sincronización, copia opcional y relectura antes de retirar staging. Se comprueba la URI esperada dentro del mutex de sincronización. Regresiones: SharedWriteAccessTest, BatchImportTest y SharedLibraryJourneyTest (dos Room y almacenamiento sintético sin ZIP, offline/reconciliación). CI y Drive físico pendientes. No fusionar hasta controles verdes; publicación automática monotónica por auto-publish-updates.yml.
- Siguiente acción: verificar gates exactos de la PR, fusionar, verificar CI main y release firmada con checksum/aviso. Mantener #103 abierta hasta prueba física A/B.

## Colisiones SAF — rama derivada de #119

- Base 5c8ab9f, rama fix/saf-hash-collisions-20261125 aislada mientras CI de #119 activo. c3acc49 conserva todos los candidatos por nombre y verifica hash/tamaño al resolver recibos; d22928e reutiliza originales homónimos; 751dd18 prueba dos bases Room con archivos homónimos del mismo tamaño y distinto contenido, sin escrituras de originales. CI y Drive físico pendientes. No se elimina ningún original. PDF instrumental aislado despriorizado por propietario; conservar prueba. Integrar con #119 cuando finalice su CI, sin fusionar WIP.

## Corrección SAF e instrumentación — 25/11/2026

- #120 integrada en main 4ae9d425 con 4/4 gates. #119: logs confirman selector antiguo en SettingsBackupJourneyDeviceTest y fallo independiente de hint PDF. Corregido selector e5ff677; identidad SAF por authority/documentId y enrutado exclusivo JSON b568c92; tamaño desconocido y nombre seguro 92ce93f. CI nuevo pendiente. Colisiones de nombres ya existentes siguen fail-closed por recibos basados en nombre; no afirmar resueltas. Pendiente prueba PDF, cobertura DocumentsProvider, migración y Drive A/B. No activar ni fusionar WIP.

## Continuidad activa — agente único ChatGPT (25/11/2026)

- Codex agotó sus tokens según propietario; ChatGPT retoma el desarrollo y la automatización horaria activa. #120 aporta conservación de conflictos de notas, HEAD fbb152f, CI pendiente de completar; revisar antes de fusionar.
- PR #119: cuatro checks verdes en HEAD anterior e2afdeb (no extrapolar al HEAD nuevo). Nuevo incremento: conexión de carpeta legible persistida, migración aditiva con verificación de originales antes de cambiar conexión, asistente de una sola selección de árbol y metadatos en _Sincronizacion. Sin crear ZIP de biblioteca, backup ni JSON de avances durante la configuración nueva. Canal JSON histórico preservado, se lee antes de migrar y se suspende en modalidad nueva. Pruebas de selector y dos bases Room actualizadas, no ejecutadas aún en el HEAD nuevo.
- Restricciones pendientes: prueba física SAF A/B, originales existentes sin catálogo (importación controlada), concurrencia real del proveedor. No fusionar antes de validar; no eliminar archivos históricos. Si la carpeta antigua contiene .bin, elegir otra carpeta para migrar, sin borrarlos. Publicación automática por eventos de main, pendiente acreditación.
- Próxima acción: revisar CI del último HEAD #119, completar importación controlada de originales preexistentes y pruebas de migración/recuperación; cerrar solo incrementos verificables. No reactivar OAuth ni gateway.

## PRIORIDAD ACTUAL — P0 #103, biblioteca única Drive sin OAuth propio

- Estado: #106/#108/#110/#111/#109/#114 fusionadas históricamente; #115/#116 suspendidas y conservadas. No activar gateway ni usar contenedores por dispositivo. No confundir código disponible con función terminada.
- Primera evidencia de riesgo: #95 registra Drive ausente del selector de árbol en tablet; seleccionar documento no prueba acceso a carpeta. Confirmar primero el soporte de selección de carpeta, permisos persistentes y lectura/escritura entre dos dispositivos reales. Si falla, documentar la limitación y evaluar una alternativa sin OAuth propio, sin simular éxito.
- Implementación: inspección focalizada de SharedLibrary/SharedDocumentStore y flujos de Ajustes; reutilizar SAF y hash; nombres/extensiones originales, metadatos en subcarpeta técnica, no duplicar ni sobrescribir originales. Proteger legado y mantener backup/restauración. Incrementos verticales probados, publicados y notificados; prioridad posiciones, luego resto de datos de usuario.
- Protocolo general ya presente en docs/protocol/ai-development-protocol.md; aplicado mediante AGENTS.md. No releer todo ni repetir controles sin cambios relevantes. Agente 1 único. Automatización P0 actualizada con nueva directriz; cada ejecución consulta #103.
- Criterio de cierre: prueba real A/B, offline y reconciliación, apertura desde otro lector, integridad y publicación oficial verificada. No se ha realizado esa prueba todavía.

## DIRECTRIZ DE VERSIONADO OBLIGATORIA — 25/11/2026
- Por orden del propietario, `versionName` y `versionCode` aumentan estrictamente en cada nueva APK oficial. Prohibido reutilizar tags/versiones o sobrescribir una release. Obligatoria validación automática contra el máximo publicado, coincidencia tag/APK, firma y checksum, detección desde versión anterior.
- Directriz registrada en AGENTS.md, protocolo y docs/automatic-updates.md. Este commit es documental: el refuerzo del control explícito de monotonía en el workflow deberá verificarse/implementarse en la siguiente modificación del publicador (coordinar PR #104). No atribuir al presente commit cambios ejecutables.
 
## DETECCIÓN FIABLE DE ACTUALIZACIONES — 25/11/2026
- v0.1.128 publicada, repositorio público y ambos assets presentes. Detectados fallos de diseño: polling iniciado en Splash consumía intervalo aunque se cancelara; aviso transitorio consumía permanentemente el tag; errores de red indistinguibles de versión actual.
- Corrección: omitir Splash, intervalo desde respuesta, caché en proceso, avisos diferenciados y diagnóstico/reintento desde Ajustes. Conserva validación firma/checksum y notificaciones Android. Pruebas JVM clasificación respuesta; CI y validación física pendientes. La causa exacta de cada dispositivo no se conoce sin su diagnóstico.
## CONFIGURACIÓN IA — claves independientes y respaldo predeterminado, 25/11/2026
- Ajustes vuelve a enlazar a configuración IA y muestra estado por proveedor al regresar. Dos campos independientes, vacíos y enmascarados, con guardado cifrado, prueba real independiente, enlace oficial y eliminación confirmada.
- Gemini principal; Groq respaldo para cuota/servidor/timeout por defecto en nuevas configuraciones. Se preserva el consentimiento legado desactivado cuando existía una clave (no distinguible de revocación expresa), con activación visible; no se transmiten fragmentos a un proveedor previamente desautorizado sin acción del usuario. Se preservan claves existentes, modelo Gemini y decisión del lector. Sin credenciales reales en tests.
- Prueba Android AiSetupJourneyDeviceTest añadida al gate startup QA; estado: implementación en rama, CI y conexión con claves reales pendientes.
## INVESTIGACIÓN CI — pérdida de foco en Ajustes, 25/11/2026
- PR #100, HEAD `34762e511faa8f28154843da1680699cac02bf61`: dos intentos de [startup smoke](https://github.com/JavierRB35/Android_EReader/actions/runs/45614799099) fallan en los mismos cuatro tests de Ajustes con `RootViewWithoutFocusException`, 16/20 correctos. PR #99 reproduce el patrón. La causa exacta de la ventana que toma foco no aparece en los logs existentes.
- Causa de no determinismo identificada por inspección: el smoke ejecutaba debug 0.1.0 con QA_BUILD=false y consultas a Releases reales; UpdateRuntime puede presentar avisos asíncronos que interfieran en recorridos de UI. Se usa la variante QA aislada ya existente (`-PBIBLIOTECA_QA=true`) para el smoke completo, sin retirar ninguna prueba ni cambiar el APK de producción. Añadidos diagnósticos de ventanas, actividades, energía y logcat ante un fallo, conservando el código de salida original.
- El intento c962703 falló antes de los tests: el runner ejecuta cada línea de `script` por separado, rompiendo el bloque if/fi. Se extrae a `scripts/android-startup-smoke.sh`, se invoca en una sola línea y se añade `sh -n` previo. Se conserva la suite y el código de salida.
- Hipótesis de foco pendiente de confirmar con CI del nuevo HEAD; no afirmar causa raíz ni publicación hasta resultados. QA de selector usa monitor sintético, no Drive real. Coordinar la corrección común con PR #99 y restantes ramas tras comprobarla.
## BORRADO DE NOTAS Y SUS MARCADOS — 23/11/2026

- Rama `fix/note-deletion-clears-highlight-20261123`. Cuando se elimina una `NOTE` con selección de texto, `ReadingRepository.setDeleted` envía a la papelera **en una sola transacción Room** esa nota y cualquier subrayado simple (`HIGHLIGHT` sin texto de nota propio) que corresponda al **mismo libro, locator exacto y cita exacta**. No elimina subrayados de otros lugares que tengan idénticas palabras ni marcadores, ni toca los libros originales.
- EPUB (Readium y TextView), MOBI y PDF/OCR ya observan en tiempo real las anotaciones activas: desaparecen nota y subrayado al cambiar la lista emitida por Room. La anotación y el subrayado asociados permanecen en la papelera con su historial para backup; restaurar la nota vuelve a dibujar su propia marca, pero no reactiva automáticamente un subrayado independiente.
- Prueba Android de regresión ampliada en `EpubAnnotationMarksDeviceTest`: borrado selectivo con notas y marcados superpuestos, preservación de otro locator y cita, lectura de Room, y restauración. **Estado al registrar: código escrito en rama; CI y test en dispositivo pendientes de resultado.** No afirmar QA en teléfono hasta disponer de evidencia.

## MARCA MINIMALISTA Y SPLASH DE ARRANQUE — 22/11/2026

- Rama `feature/minimal-brand-splash-backup-20261122`. Se introduce icono adaptable nativo de e-reader (no libro abierto), destello IA violeta, splash de dos segundos y firma **CJRB — Carlos Javier Ruiz Bermúdez**.
- `SplashActivity` inicia en paralelo la rutina SAF de comprobación/actualización del mismo ZIP, sin esperar su finalización para abrir BibliotecaAI. Sin destino autorizado informa «Copia sin configurar» y no simula avance.
- Se preservan `BackupRoutine` (fingerprint, mutex, verificación, recuperación) y `MainActivity` (refresh en retorno); sin OAuth.
- Prueba nueva `SplashActivityLaunchTest` añadida a la puerta de arranque Android. Ver `docs/ux-bibliotecaai-brand-splash-20261122.md`. **Compilación CI / test Samsung: pendientes de evidencia.**

## GESTOS DE LECTURA V2 — DESLIZAMIENTO HORIZONTAL EXCLUSIVO — 22/11/2026

- **Directriz posterior que sustituye la anterior de flechas:** en EPUB, MOBI y PDF no hay flechas ni cambio por toque en los bordes. Una pulsación breve en el área de lectura muestra/oculta las herramientas (concentración). Una pulsación prolongada sobre una marca guardada abre su nota en modal; sobre texto sin marca abre selección contextual (EPUB/MOBI) u OCR de selección (PDF).
- Los gestos de avance/retroceso son solo deslizamientos horizontales intencionados. El detector compartido bloquea el eje vertical desde el principio para evitar saltos por scroll diagonal y descarta multitáctil/desplazamientos pequeños. EPUB nativo y Readium vertical cambian recursos del spine; EPUB paginado usa el cambio horizontal interno de Readium; MOBI cambia bloque de texto; PDF pasa página al 100 % de escala, mientras que con zoom el mismo gesto hace pan sin pasar.
- Readium 3.0.3 no expone `disablePageTurnsWhileScrolling`; su contenedor cancela los desplazamientos horizontales cuando son navegaciones deliberadas y normaliza la componente X durante scroll vertical para evitar cambios accidentales por diagonales. Se elimina la navegación por bordes y se mantiene selección contextual. Las notas nativas ya pintadas se validan por locator. MOBI y PDF ocultan controles en concentración.
- Rama de trabajo: `feature/swipe-only-reading-navigation-20261122`. QA: test JVM `HorizontalSwipeGestureTest`, pruebas Android adaptadas de EPUB/MOBI/PDF y arranque. **Estado: pendiente CI y validación táctil en Samsung hasta verificar los enlaces de Actions.**

## NAVEGACIÓN VERTICAL — CONTROLES DE CAPÍTULO — 22/11/2026

- Rama `fix/vertical-reader-chapter-buttons-20261122`: en EPUB con desplazamiento vertical, flechas inferiores cambian capítulos del orden de lectura en selección nativa y maquetación Readium. Las pulsaciones laterales nunca cambian capítulos; el modo paginado mantiene la navegación tradicional de páginas.
- Concentración: el menú, progreso y marcador se ocultan sin quitar las flechas inferiores. Se puede entrar desde el menú o tocar texto sin marcar y salir tocando texto sin marcar. Tocar una marca con nota sigue abriendo su modal, sin cambiar el estado del menú.
- MOBI conserva navegación por bloques (sin capítulos EPUB estructurados) y PDF conserva paginación; se amplía de forma opcional el ScrollView de marcas para el lector nativo EPUB sin alterar MOBI.
- Verificación prevista: CI JVM/compilación, instrumentación de arranque y comprobación de scroll lateral en Samsung. Estado: **rama de trabajo hasta comprobar CI**.

## CORRECCIÓN DEL ARGUMENTO — posición, generación IA y borrado — 21/11/2026

- Rama `fix/ai-synopsis-cta-place-fallback-20261121`, intervención delimitada en ficha y consulta IA; no se toca el motor de anotaciones.
- El botón se ubica **debajo de Colecciones y encima de Abrir lector**, sin segunda copia arriba del título. Sin argumento dice **Añadir argumento** e inicia inmediatamente la generación de argumento del libro con la IA; no abre un editor manual vacío.
- Reutiliza el mismo muestreo de libro, validación, almacenamiento Room, etiquetas y fallback `AiFallbackRouter` de Consultar IA. Gemini es principal; Groq solo se usa tras un error recuperable y con clave y autorización activada (paridad con `Scriptura/AiRouter.java`). Sin fragmentos fiables no se inventa contenido.
- Tras guardar la generación automática vuelve a la ficha, que muestra **Leer argumento**. El modal permite lectura, edición y borrado con confirmación. Borrar afecta solo a `book_synopses` del libro, conservando notas, etiquetas y original; la copia ZIP ya soporta la entidad.
- QA focalizado: `BookSynopsisActionDeviceTest`, `BookSynopsisDeviceTest`, `BookDetailOrganizationDeviceTest`, `AiFallbackRouterTest`. Estado: **rama de trabajo, pendiente CI y publicación**.

## WIP — Añadir / visualizar / editar argumento desde ficha — 21/11/2026

- Rama aislada `wip/book-synopsis-add-view-edit-20261121` y PR en borrador para coordinación con el resto de agentes; no tocar lectores, motor de anotaciones ni flujos de publicación.
- El acceso `btnSynopsis` deja de ocultarse al no haber sinopsis: «Añadir argumento del libro» abre editor manual. Con sinopsis: «Ver argumento del libro» abre el texto guardado y permite «Editar argumento» sin perder Copiar/Exportar.
- Guardado en `book_synopses` existente (incluida en ZIP), con validación de texto, identificación de edición manual y actualización inmediata del estado del botón. No cambia el esquema ni requiere IA.
- Prueba focalizada `BookSynopsisActionDeviceTest`. **Estado: código enviado a WIP; CI y prueba física pendientes.** Integración a `main` y APK corresponden al integrador.

## FUNCIÓN NUEVA — ARGUMENTO GUARDADO EN FICHA — 21/11/2026

- En consulta IA sobre el libro completo, pulsar **Consultar sin pregunta** solicita un argumento/sinopsis fundamentado en fragmentos de la edición importada; respeta «Evitar spoilers». Con pregunta escrita sigue siendo consulta RAG normal; la interpretación de selección no cambia.
- Una respuesta válida se guarda en la nueva tabla Room `book_synopses`, migración v4→v5. La ficha del libro incorpora acceso compacto arriba, con opción de copiar o exportar TXT mediante el selector Android SAF (local/Drive/cualquier proveedor instalado). No se invoca la IA para releerlo.
- Etiquetas: si el libro continúa sin etiquetas en el instante de guardado, se aceptan y asignan entre tres y cinco propuestas de la IA. Nunca se sustituyen las etiquetas manuales ni se genera un registro cuando falta texto extraíble.
- Copia de seguridad JSON/ZIP contiene la sinopsis; conserva compatibilidad de restauración con formato v1 y no reemplaza una sinopsis local con una del archivo.
- Pruebas: `BookOverviewTest`, `BookTextSourceTest`, `BookSynopsisDeviceTest`, `BookDetailOrganizationDeviceTest`. Documento de aceptación `docs/book-synopsis-20261121.md`. **Estado: rama de trabajo, pendiente CI y APK**.

## CORRECCIÓN P0 — TOCAR MARCA PARA ABRIR NOTA — 21/11/2026

- Reporte de propietario: la marca subrayada con nota no abre el modal al pulsarla. Incidencia relacionada con #44 (intermitencia documentada en MOBI).
- Rama `fix/annotation-mark-tap-modal-20261121`: EPUB nativo y MOBI atan IDs al `Spannable` de la **marca realmente pintada** mediante `AnnotationHitSpan`, evitando localizar por el texto de nuevo durante el toque. `MarkedTextTap` preserva selección larga y desplazamiento, impide que el `ScrollView` robe una pulsación breve sobre una marca y abre la nota tras terminar el despacho táctil.
- `SavedAnnotationSheet` muestra directamente la NOTE cuando coincide con un HIGHLIGHT, en un modal Material de altura ajustada al contenido y desplazable para notas largas. PDF añade un margen de toque máximo de 5 dp sobre la geometría OCR sin buscar texto a ciegas. Readium conserva su decorador oficial y control de borde.
- Pruebas instrumentadas: `SavedAnnotationModalDeviceTest` con TextView adjunto y nota+subrayado superpuestos; `EpubReadingJourneyDeviceTest` ahora toca la marca EPUB y comprueba la nota; `MobiReadingJourneyDeviceTest` ya comprueba el tap real y se ejecuta en la regresión Scriptura.
- Verificación CI y emulador: **pendiente** antes de fusionar/publicar. Validación Samsung físico: **pendiente**, no se proclama hasta evidencia.

## REVISIÓN DE HOME PREMIUM — 21/11/2026

- En `feature/compact-reading-premium-library-20261121` se reduce la tarjeta de reanudación a acceso de 56 dp mínimo (miniatura 32×44 dp), se compactan cabecera/controles y tarjetas de la rejilla, y la cuadrícula pasa a ser el modo predeterminado solo para instalaciones sin preferencia previa.
- Material Components 1.12.0 / Material 3 ya está integrado; se reutiliza en lugar de añadir otro framework pesado. No se cambian motores de lectura, IA, copias de seguridad ni navegación fija.
- Prueba focalizada `CompactLibraryHomeDeviceTest`; documentación `docs/ux-premium-compact-20261121.md`. Pendiente compilar en CI e inspeccionar renderizado Android antes de fusionar y publicar. No confundir con APK v0.1.35.

## DIRECTRIZ NUEVA Y ESTADO — 20/11/2026

- **Sin cuentas:** el propietario prohíbe OAuth, registro con Gmail y acceso mediante
  usuario Google/Supabase. [PR #20](https://github.com/JavierRB35/Android_EReader/pull/20)
  cerrada **SIN MERGE**. La pantalla de cuenta se retira de la navegación y el manifest
  en la nueva rama de backup; no reactivar la autenticación heredada.
- **Cambio obligatorio de backup:** formato principal ZIP completo con **todos los archivos
  originales EPUB/PDF/MOBI** más catálogo, subrayados, marcadores, notas/versiones,
  categorías, etiquetas, colecciones, relaciones y posiciones. Selector SAF permite
  elegir Drive, local u otro proveedor SIN API Drive ni credenciales de Biblioteca IA.
- **Desarrollo en curso — NO INTEGRADO:** rama `feature/complete-saf-backup-no-accounts-20261120`
  modifica exportación/restauración ZIP streaming, comprobación SHA-256, staging seguro,
  reubicación de originales y asignación atómica de rutas Room. Importación JSON previa
  queda heredada con advertencia de ausencia de libros.
- **Evidencia automatizada APROBADA en la rama:** [quality gate #44803507753](https://github.com/JavierRB35/Android_EReader/actions/runs/44803507753) SUCCESS (JVM, compilaciones debug/release sin firmar y APK AndroidTest), [emulador #44803508024](https://github.com/JavierRB35/Android_EReader/actions/runs/44803508024) SUCCESS con **16/16 pruebas instrumentadas**, incluido ZIP completo → originales → Room/revinculación y los tests de lectura; [arranque Android #44803507780](https://github.com/JavierRB35/Android_EReader/actions/runs/44803507780) SUCCESS.
- **Evidencia todavía pendiente:** restaurar en teléfono físico (Drive como proveedor SAF y destino local), espacio insuficiente/interrupción, reinstalación/móvil nuevo y marcas visibles en libros importados. No etiquetar la versión 1.0 como completa; [PR #23](https://github.com/JavierRB35/Android_EReader/pull/23) LISTA PARA REVISIÓN, sin merge.
- Otros agentes continúan con anotaciones y lectura en ramas separadas; revisar
  `docs/COORDINATION.md` e Issues #3/#10 antes de integrar.



## Entrega verificada posterior a 71a89c4 — IA de lectura EPUB/MOBI

- ✅ **PR #13 fusionada en `main` (`3d50bb3`, 2026-11-20)** — `ai/BookTextSource.kt`: manifest/spine EPUB toleran orden de atributos y comillas simples/dobles; el ZIP del EPUB se lee con límite efectivo de 2 MB por entrada incluso si el tamaño declarado no es fiable; las rutas no canónicas de rootfile se rechazan; sin texto falso ante fallo de parseo.
- ✅ **MOBI → RAG:** se elimina HTML/scripts de los fragmentos enviados al modelo y se aplican límites antes de recuperar contexto.
- ✅ **Pruebas JVM nuevas (5)** en `ai/BookTextSourceTest.kt`: spine/atributos, entrada inflada, ruta de rootfile, anti-spoilers y texto MOBI; **CI del head `a9a31d0` verde** [Actions 44780253575](https://github.com/JavierRB35/Android_EReader/actions/runs/44780253575).
- ⚠️ **No confundir con paridad 1.0 completada**: PDF sigue sin selección de capa textual/OCR; las acciones de EPUB/MOBI requieren aceptación E2E en emulador/teléfono tras cambiar fuente, reabrir y restaurar. No se han verificado claves de usuario ni firmado APK definitivo.
- **Siguiente hito P0 recomendado:** texto seleccionable y anclado en PDF (capa digital/OCR local), repintado de subrayados + entrada contextual a IA, con pruebas E2E de #8 y sin publicar release.


---

## ⚠️ Coordinación multiagente activa (leer antes de tocar nada)

Proyecto organizado en **worktrees paralelos** (uno = un agente = una rama):

| Worktree | Rama | Área | Estado 2026-11-20 |
|---|---|---|---|
| `biblioteca-ux/` | `feature/design-system` | **Diseño — agente abandonó; trabajo INTEGRADO** (`cd19d25` + restyle organizador + PdfCoverSource por el canal ZCode) | Cerrado |
| `biblioteca-epub/` | `feature/reader-epub` | Motor EPUB | **ADOPTADO** → `integration/epub-adopted` → main (`789c163`): Readium 3.0.3, EpubOpener/Safety/Reader, 6 tests seguridad + test instrumentado VERDE en emulador |
| `biblioteca-formats/` | `feature/reader-pdf-mobi` | PDF + MOBI | **INTEGRADO** (`4c577f0`) + refinamiento PalmDOC **ADOPTADO** (`2ea9980`) |
| `biblioteca-integration/` | `feature/reader-integration` | Wiring (chat Codex) | **ADOPTADO** → `integration/wiring-adopted` → main (`3ab0159`): ficha→«Abrir lector»→ReaderRouter, navegación 3 espacios, KnowledgeActivity, BoundedZipInputStream; **verificado en emulador leyendo el Quijote real con Readium** |
| `biblioteca-auth/` | `feature/google-auth` | Google Auth | **ADOPTADO** → `integration/auth-adopted` → main (`35120b3`): auth/ (Credential Manager, SecureSessionStore), AccountActivity registrada, guardia de clave pública anón en build.gradle, docs/architecture/adr-008-saf-drive-byok-v1.md (sustituye procedimiento OAuth); 58/58 tests |
| `Androdi_EReader/` | `main` | Coordinador canal ZCode | Integra, verifica y publica; adopciones anunciadas en COORDINATION.md |

**Reglas:** 1 worktree = 1 agente = 1 rama; no tocar el worktree ajeno ni cambiar su rama; no duplicar investigaciones; push frecuentes en la propia rama; fusiones a `main` solo de trabajos verificados y coordinados. El push a `main` puede chocar con otros coordinadores: `git fetch` + merge antes de push.

---

## Estado del proyecto

- **Incremento 0 — Auditoría y base: COMPLETADO** (en `main`).
- **Incremento 1 — Biblioteca local: COMPLETADO** (importación real EPUB/PDF/MOBI, catálogo con búsqueda/estantes/cuadrícula, organizador, ficha, favoritos, Room con migraciones explícitas 1→2).
- **Incremento 2 (lectura) en curso:**
  - ✅ **Sistema de diseño Material 3 INTEGRADO en `main`** (`cd19d25`): tema oscuro con tokens en `res/values/design.xml`, biblioteca editorial con portadas EPUB reales (EPUB2 `meta name=cover` / EPUB3 `cover-image`) con extracción acotada y segura (anti-traversal, límites de tamaño, sin red), cuadrícula adaptativa 2–6 columnas, estados vacíos diferenciados, importación anti doble-toque. 8 tests focalizados de portadas.
  - ✅ **Locators de lectura y anotaciones versionadas INTEGRADOS en `main`** (`ce402d8`): tablas `reading_positions`, `annotations`, `annotation_versions` con **migración 2→3 no destructiva verificada sobre datos reales** en emulador (solo `CREATE TABLE IF NOT EXISTS`; el libro y sus datos sobrevivieron). El esquema v3 (`app/schemas/.../3.json`) queda ahora commiteado por el coordinador (omisión del autor original).
  - ⏳ Motores de lectura EPUB/PDF/MOBI: en desarrollo por los agentes de sus ramas (ver tabla).
  - ⏳ Google Auth + Drive: en desarrollo (rama `feature/google-auth`).
- **Verificación integrada final (main @ adopción auth):** BUILD SUCCESSFUL; **58/58 tests JVM** (9 formatos + 6 metadatos + 8 portadas + 3 límites import + 21 MobiDocument + 6 EpubSafety + 5 AuthPolicy) + **1/1 test instrumentado** (EpubOpeningTest: Readium abre EPUB real con búsqueda de localizadores estables). Emulador: catálogo→ficha→**«Abrir lector»→Readium leyendo el Quijote real** (Capítulo 1 renderizado, OLED, progreso 0%, marcador), navegación 3 espacios con Conocimiento operativo, sin crashes.
- Etiqueta honesta: **Verificado localmente (escritorio + emulador x86_64)**. Sin verificación con servicio: Google Auth real (requiere config del propietario). AndroidIDE ARM64 en teléfono: **Pendiente**.

## Revisión visual del diseño (tarea del agente de diseño, completada por el coordinador)

El agente de diseño dejó pendiente la «revisión visual real… hasta disponer de dispositivo/emulador». El coordinador la ejecutó en emulador: biblioteca Material 3 verificada conforme a `docs/design-system.md` (fondo OLED, superficies grafito, acento cálido, ficha tipográfica sin imágenes ficticias, jerarquía limpia). Pendiente de esa lista: TalkBack, fuente ampliada, tablet y compilación AndroidIDE.

## Plan de diseño asumido por el coordinador (el agente de diseño abandonó)

1. ✅ **Extractor de portada PDF** (`PdfCoverSource`): primera página vía `android.graphics.pdf.PdfRenderer`, sin dependencias, muestreo máx. 360×540 y límite 20.000 px. **Fix con evidencia de logcat**: PdfRenderer exige ARGB_8888 («Unsupported pixel format» con RGB_565). **Verificado en emulador con 2 PDFs reales** (Edge print-to-pdf y PDF artesanal con xref propio): portadas renderizadas; fallback tipográfico intacto para EPUB sin portada.
2. Portada MOBI: bloqueada hasta que el agente de formats defina el extractor de texto («SIN PORTADA» aceptable de momento).
3. Restyle a tokens de `design.xml`: ✅ `OrganizeActivity` + `activity_organize.xml` (título serif, cabeceras de sección en acento, filas con `bia_text`/`bia_text_secondary` vía recursos). `BookDetailActivity` sigue **BLOQUEADO** (el agente de integración lo modifica en su worktree).
4. Accesibilidad (TalkBack, fuente ampliada) y tablet: tras integrar los lectores.
5. El «leer» del catálogo apuntará al motor cuando el agente de integración cablee las actividades aisladas (`reader/` llegó a `main` sin registro en Manifest — trabajo suyo en curso).

## Distribución (Incremento 10 adelantado)

✅ **Workflow de releases firmados integrado** (`d41d5eb`, revisado): `.github/workflows/release-apk.yml` — solo se activa con tags `vX.Y.Z` que sean ancestros de `main` y coincidan con `versionName`; build en 2 jobs con privilegios mínimos; firma vía secretos (`ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`); zipalign + apksigner verify + checksum SHA256; idempotente. **Prerrequisitos pendientes (acción exclusiva del propietario):** crear el keystore de release (nunca en repo) y configurar los 4 secretos en GitHub — **verificado con `gh secret list` (2026-11-20): aún sin configurar**; sin ellos, un push de tag `v*` falla de forma segura en la firma sin publicar nada. **No etiquetar versiones hasta que los incrementos estén revisados.**

## Estado funcional hacia la 1.0 (sesión de finalización)

**Integrado y verificado en `main` (68/68 tests JVM + instrumentado + emulador):**

| Incremento | Contenido | Estado |
|---|---|---|
| 1 — Biblioteca local | Catálogo Material 3 (búsqueda, estantes, grid/lista, portadas EPUB/PDF), organizador (categorías/etiquetas/colecciones), ficha editable, favoritos | ✅ COMPLETO |
| 2 — Lectura | EPUB vía Readium 3.0.3 (offline, sanitizado), PDF con render en proceso aislado, MOBI acotado con rechazo de DRM/PalmDOC; posiciones y progreso persistentes; marcadores y anotaciones desde el lector (versionadas) | ✅ NÚCLEO COMPLETO |
| 4 — Conocimiento | Cuaderno global (KnowledgeActivity): lista, búsqueda, nueva nota, editar con historial de versiones, papelera/restaurar, abrir origen, exportar a Markdown | ✅ COMPLETO |
| 9 — Protección (núcleo) | BackupCodec JSON con 6 tests, restauración **aditiva** por hash con recuento honesto, posiciones solo si más recientes; exportar/restaurar vía SAF desde Ajustes | ✅ NÚCLEO (sin copia de archivos originales ni copias periódicas) |
| 10 — Distribución | Workflow releases firmados + docs de firma + comprobador de actualizaciones (GitHub Releases público, instalación manual) | ✅ PARCIAL (falta: keystore/secretos verificados en un tag real, firma de producción) |
| §18.4 Ajustes | Pantalla Ajustes con diagnóstico real de servicios, acceso a cuenta, acerca de | ✅ COMPLETO |

**Bloqueados por credenciales/servicios del propietario (adaptadores no verificables sin ellos):**

| Incremento | Bloqueo | Acción del propietario |
|---|---|---|
| 5-6 — Sync + multiusuario | **REVISIÓN DEL PROPIETARIO INTEGRADA**: sus 3 hallazgos corregidos vía PR #5 (fusionado `929b08b`, repo alineado con el esquema endurecido `initial_schema_hardened` YA DESPLEGADO: append-only real en versiones, `user_id default auth.uid()`, FKs compuestas de tenant en 10 relaciones, API solo autenticada). **Bug de pérdida corregido** (`c2884ac`): el motor JAMÁS descarta la cola por errores HTTP — fallo registrado en la entrada (intentos+error), aislamiento fila a fila cuando un lote falla, 4xx permanente se conserva para revisión. 77/77 tests. Pendiente: propietario aplica claves en `local.properties` + OAuth Google (punto B) para pruebas con sesión real |
| 5 — Google Auth real | Google Cloud sin configurar (OAuth) | **CANCELADO** por directriz posterior: ver ADR-008; no configurar OAuth ni la sincronización histórica Supabase |
| 7-8 — IA (Gemini/Groq) | ~~Sin claves~~ **IMPLEMENTADO (BYOK)**: AiKeyStore cifrado (Keystore AES-GCM), Gemini + Groq con errores diferenciados, asistente guiado con PRUEBA REAL, chat con RAG por capítulos, referencias [n], anti-spoilers por progreso, historial JSON. **Pendiente:** verificación con claves reales del propietario (asistente→Guardar y probar) y análisis de imágenes |
| 3 — OCR | PDFs escaneados de prueba | ML Kit (evaluar tamaño en AndroidIDE) |

**Recuperación de originales (ADR-008):** OriginalLinker vincula por SHA-256 (nunca por nombre) con copia local para offline; la ficha detecta archivo ausente y ofrece «Vincular archivo original…» vía SAF (Drive o cualquier origen); sin duplicar fichas. 4 tests de revinculación. Backup incluye ahora **versiones de anotaciones** (export+restore).

**Pendientes técnicas propias del código:** OCR de PDFs escaneados (ML Kit — evaluación de tamaño en AndroidIDE pendiente), accesibilidad (TalkBack, fuente ampliada), tablet, portada MOBI, copia de archivos originales dentro del backup (hoy: metadatos + guía de revinculación), copias periódicas.

**Verificación obligatoria pendiente en el teléfono (propietario):** `sh ./build-on-phone.sh` en AndroidIDE-Rv2. Nota operativa: Readium aumenta la memoria de la fusión dex (en escritorio se resolvió con `-Dorg.gradle.jvmargs=-Xmx3g` por línea de comandos); si el teléfono se queda sin memoria, evaluar JAVA_OPTS en `build-on-phone.sh` con precaución (la prohibición de `-Xmx2048m` en `gradle.properties` sigue vigente).

## Problemas abiertos / bloqueos

- Ninguno bloqueante para `main`.
- Los commits `c1b3b29` (formats) y `655dbda` (integration) comparten mensaje pero distinto SHA: el agente de integración ya está absorbiendo el trabajo de formats; al fusionar, revisar duplicación.
- Los agentes activos aún no han hecho push de sus ramas: la integración de los lectores espera a sus commits públicos.

## Siguiente acción concreta

1. ✅ `PdfCoverSource` publicado (`81a1746`); ✅ `feature/reader-pdf-mobi` integrado (`4c577f0`); ✅ restyle del organizador publicado (`5fbd07c`); ✅ checkpoint de `feature/reader-integration` integrado (`70484ee`) con su `docs/COORDINATION.md` y **reconciliación de coordinación publicada** (identificación del canal ZCode, corrección del estado real de main, protocolo de anuncios y fusiones). 44/44 tests tras cada merge.
2. Vigilar pushes de `feature/reader-epub` (EPUB staged: EpubOpener/EpubReaderActivity/EpubSafety + test instrumentado), `feature/reader-integration` (wiring: ReaderRouter, KnowledgeActivity, navegación 3 espacios §9.1, endurecimiento de importación con BoundedZipInputStream), `feature/google-auth` (10 ficheros en curso). **Conflicto anticipado ya analizado:** su wiring edita MainActivity/activity_main desde base pre-diseño → al integrar, aplicar su cableado funcional sobre las versiones de diseño de main. Puntos calientes: `Daos.kt`, `AppDatabase.kt`, `AndroidManifest.xml`, `BookDetailActivity.kt`.
3. Los lectores integrados (`reader/`) están **aislados** (sin registro en Manifest): el cableado en ficha/catálogo lo completa el agente de integración; el coordinador lo verificará al llegar a `main`.
4. Actualizar este documento en cada integración. AndroidIDE-Rv2 en teléfono sigue pendiente de disponibilidad.


## Nueva funcionalidad en revisión — instalación sin navegar a GitHub (20/11/2026)

- **Petición del propietario:** reemplazar los botones que llevaban a GitHub por
  **«Instalar actualización»** y descarga en la propia Biblioteca IA, como Scriptura.
- [PR #30](https://github.com/JavierRB35/Android_EReader/pull/30), rama
  `feature/in-app-verified-apk-installer-20261120`: descarga y comprueba la APK
  firmada y el fichero SHA-256, paquetes y certificado, y abre instalador nativo
  de Android con autorización del usuario; FileProvider restringido a caché
  `updates/`, notificaciones ya no llevan a GitHub. Sin cuentas ni OAuth.
- **En revisión, NO integrada a main.** CI Android y tests de URL/hash/FileProvider
  pendientes. Prueba física necesaria de descargas, permiso instalar desde esta
  fuente, confirmar/rechazar instalación y preservar libros/notas. No declarar
  instalación silenciosa ni QA física realizada.

## Ficha compacta de libro y organización desde la propia pantalla (PR #25 · 20/11/2026)

- Rama: `feature/compact-book-detail-inline-organize-20261120`; PR [#25](https://github.com/JavierRB35/Android_EReader/pull/25). Basada en `2ef2041`; los cambios de backup ZIP SAF de PR #23, integrados durante el desarrollo, se conservan al fusionar.
- Problema de UX constatado en las capturas Samsung del propietario: campos presentados en filas verticales y segunda tanda de botones repetidos, obligando a desplazarse para llegar a «Editar datos», categorías, etiquetas, colecciones y estado.
- Nueva distribución OLED en `activity_book_detail.xml`: título y autor acotados; formato, tamaño y fecha en una franja; estado/favorito compactos; tres filas de organización seleccionables; «Abrir lector», «Consultar IA» y «Editar datos» visibles en la zona inferior. La pantalla normal **no requiere scroll**; el `ScrollView` solo es reserva para pantallas muy pequeñas o fuentes de accesibilidad aumentadas.
- `BookOrganizationEditor.kt`: diálogo desde la propia ficha para marcar o desmarcar elementos existentes o crear+asignar un elemento nuevo. Categoría raíz, etiqueta y colección se insertan y enlazan al libro en **una transacción Room**; los nombres iguales sin distinguir mayúsculas se reutilizan, desasignar no elimina elementos del catálogo y no altera otros libros. Sin cambios de esquema ni backup.
- Al tocar el estado se abre selector explícito de estado; favorito, IA, edición de metadatos, apertura de lector y revinculación de original por hash se conservan.
- Evidencia: [Android UI instrumentado #44805098468](https://github.com/JavierRB35/Android_EReader/actions/runs/44805098468) **SUCCESS, 2/2**, probado con viewport reducido a `900×1900 px` y sin desplazamiento vertical; [quality gate #44805098643](https://github.com/JavierRB35/Android_EReader/actions/runs/44805098643) **SUCCESS**; [OCR/lector emulador #44805098464](https://github.com/JavierRB35/Android_EReader/actions/runs/44805098464) **SUCCESS**. Smoke de arranque separado en curso al documentar.
- Limitación: no se ha verificado el diseño aún en el Samsung físico ni a escalas de fuente extremas. No distribuir APK ni afirmar aceptación de dispositivo hasta confirmar.


## Cierre obligatorio de modificaciones — 25/11/2026
- Directriz del propietario: validar → fusionar en main → publicar nueva APK oficial verificada → eliminar rama de trabajo fusionada, tras verificar HEAD y ausencia de dependencias o cambios pendientes. Registrada en AGENTS.md y protocolo. Se mantienen las puertas de calidad, la numeración creciente y la conservación de ramas activas/protegidas. Cambio documental; no se eliminan ramas existentes en esta actuación.
