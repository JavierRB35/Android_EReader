# Registro vivo de regresiones — BibliotecaAI

No confundir una corrección escrita con una verificación realizada. Antes de fusionar cambios relacionados, comprobar los casos de esta tabla y los documentos enlazados. Las suites JVM y startup smoke se ejecutan sobre cada PR/main y son requisitos de la publicación automática. No retirar las pruebas existentes ni falsear resultados.

| Incidencia | Causa/contrato | Prueba permanente | Estado de verificación |
|---|---|---|---|
| Biblioteca: los controles vuelven en el primer libro (30/12/2026) | Desplazarse hacia abajo oculta los controles; llegar al primer libro los muestra sin la flecha y con ese libro entero a la vista; a media lista siguen ocultos; tirar hacia abajo estando arriba nunca los oculta | LibraryHomeUxDeviceTest.controlsHideWhileBrowsingAndReturnAtTheFirstBook y verticalDragExpandsBothWaysWithoutMovingTheFirstBookDuringResize | CI de la PR. Teléfono pendiente |
| Lector: texto suave en OLED (28/12/2026) | En OLED el libro usa `ReaderPalette.page` (`#B9B1A2`) sobre negro puro; controles, paneles y los otros tres temas conservan su color; el contraste del libro no baja de 7:1 en ningún tema | ReaderComfortTest (JVM) | CI de la PR. Teléfono pendiente |
| Lector: búsqueda, índice, voz y panel «Aa» (26/12/2026) | Un resultado de búsqueda abre su propia aparición, no la primera palabra igual del capítulo; una entrada del índice con `#id` abre en su sitio; «Escuchar» empieza en la primera línea visible y pausar no pierde el punto; cambiar letra, espacio o márgenes conserva el carácter de arriba; `NativeEpubText.parse` no cambia ni un carácter del texto | EpubSearchMatchTest, ReaderComfortTest, ReaderSpeechTest, CoverArtTest (JVM); EpubReaderLaunchTest, EpubReadingJourneyDeviceTest, MobiReadingJourneyDeviceTest | Verificado en emulador API 34 el 26/12/2026 (JVM y dispositivo sin fallos). Teléfono pendiente |
| Revisión de UX para la 1.0: tanda 5, lector a pantalla completa (23/12/2026) | El texto ocupa siempre toda la ventana y los controles flotan encima (`INVISIBLE`, nunca `GONE` ni en un `LinearLayout` con el texto): mostrarlos u ocultarlos no pide layout ni mueve el desplazamiento, y no puede reabrir el cuelgue de «Preparando el texto adaptable…». Con los controles a la vista un toque o deslizamiento solo los esconde. Los títulos de «Texto adaptable» son spans sobre el mismo texto: `NativeEpubText.readable` no puede cambiar ni un carácter. MOBI tiene lista «Notas»; el índice EPUB marca el capítulo actual; la lista de notas muestra el texto escrito; los resúmenes por lotes no enseñan `e.message` | `EpubReaderLaunchTest.assertReaderLaunches` (abre oculto, toque en el centro, mismo desplazamiento y mismo `Layout`, «estás aquí»); `MobiReadingJourneyDeviceTest` (`showControls` comprueba que el desplazamiento no cambia; lista «Notas»); `NativeEpubTextTest` (texto idéntico y títulos localizados, JVM); `EpubChapterNavigationTest` (capítulo actual y línea de nota, JVM); `BatchImportTest` y `LibrarySelectionTest` (JVM) | Verificado localmente el 23/12/2026: 421 JVM; en emulador solo las clases de lector y anotación afectadas (33 pruebas) en instalación limpia. A mano: tocar el centro y deslizar a continuación, varias veces, sin cuelgue. Prueba física pendiente |
| Revisión de UX para la 1.0: tanda 4b (23/12/2026) | Configuración de IA con Gemini solo y el resto plegado. Ningún mensaje interno de excepción en pantalla. Un libro ya abierto no dice «Sin empezar». Avisos de actualización como interruptor con estado; diagnóstico solo en «Opciones avanzadas». MOBI con flecha de volver, letra en %, tema compartido y marcador de un toque; diálogos del lector con el tema claro activo. La bienvenida cabe en 720×1280 con letra ×1,3 y conectar lleva a «Toda la biblioteca» | `AiSetupJourneyDeviceTest` (plegado y despliegue), `UserMessageTest` (JVM), `LibraryHomeUxDeviceTest.cardsShowOriginalYearEditionFallbackAndUnknownInEveryView` («Empezado»), `SettingsLayoutDeviceTest`, `MobiReadingJourneyDeviceTest.readerChromeMatchesEpubBackArrowPercentSharedThemeAndOneTapBookmark` | Verificado localmente en emulador el 23/12/2026: 416 JVM y 62 de dispositivo sin fallos. Bienvenida, aterrizaje tras conectar y refresco de «Continuar leyendo» sin prueba automática. Pendiente: teléfono y Drive real |
| Revisión de UX para la 1.0: tanda 4a, lector (23/12/2026) | «Subrayar» y «Anotar» primero en la barra de selección; marcador EPUB de un toque (pulsación larga para nota); búsqueda en el libro con contexto y capítulo | Suites existentes de anotación y selección (DefinitionSelectionDeviceTest, EpubReadingJourneyDeviceTest, MobiReadingJourneyDeviceTest, EpubAnnotationMarksDeviceTest) | Solo CI; sin prueba automática propia del orden del menú ni del marcador de un toque. Emulador y prueba física pendientes |
| Revisión de UX para la 1.0: tanda 3 (23/12/2026) | Sin clave de IA, «Consultar IA» explica y deja declinar antes de abrir la configuración. La biblioteca vacía ofrece conectar e importar. Un solo nombre: «Biblioteca IA», «carpeta de la biblioteca», «Toda la biblioteca», «Subrayado», «Tu nota». «Año desconocido» no se pinta | BookSynopsisActionDeviceTest (diálogo de clave); LibraryHomeUxDeviceTest (línea sin año); KnowledgeExportTest; modales de anotación EPUB/MOBI | Solo CI: escrito sin compilación local ni emulador. Bienvenida y vuelta a la biblioteca tras conectar sin prueba automática. Prueba física pendiente |
| Revisión de UX para la 1.0: tanda 2 (22/12/2026) | Ficha con portada, año y serie; «Eliminar del dispositivo» en el menú ⋮ solo si hay copia local. Ninguna etiqueta se corta ni se parte en pantalla estrecha o con letra ×1,3: pestañas de la biblioteca y etiquetas de la barra inferior en una línea con autoajuste (MaterialButton no admite aquí dos líneas), «Estado» encima de su valor, «Descargar» en una línea. La cabecera de la biblioteca no debe volver a crecer: «Continuar leyendo» en dos líneas, buscador sin rótulo flotante, márgenes solapados conservando 48 dp táctiles | CompactLibraryHomeDeviceTest (etiquetas y pestañas en una línea con autoajuste; tarjeta compacta); BookDetailOrganizationDeviceTest a 900×1900; BookDetailLocalCopyRemovalDeviceTest (menú ⋮); LibraryHomeUxDeviceTest | Verificado localmente en emulador UX_Review_P6: 36 de 37 pruebas instrumentadas de ficha y biblioteca (la restante, BookDetailUnassignDeviceTest, choca con las etiquetas del emulador) y capturas a Pixel 6, 720×1280/320 dpi y letra ×1,3. Primer libro del 44,1 % al 38,4 % de la altura en Pixel 6. CI y prueba física pendientes |
| Revisión de UX para la 1.0: paso de página por pantallas en el lector (22/12/2026) | Decisión del propietario del 22/12/2026 (11:50), que sustituye en este punto la exclusión del 28/11 de no tocar los gestos laterales: en «Texto adaptable» y en MOBI, deslizar de lado o tocar un borde (22 % de cada lado) avanza o retrocede una pantalla sobre un límite de línea y solo al final o al principio se cambia de capítulo o bloque; el centro muestra u oculta los controles; un toque sobre un subrayado o nota abre la nota aunque esté en el borde. Contratos que no deben romperse: `pageBy` quita el cursor que `TextView` deja en la línea tocada (si no, el pre-dibujado deshace el avance); `ReaderPaging.next` devuelve fin cuando la última línea ya se ve entera y `previous` cuando solo queda el margen superior (un solo gesto cruza el capítulo); `paintNativeMarks` quita la selección tras `setText` (si no, subrayar devuelve la lectura al principio del capítulo). «Diseño original» conserva sus gestos y es el único que ofrece «Cambiar a páginas» | ReaderPagingTest (8 casos, JVM); HorizontalSwipeGestureTest; EpubReaderLaunchTest.pageTurnsMoveOneScreenOnLineBoundariesAndChangeChapterOnlyAtTheEdges (startup smoke; toque real en el borde; falla sin el arreglo del cursor y sin el del repintado de marcas) | Verificado localmente en emulador UX_Review_P6 (API 34), también a 720×1280/320 dpi con letra ×1,3: recorrido manual EPUB y MOBI, 20 cruces de capítulo sin atasco, y 34/34 pruebas instrumentadas del lector. CI y prueba física pendientes. En MOBI, retroceder al principio de un bloque abre el anterior por su inicio, no por su última pantalla |
| Revisión de UX para la 1.0: el lector EPUB se quedaba en «Preparando el texto adaptable…» (22/12/2026) | `showNativeChapter` espera el layout del capítulo en un `OnPreDrawListener`, pero nadie garantizaba un fotograma: si el capítulo nuevo mide lo mismo que el anterior, `setText` no pide layout y solo invalida; con el `TextView` ya invalidado bajo la superficie `INVISIBLE` (basta un toque antes de deslizar) esa invalidación no programa nada, y `nativeScroll.invalidate()` tampoco por estar oculto. Ahora se pide el layout del texto y se invalida la superficie de carga visible; mientras el listener espera, mantiene los fotogramas con esa misma superficie | EpubReaderLaunchTest.sameHeightChapterIsRevealedEvenWhenTheHiddenTextCannotScheduleAFrame (startup smoke; falla sin el arreglo) | Verificado localmente en emulador UX_Review_P6 (API 34): antes 16/24 intentos atascados, después 0/24 en vertical, 0/20 en «páginas», 0/20 con doble deslizamiento y 0/10 girando la pantalla. CI y prueba física pendientes |
| Revisión de UX para la 1.0: tras buscar desaparecían pestañas y filtros y Atrás cerraba la app (22/12/2026) | El modo compacto de búsqueda solo terminaba al perder el foco. `leaveSearch` lo cierra al ocultarse el teclado con la búsqueda vacía, con Atrás (`searchBack`) y con «Limpiar filtros»; el campo no toma el foco al abrir; la barra inferior se aparta con el teclado; `stateAlwaysHidden` evita que el teclado reaparezca al volver de Ajustes | LibraryHomeUxDeviceTest (13 casos) | Verificado localmente en emulador (recorrido manual y 13/13). CI y prueba física pendientes |
| Revisión de UX para la 1.0: «Leer» quedaba fuera de la pantalla en la ficha en móviles pequeños (22/12/2026) | «Leer» y «Descargar» van fijos bajo el contenido desplazable de `activity_book_detail.xml`; no deben volver al interior del desplazamiento | BookDetailOrganizationDeviceTest (4 casos, 900×1900 como en CI); BookDetailLaunchTest; CompactLibraryHomeDeviceTest | Verificado localmente en emulador a 720×1280/320 dpi, también con letra ×1,3, con libro descargado y sin descargar. CI y prueba física pendientes |
| Gráficos de «Análisis de lectura» (22/12/2026) | Un tramo, día u hora sin registro nunca se dibuja ni se promedia como cero; el color de cada modalidad es fijo; la tabla ofrece los mismos datos que el gráfico | ReadingChartModelTest; ReadingDashboardDeviceTest.chartTableDrillDownAndSavedViewSurviveNewLaunch | Implementado; CI pendiente; revisión visual en dispositivo pendiente |
| «Mi lectura» y «Notas» cargaban el catálogo entero (22/12/2026) | Con biblioteca grande, ninguna pantalla materializa la tabla `books` ni las sinopsis: el panel usa `ReadingCatalogue.load` (libros propios + nombrados por registros de lectura) y «Notas» `observeAnnotated()`. El buscador espera 250 ms; el modo de biblioteca grande no lee las huellas del catálogo | ReadingCatalogueTest; ReadingCatalogueDeviceTest.onlyTheReadersOwnBooksAndThoseNamedByReadingRecordsAreLoaded; ReadingDashboardDeviceTest | Implementado; CI y medición en teléfono pendientes |
| Orden y búsqueda de categorías/etiquetas (19/12/2026) | Orden español, búsqueda parcial sin tildes, selección por ID aunque quede oculta, no alterar vínculos ni jerarquía, secciones virtualizadas | OrganizationSearchTest; BookDetailOrganizationDeviceTest.categoryAndTagSearchPreserveSelectionsHiddenByTheQuery, organizerSearchShowsSortedCategoriesAndTagsInSeparateLists | Implementado; CI/prueba física pendientes |
| [#95](https://github.com/JavierRB35/Android_EReader/issues/95) — Drive ausente en tablet v0.1.179 | #96 (9019da52/v0.1.127) abrió documento ZIP; #119 (8e5993e) retiró ruta. Recuperar búsqueda de proveedor con OPEN_DOCUMENT y reintento OPEN_DOCUMENT_TREE con hint; nunca aceptar documento como árbol, persistir R/W exactos, no crear ZIP. [Contrato](../architecture/GOOGLE_DRIVE_ACCESS.md) | SharedSettingsJourneyDeviceTest: folderOnlyAndCancelReturnsToChoice, driveSearchUsesOpenDocumentAndCancelReturnsToChoice, driveDocumentIsOnlyNavigationHintAndNeverActivatesLibrary, sharedFolderCheckOpensTreeWithoutChangingExistingConnection; SharedLibraryJourneyTest, SharedWriteAccessTest | Implementado en rama; CI y Drive real A/B pendientes; acceso completo no acreditado |
| Original ausente / ZIP recuperable | No sustituir copia buena si faltan originales; conservar recuperación | CompleteBackupIntegrityInstrumentedTest, CompleteBackupRestoreInstrumentedTest, SingleFileBackupInstrumentedTest | Ver evidencia de cada release; Drive físico pendiente |
| Biblioteca vaciada / libros borrados resurgen | Distinguir retirada local, baja definitiva y nuevo catálogo; preservar originales y lápidas | StorageFolderRebuildTest, BookDeletionJourneyTest, SharedFileStoreJourneyTest | Reinicio completo desde cero todavía pendiente; no equivale a traslado |
| Notas al tocar marcas | Rango exacto y modal guardado; no interferir con selección | SavedAnnotationModalDeviceTest, ScripturaMarkTapDeviceTest | Ver CI de cada cambio y Samsung físico |
| [#94](https://github.com/JavierRB35/Android_EReader/pull/94) — selección multipantalla | Arrastre al borde, conserva selección y no cambia capítulo | SelectionEdgeScrollDeviceTest, SelectionEdgeSpeedTest (en PR #94, todavía no integradas) | CI pendiente; Readium y límites de bloque por verificar |

| PR #100 / #99 — pérdida de foco en Ajustes | Cuatro fallos repetibles Espresso, ventana base sin foco; posible interferencia de consulta de releases real en debug. Aislar con variante QA existente y archivar diagnóstico si vuelve a fallar | Se mantienen SharedSettingsJourneyDeviceTest (3 casos) y SettingsBackupJourneyDeviceTest (1 caso), suite startup completa | [Evidencia de fallo](https://github.com/JavierRB35/Android_EReader/actions/runs/45614799099); hipótesis y corrección de aislamiento pendientes de CI |
| Configuración IA ausente y claves mezcladas | Ajustes enlaza IA; campos/guardado/estado independientes, Groq predeterminado para nuevos ajustes, conserva opt-out y cifrado | AiSetupJourneyDeviceTest + AiFallbackRouterTest | Implementación en rama; CI y prueba real pendientes |
| Actualizaciones publicadas no detectadas | No consumir intervalo en Splash/cancelación; caché al navegar, aviso transitorio no consume diálogo; distinguir error de versión actual | UpdateCheckerVersionTest (clasificación HTTP y metadatos), CI startup | Implementación en rama, comprobación física pendiente |
| #142 — catalogación automática sobrescribe datos del usuario | Argumento/categorías/etiquetas solo se añaden si faltan; argumento IA solo con copia local; fichas CLASSIFIED/REVIEW no se reprocesan; estado sincroniza por SHA-256 con processedAt más reciente | BookCatalogTest, ClassificationCodecTest (JVM); AutoCatalogEngineTest, ClassificationSyncDeviceTest, BookSynopsisDeviceTest, BookSynopsisActionDeviceTest (emulador) | Implementado en rama feat/auto-catalog-142; emulador local verde; CI y prueba física (claves IA reales, Drive A/B) pendientes |
| #103 — biblioteca preparada pero importación exige backup | Selector, recepción y publicación no deben depender de ZIP; permiso SAF persistente e identidad válidos; relectura antes de retirar staging; offline conserva originales | SharedWriteAccessTest, BatchImportTest, SharedLibraryJourneyTest.centralImportWithoutBackupRetainsOfflineOriginalAndReconcilesOnSecondDevice | Implementado en rama; CI y Drive real A/B pendientes |
| Arranque lento de «En este dispositivo» con 152.604 libros (13/12/2026) | La vista del dispositivo no lee las huellas del catálogo (`PcCatalogue.hashes`, solo para «Biblioteca completa», y siempre fuera del hilo principal); «Retomar lectura» usa `recentlyOpenedLocal` (SQL con LIMIT) en vez de `booksAll()`; la ficha consulta un solo hash (`browseContains`). Tiempo de primera lista en `PerfLog` («Arranque: primera lista…») | LargeLibraryStartupDeviceTest (instrumentada, regresión general de emulador) | Implementado; CI pendiente; medición en teléfono pendiente |
| «Eliminar de la biblioteca» prometía borrar en Drive y en otros dispositivos (14/12/2026) | ADR-010: la acción solo borra en este dispositivo (ficha, notas, posición, copia local y lápida local); nunca el original de Drive ni otros dispositivos. Los avisos salen de `ui/BookRemovalText` | BookRemovalTextTest (JVM); LibraryHomeUxDeviceTest.contextualActionsDistinguishDownloadGlobalDeletionAndLocalRemoval | Implementado; JVM local en verde; CI pendiente |
| «Continuar leyendo» y «Leer» ignoraban libros leídos sin descargar (14/12/2026, mejora UX 1) | `RecentReading`: último libro abierto, descargado o legible bajo demanda (biblioteca conectada o copia temporal válida, misma regla que `ReaderRouter`); se salta el que se está quitando del dispositivo y los PDF históricos. Consulta `recentlyOpened` con LIMIT 50: ni la tarjeta ni el botón Leer cargan el catálogo (antes Leer usaba `booksAll()`). Tarjeta ≥ 11 sp | RecentReadingTest (JVM), LargeLibraryStartupDeviceTest (instrumentada) | Implementado; verificado localmente (JVM 4/4; emulador Pixel_6 API 34: LargeLibraryStartup, CompactLibraryHome y LibraryHomeUx 15/15; tarjeta y botón Leer con libro descargado). Caso sin descargar con Drive real: pendiente en teléfono |
| Pantalla principal limpia (14/12/2026, petición del propietario) | Las acciones de configuración salen de la biblioteca a Ajustes: análisis de lectura y Organizar (sección «Lectura y organización»), «Catalogar toda la biblioteca» (IA) y «Recuperar archivos ausentes» (Biblioteca). Las dos últimas abren la biblioteca con `LibraryShortcuts` y siguen mostrando allí cola, progreso y resultados. La biblioteca ya no calcula los originales ausentes en cada `onResume` ni tras cada lista; «Catalogar toda» cuenta libros con `COUNT(*)` en vez de `booksAll()` | LibraryHomeUxDeviceTest.compactHeaderKeepsImportAndViewSwitcherAccessible (ids retirados), LibraryIndexDeviceTest (cálculo de ausentes) | Implementado; pruebas en emulador indicadas en la PR. Prueba física pendiente |
| Mejoras de usabilidad (14/12/2026, lista acordada en `docs/ui-ux/mejoras-usabilidad-20261214.md`) | Botón de descarga por libro no local en las tres vistas (`BookAdapter.onDownload` → `startBookBatch(DOWNLOAD, listOf(book))`, oculto para PDF y si alguna variante es local); «Leer»/«Descargar» juntos en la ficha; buscador compacto (`searchCompact` oculta acciones rápidas, pestañas y estados mientras hay foco o texto); pestañas `libraryScope` «En mi móvil | Toda la biblioteca»; filtros activos visibles y retirables (`LibrarySearch.Filters.active/without`); «En Biblioteca» → «Sin empezar»; textos sin promesas de sincronización (ADR-010); asistente en lenguaje llano; Ajustes con «Opciones avanzadas» plegadas; lector EPUB «Texto adaptable/Diseño original». Sin cambios en `BookDetailActivity` (diálogo de borrado de la PR #231) | LibraryActiveFiltersTest (JVM), LibraryHomeUxDeviceTest, BookDetailOrganizationDeviceTest (la ficha sigue cabiendo sin desplazamiento), BookDetailLaunchTest («Sin empezar»), EpubReadingJourneyDeviceTest (nuevas etiquetas), ReadingDashboardDeviceTest (abre desde Ajustes) | Implementado; pruebas en emulador indicadas en la PR. Descarga real desde Drive y prueba física pendientes |
| Icono del escritorio recortado por los bordes (11/12/2026) | Todo el dibujo de `ic_biblioteca_mark` (capa delantera, monocromo y splash de Android 12+) debe caber en la zona segura del icono adaptativo: círculo de radio 33 alrededor de (54,54) | LauncherIconSafeZoneTest (JVM) | Comprobado con renderizado del vector en círculo, squircle, cuadrado redondeado y lágrima; pendiente de ver en el teléfono |

## Mi lectura: fechas de lectura y valoración (11/12/2026)

- Lecturas = filas HISTORICAL de `reading_analytics_edits` (ahora con `started` opcional; las antiguas sin esa clave se leen igual). Valoración = fila REVIEW (`review:<sha256>`, medias estrellas 0..10 y comentario). Sin cambio de esquema Room (sigue v11); ambas viajan en la copia íntegra porque ya incluye esa tabla.
- La ficha compacta no gana altura: «Mi lectura» comparte fila con el estado y Favorito pasa a icono de 48 dp. Lo vigila `BookDetailOrganizationDeviceTest.compactBookScreenFitsViewportAndOrganizesWithoutLeavingDetails`.
- Pruebas permanentes: JVM `ReadingJournalTest` (compatibilidad del formato, validación, resumen y estado sugerido) e instrumentada `ReadingJournalDeviceTest` (valoración y lectura guardadas en Room, libro pasa a Leído, resumen en la ficha), en el flujo `android-book-detail-ui`.

## ADR-010 paso 3 — retirada del motor de sincronización (08/12/2026)
Orden del propietario (ADR-010, paso 3): se elimina el código de sincronización entre dispositivos que solo seguía desactivado por `SharedLibrary.SYNC_DISABLED`, y el propio interruptor. `SharedLibrary` queda como conexión a la carpeta de la biblioteca sobre `PcCatalogue` (catálogo de solo lectura, descargas y lectura bajo demanda verificadas por SHA-256, libros añadidos desde Android, baja solo en este dispositivo). Se retiran: estado `bia-state`, catálogo paginado y cabeceras, envíos `bia-pc-import`, historial compartido, carátulas `bia-cover-v1`, contenedores ZIP por dispositivo, canal JSON de posiciones (`ReadingPositionSafSync`), los trabajadores de WorkManager de sincronización (se siguen cancelando al arrancar) y el códec del catálogo paginado (`backup/Catalogue*`). La identidad del dispositivo pasa a `DeviceIdentity` con la misma preferencia, para conservar el nombre del catálogo propio. Nada se borra en Drive.

Cambios de comportamiento a vigilar:
- «Quitar del dispositivo» ya no usa el inventario heredado: comprueba que el libro está en el catálogo y listado con su nombre y tamaño en su carpeta de `_Libros`; si se importó aquí y aún no se ha subido, lo sube y relee antes de borrar la copia local. Si no se encuentra, conserva la copia.
- La copia de seguridad ya no intenta descargar originales que solo están en la biblioteca (con el catálogo de ~152.000 libros sería inviable); quedan anotados como originales ausentes de esa copia, como ocurría en la práctica desde ADR-010.
- La catalogación IA trabaja solo con copias locales (ADR-010 punto 5); antes intentaba la extracción heredada, que no encontraba los libros del catálogo.
- Ajustes y el asistente solo configuran la carpeta; desaparecen opciones de contenedores, dispositivos vinculados, conexiones anteriores e importación de ZIP a la biblioteca. Una conexión antigua que no era de carpeta se trata como no configurada y el asistente pide la carpeta.

Pruebas retiradas (cubrían solo el motor eliminado): SharedLibraryJourneyTest, SharedFileStoreJourneyTest, SharedPagedCatalogueDeviceTest, MetadataMigrationJourneyTest, SharedSettingsJourneyDeviceTest, StorageFolderRebuildTest (preparación de carpeta de posiciones/copia por dispositivo), CatalogueStressDeviceTest, CataloguePagesDeviceTest, CatalogueExportDeviceTest, CatalogueRestoreDeviceTest, CataloguePagesTest, CatalogueRowsTest, ReadingPositionFileCodecTest, StorageSetupPlanTest y StorageSetupOutcomeTest (pasos del asistente antiguo), y los dos viajes de OnDemandReadingJourneyTest sobre el almacén heredado. También se retiran el job `catalogue-stress-160k` y `scripts/android-catalogue-stress.sh`. Se conservan y siguen vigentes: PcCatalogueDeviceTest (añadido al gate de arranque), BookDeletionJourneyTest, el viaje ZIP de OnDemandReadingJourneyTest, TempReadingCacheTest, LibraryScaleDeviceTest, SharedWriteAccessTest, NamedFolderSetupFailureTest, SettingsBackupJourneyDeviceTest (actualizada) y BatchImportTest. Estado: implementado; compilación y pruebas pendientes de CI en la PR; prueba física con Drive real pendiente («Quitar del dispositivo» y añadir un libro desde Android).

## ADR-010 — subcarpetas por límite de 200 hijos de Drive (07/12/2026)
Medido en emulador con Google Drive real y la biblioteca real (~20.000 archivos en la raíz): el proveedor SAF de Drive devuelve 200 hijos (carpetas primero) con EXTRA_LOADING permanente; 20 consultas en 60 s nunca ampliaron el listado. `_Catalogo` (50 archivos) se lista completo. #211 (esperar a fin de carga) era insuficiente. Contrato: originales en `_Libros/NN/MM/` (64×64 por SHA-256, ≤ ~60 por carpeta a 250.000); el paquete lleva `p` (carpeta) y `n` (nombre); Android busca `_Catalogo`/`_Libros` en la primera página de la raíz y lista solo carpetas pequeñas; conexión y comprobación de acceso de solo lectura. Windows reubica la raíz plana con renombrados (misma identidad de archivo, sin copia ni borrado, nunca sobrescribe). Pruebas: test_pc_catalogue.test_relocates_flat_library_by_moving_without_copying, PcCatalogueDeviceTest.largeDriveRootIsSearchedInItsFirstPageWithoutWaitingForever y windowsProducedCatalogueIsReadWithoutConversion (original en subcarpeta). Pendiente: verificación con Drive real tras la reubicación.

## ADR-010 — listado parcial de Drive (07/12/2026)
Prueba física v0.1.302 (Samsung, biblioteca real de ~8.000 archivos): «Actualizar catálogo de Windows» informó de que no había catálogo aunque `_Catalogo` ya estaba en la nube. Causa: el proveedor de Drive devuelve primero un cursor parcial con EXTRA_LOADING y PcCatalogue lo tomaba como completo. Contrato: nunca tratar un listado con EXTRA_LOADING como completo; reintentar y, si sigue cargando, error reintentable. Prueba permanente: PcCatalogueDeviceTest.partialCloudListingIsNeverTakenAsComplete. Pendiente verificación en el teléfono.

## ADR-010 — dispositivos independientes y catálogo de Windows (07/12/2026)
Decisión del propietario: se elimina la sincronización entre dispositivos. Windows publica `_Catalogo/` (puntero con SHA en el nombre, paquetes JSON gzip de 4.000 libros, fragmentos ZIP de carátulas); Android solo lee, inserta libros remotos (`localPath` vacío), respeta bajas locales y descarga originales verificando SHA-256 y tamaño. `SharedLibrary.SYNC_DISABLED` anula programación, publicación de estado/posiciones y trabajos heredados; `sync`/`refreshCatalogue` leen el catálogo. Pruebas permanentes: PcCatalogueDeviceTest (catálogo generado por el importador real de Windows, puntero corrupto ignorado, solo paquetes nuevos, ediciones locales conservadas, original corrupto rechazado, carátulas verificadas y en caché, nada escrito en la biblioteca) y test_pc_catalogue.py (siembra sin releer originales, pocos archivos, metadatos de indice.csv, fragmentos y poda). Las pruebas del motor heredado (SharedLibraryJourneyTest, OnDemandReadingJourneyTest, SharedPagedCatalogueDeviceTest, SharedFileStoreJourneyTest, MetadataMigrationJourneyTest, SharedSettingsJourneyDeviceTest, CatalogueStressDeviceTest) activan `legacyEngineForTests` hasta su retirada (paso 3 del ADR). Pendiente: prueba física con Drive real y catálogo de ~152.000 libros.

## #194 — lectura bajo demanda (06/12/2026)
La ficha no debe deshabilitar Leer cuando existe una copia temporal válida aunque el catálogo remoto no esté disponible. La ruta temporal debe ser legible por el motor EPUB, preservar id/SHA-256 y datos Room, no marcar el libro descargado ni modificar originales. Pruebas permanentes: `TempReadingCacheTest`, `OnDemandReadingJourneyTest` (EPUB real en ruta `.bin`, recuperación, nota/posición, promoción, retirada, corrupción y ZIP). CI anterior `4464c5e` verde; nueva revisión pendiente de CI y aceptación física A/B.

## #160 — restauración visual de posición EPUB (28/11/2026)
Causa de código: showNativeChapter revelaba la superficie antes del Runnable de scroll, que podía usar un layout anterior o nulo. Mantener superficie invisible pero medible y carga opaca hasta pre-draw del capítulo, desplazar antes de revelar, cancelar guardados diferidos durante restauración y conservar locator de arranque al recrear; no tratar emisiones iniciales Readium como movimiento. Prueba permanente EpubReaderLaunchTest.firstVisibleNativeFrameIsAtSavedPositionWithoutChangingIt en gate startup: capítulo largo sintético, primer fotograma y siguientes, locator y timestamp sin movimiento al abrir/cerrar. CI y prueba física A/B pendientes. Sin cambios en SharedLibrary/Room/Drive, retención ni originales.

## #162 — clasificación individual IA
Botón al lado de categorías, misma cola y motor #142; petición individual explícita, con argumento existente evita leer/descargar original, puede añadir categorías sin borrar anteriores ni duplicar; no cambia etiquetas manuales ni argumento; resultados dudosos no añaden asignaciones. Pruebas AutoCatalogEngineTest (modo explícito, compatibilidad de cola) incluida en startup smoke y BookDetailOrganizationDeviceTest (visibilidad/compactación). CI y aceptación física IA real pendientes.

## Biblioteca compacta y clasificación individual en segundo plano (28/11/2026)
LibraryViewModeTest (migración y ciclo de tres vistas), LibraryHomeUxDeviceTest (selección/reciclaje en tres vistas, ocultar/mostrar controles) y AutoCatalogEngineTest.explicitSubmissionSurvivesCancelledScreenWaiter (la entrega a WorkManager sobrevive a cancelación de la espera UI). Sin modificar modelo de datos ni contrato del motor. Gates y prueba física pendientes.

## Cierre de incidencias

Registrar PR, SHA exacto, links de Actions, versión publicada y resultado de prueba física si aplica. Reabrir si el síntoma reaparece; reproducir primero y reforzar el test. No declarar verificado Drive real por un emulador con proveedor simulado.

## Pendiente crítico: empezar de cero

El cambio de ubicación conserva los datos locales. Un reinicio completo requiere una operación independiente, confirmada, que detenga trabajos de sincronización y backup, desvincule todos los URI/peers e historial de conexión, vacíe catálogo y datos derivados de libros sin tocar claves IA ni archivos remotos, y cree una nueva identidad/ubicación sin restauración implícita. Debe ser recuperable ante interrupción, con pruebas de dos dispositivos y respaldo previo. No implementar como borrado parcial de preferencias ni como cambio de carpeta; no hay reset destructivo en esta PR.

## #95 — diagnóstico físico v0.1.181 (26/11)
Selección de documento Drive lograda; selección/comprobación posterior falla con aviso genérico. No confundir progreso histórico inaccesible con fallo del proveedor. Prueba destino antes de migrar y diagnóstico por etapas; NamedFolderSetupFailureTest y SharedSettingsJourneyDeviceTest.returnedDocumentCannotBeAcceptedAsTree. CI y físico pendientes; no cerrar.

## #126 — carátulas y navegación (26/11)
No registrar ausencia de portada por original remoto no descargado. Miniaturas JPEG acotadas, verificadas por hash y separadas de originales, caché local persistente y recuperación A/B. Navegar desde índice listado/Room sin leer originales; hash real obligatorio antes de aceptar descargas, publicación, migración y evicción. SharedLibraryJourneyTest: localCoverCanBeLoadedAfterRemoteOnlyBookWithoutRestart, sharedThumbnailIsReusableWithoutOpeningOriginalAndRejectsCorruption, browseCatalogueDoesNotOpenOriginalStreams. CI y mediciones físicas pendientes. MOBI sin extractor; generación progresiva de carátulas históricas.

## #103 — proliferación de estados por posición (26/11)
Causa: cada guardado en modo carpeta invocaba la publicación de salida y cada cambio creaba una instantánea inmutable completa sin retención. Se agrupan cambios (30 s, salida inmediata) y se conservan tres generaciones nuevas verificadas por instalación; solo se retiran estados técnicos propios con marcador UUID v8, por URI exacta, nunca originales, carátulas, estados de otros dispositivos ni publicaciones históricas v4. Si hay errores de enumeración/reconciliación, duplicidad de secuencia, corrupción o rechazo de retirada, se preservan los archivos dudosos y queda pendiente la compactación. Pruebas permanentes SharedLibraryJourneyTest.repeatedReadingStatesAreBoundedAndRecoverAcrossDevices y simultaneousWritersConvergeAndNeverRetirePeerState (barrera entre escritores, edición offline independiente, rechazo de retirada/reintento); CI y Drive físico pendientes. No supone límite para historial preexistente ni proveedor que impida retirar.

## #131 — selección múltiple de libros
- Regresión visual: #149, HEAD 11726163, 4/4 gates (45993454514, 45993454405, 45993454423, 45993454446), integrada 7d8baffb y publicada v0.1.210. LibraryHomeUxDeviceTest.contextualSelectionReplacesNormalChromeAndRestoresIt. #148: contextualActionsDistinguishDownloadGlobalDeletionAndLocalRemoval verifica acciones contiguas, alcance accesible, color y guardia de carpeta, retirada local y cierre; CI integrada pendiente.
B12 descarga, B13 guardado, B14 retirada, B16 cancelación/fallos parciales: LibrarySelectionTest (identidad/filtrado, cancelación y errores), LibraryHomeUxDeviceTest (sombreado y reciclaje sin casillas en ambas vistas), controles de SharedLibraryJourneyTest existentes. Pruebas físicas A/B y lotes reales pendientes. B15 eliminación global recuperable pendiente: no activar uso masivo de BookDeletion.apply, que borra conocimiento. No cerrar #131 ni declarar validado hasta acreditar pruebas.

- CI inicial HEAD 2f75d05: JVM/compilación y anotaciones verdes. Startup [45829915706](https://github.com/JavierRB35/Android_EReader/actions/runs/45829915706) 39/40, lector/OCR [45829915632](https://github.com/JavierRB35/Android_EReader/actions/runs/45829915632) 93/94. Único fallo común: fixture de LibraryHomeUxDeviceTest sin LayoutManager al inflar item_book. Corregida preparación con GridLayoutManager/LinearLayoutManager y reinicio de selección entre modos; se mantienen todas las aserciones. Nueva CI pendiente; no confundir fallo de fixture con prueba funcional superada.

- CI del HEAD c00a09b1: 4/4 controles superados (quality 45832028292, anotaciones 45832028241, startup 45832028547, lector/OCR 45832028186). Integración sobre main 300329c5 resuelve exclusivamente los dos documentos solapados, conserva los cambios de #128/#129 y Windows. Revalidación del conjunto integrado pendiente. B15, prueba física A/B y publicación de #132 pendientes. Mantener publicación automática de originales importados en Dispositivo según decisión del propietario #131; prioridad física: retirada de los casi 600 libros sin perder originales o conocimiento.


## #103 — rendimiento de preparación de biblioteca grande (26/11/2026)
Reutilización de listado para candidatos existentes; enumeración raíz única por listado; verificación final independiente de SHA-256 una vez por original confirmado (sin duplicar resolve); progreso real de originales procesados/confirmados, publicación y auditoría. Prueba SharedLibraryJourneyTest.largeNamedCatalogueReusesInventoryAndAuditsEachOriginalOnce: 40 originales, máximo cuatro listados, 40 lecturas por fase, progreso y rechazo de corrupción de igual tamaño. No sustituir SHA-256 por nombre/tamaño; mantener verificación de creación y no activar conexión tras fallo. Gates y medición física de 540 archivos pendientes.


## #137 — restauración masiva en biblioteca Drive
Ajustes Recuperar una copia exige carpeta compartida; mismo flujo que Calibre, sin materializar originales permanentes del ZIP. restoreZipPublishesIntoDriveWithoutInstallingLocalOriginals conserva descarga previa, publica 15 originales, reintenta sin duplicados y restaura posición en B. SettingsBackupJourneyDeviceTest prueba requisito de conexión. Mantener recuperación de ZIP histórico y staging temporal. CI y físico pendientes.


## #136 — formatos EPUB/MOBI; PDF histórico
FormatDetectionTest.pdfIsRejectedForImportEvenWhenRenamedEpub, BookTextSourceTest.historicalPdfDoesNotUseOcrFiles, ReadingExperienceDeviceTest de persistencia EPUB/MOBI y localCoverCanBeLoadedAfterRemoteOnlyBookWithoutRestart con EPUB. Mantener pruebas de recuperación de archivos/metadatos históricos PDF, no borrar esquema. Retiradas únicamente pruebas exclusivas PDF/OCR. Gates y físico pendientes.


## #138 — aceptación física fallida v0.1.198 (26/11/2026)
Descarga individual y selección múltiple comparten sesión de inventario, verificación SHA-256 y copia local; no duplicar lectura remota. Cancelación efectiva del Job, navegación a estante local disponible incluso durante I/O del proveedor. Importación nueva verifica únicamente sus hashes; sincronización rutinaria no reaudita originales ya listados; las comprobaciones de integridad explícitas conservan SHA-256. Carátulas EPUB/MOBI EXTH 201/202, backfill independiente, sin descargas permanentes. Duplicados bibliográficos: agrupar exclusivamente par EPUB/MOBI con mismo título/autor no ambiguo, mostrar selector de formato y conservar identificadores, originales y datos; en selección múltiple central se descarga EPUB preferido; las copias locales permanecen accesibles individualmente. La búsqueda queda fuera del alcance por decisión del propietario. Pruebas: LibrarySelectionTest, BibliographicEditionsTest, MobiCoverSourceTest y SharedLibraryJourneyTest (metadata, descarga de formatos, importación incremental). Pendiente acreditar CI exacta y prueba física real con catálogo de 537 originales, cancelación y reintento, carátulas y tiempos. No borrar ni reconstruir la biblioteca.

## #143 — apertura local sin espera remota (27/11)
ReaderRouter consultaba el catálogo remoto bajo el mutex de biblioteca antes de navegar. Apertura local primero, una navegación por actividad hasta salir de RESUMED, refresco independiente y coalescido, sin mover el lector abierto. BookAdapter usa DiffUtil y payload de portada; no invalida toda la lista por cada miniatura. Pruebas EpubReaderLaunchTest.opensLocalEpubWhileRemoteRefreshIsSuspendedAndIgnoresDoubleTap y LibraryHomeUxDeviceTest.catalogueAndCoverUpdatesPreserveCardClickAndDoNotInvalidateAllRows en gate startup existente. CI pendiente, físico EPUB/MOBI A/B y posición reciente pendiente; no certificar causa física sin reproducción.


## #145 — operaciones múltiples persistentes (27/11/2026)
- SharedLibraryJourneyTest: selección de 537 libros fuera de límite WorkManager Data, rechazo de carpeta cambiada, siguiente lote no bloqueado por resultado de error; verificación de todos los originales antes de retirar, progreso/cancelación tras el primer libro y recuperación SHA-256 del resto.
- LibraryHomeUxDeviceTest: operación en cola visible, importación, navegación y búsqueda accesibles tras recreación de pantalla. Pruebas incluidas en startup smoke existente. No se simula una medición de Drive real.
- Aceptación física pendiente: 4 libros locales en dos dispositivos; medir confirmación hasta interfaz utilizable y duración total separadas; navegar/leer otro libro y cerrar/reabrir, detener lote, verificar originales remotos, notas y posiciones, guardar/descargar por lotes y probar pérdida de acceso. Sin borrado global.


## #147 — eliminación definitiva individual y múltiple (27/11/2026)
- SharedLibraryJourneyTest.permanentDeletionPublishesTombstoneBeforeDeletingExactOriginalAndCanResume: denegación del proveedor antes de baja, fallo de retirada después de publicación, reintento aunque desaparezca la ficha, colisión de nombre/tamaño con hash distinto, conservación de otro original, reconciliación del peer y rechazo de reimportación nueva. Incluida en startup smoke; CI pendiente.
- Física: importar dos EPUB de prueba (y MOBI si disponible), seleccionar uno/varios, confirmar formatos, cancelar antes de iniciar, verificar desaparición de la carpeta activa y de ambos dispositivos al sincronizar, notas/posiciones de seleccionados retiradas y resto intacto; comprobar que retirar solo del dispositivo sigue conservando original y datos. Probar pérdida de acceso y reanudación. No usar libros reales irreemplazables.

## #150 — búsqueda inteligente de biblioteca
- LibrarySearchTest: acentos, palabras reordenadas, prefijos, erratas, argumento, nombre original, relevancia, sugerencias, filtros combinados, disponibilidad, identidad y 1500 registros sintéticos. LibraryHomeUxDeviceTest.searchProjectionIncludesRelationsAndChangesWithoutOriginals: consulta Room real, relaciones, argumento actualizado y búsqueda remota sin descargar. Preservar tests de selección, navegación y sincronización. CI pendiente; física: buscar con/sin tildes, error, filtros combinados, selección y rotación, medir latencia con catálogo real sin conexión.

## #152 — cuaderno de conocimiento
- Pestañas de ancho natural desplazables, separación de notas vinculadas, fragmentos, marcadores e ideas independientes. Regresión JVM: KnowledgeBookIndexTest.distinguishesBookmarksFromNotesAndFragments. Implementado en rama WIP; CI, pruebas de UI y aceptación física pendientes. No alterar anotaciones almacenadas.

- #152 incremento 3: KnowledgeBookIndexTest.ordersNotesDeterministicallyWithoutChangingIdentity; AnnotationEditorDeviceTest.newNotebookNoteSavesAndCanBeEdited verifica ficha con origen/reflexión antes de edición real Room. CI pendiente. Borrado de marcas independientes y posición al abrir origen siguen pendientes; no declarar corregidos.

- #152 incremento 4: KnowledgeExportTest.selectedExportNeverIncludesUnselectedNotes y markdownAndTextPreserveOriginalAndReflectionSeparately, AnnotationEditorDeviceTest.newNotebookNoteSavesAndCanBeEdited ampliada con pulsación larga, contador, opciones de formato y cancelación. CI pendiente; no acreditar escritura SAF física. Head anterior a3833973 4/4 verde.

## #155 — metadatos genéricos «epub»/«Desktop» en la migración (27/11/2026)
- Causa raíz acreditada: `tools/calibre-migrator/migrator.py` en modo carpeta sin metadata.db usaba `folder.name` como título y `folder.parent.name` como autor para TODOS los archivos; nunca leía el OPF interno por archivo. 483/483 registros del ZIP real lo reproducen.
- Migrador: jerarquía por campo catálogo/OPF externo inequívoco → interno EPUB/MOBI (EXTH) → nombre de archivo; portadas (EPUB2/3, EXTH 201/202, cover.jpg externa) como miniatura JPEG ≤512 KiB sin tocar originales; sinopsis y etiquetas al manifiesto; idioma/editorial/fecha/ISBN/serie en bookExtendedMetadata e informe «No representados»; elección de formato por registro bibliográfico (varios libros por carpeta migran todos). Informe ampliado y resumen por origen. Pruebas: test_migrator (14), incluida carpeta plana idéntica al incidente, MOBI con/sin EXTH, OPF externo multi-formato, OPF ajeno rechazado, PNG con/sin Pillow, db autoritativo con huecos.
- Android: `MetadataReconciler` repara fichas existentes por SHA-256 solo si el valor local es placeholder genérico o nombre de archivo; nunca toca ediciones del usuario ni datos de lectura; convergencia idempotente A/B. `restoreJson` cuenta `booksRepaired`; sinopsis importada (provider «calibre») solo completa huecos y jamás reemplaza texto existente. `CompleteBackupArchive.read` acepta entradas `covers/<hash>` declaradas con límites y rechaza duplicadas/no declaradas; `migrateZipStore` publica las portadas del ZIP vía SharedCoverArt sin reabrir originales. `repairCatalogBatchStore` repara placeholders ya importados leyendo el original verificado una sola vez por hash (lotes 16/60 s, reanudable, con marcadores done/retry), completa etiquetas y argumentos solo si faltan y deriva la portada; se dispara tras migración, sincronización y descargas y se propaga a peers por la sincronización existente.
- Pruebas permanentes: MetadataReconciliationTest (JVM), CompleteBackupArchiveTest (portadas declaradas/ajenas/duplicadas/oversize/legado) y MetadataMigrationJourneyTest (instrumentado: ZIP migrador repara sin duplicados, conserva edición/posición/sinopsis del usuario, publica portadas, reimportación idempotente; reparación desde originales con convergencia A/B). CI pendiente de acreditar; prueba física en dos dispositivos con la biblioteca real pendiente hasta aceptación del propietario.

| #154 — tamaño de letra y coherencia editorial | Los menús setItems cerraban cada toque; conservar preferencias, posición y anotaciones; mismo índice de tema para EPUB/MOBI; OLED puro | EpubReaderLaunchTest y MobiReadingJourneyDeviceTest: cambios consecutivos de tamaño sin reabrir; mantener pruebas de apertura/posición y gestos | Implementado en #154; CI y aceptación física pendientes. |
| #154 — fuentes/licencias editoriales | Fuentes propias verificadas con OFL incluido; relación de portada y ajuste visual en tarjetas | EditorialVisualDeviceTest (fuentes/licencias, relación de portada, fitCenter y temas), startup smoke | Implementado en #154; CI y aceptación física pendientes |
| Marcadores: «Ir al texto» sobrescribe la posición | Una visita a un marcador/anotación nunca regraba la posición de lectura; ancla nativa exacta, no marcas anteriores | EpubReaderLaunchTest.visitingBookmarkJumpsToItWithoutOverwritingTheReadingPosition (startup smoke) | Implementado; prueba física pendiente |
| Proliferación de archivos bia-state | Compactar en TODA publicación correcta (también sin cambios de contenido y con errores transitorios); conservar 3 generaciones, nunca tocar peers/históricos | SharedLibraryJourneyTest.repeatedReadingStatesAreBoundedAndRecoverAcrossDevices y simultaneousWritersConvergeAndNeverRetirePeerState | Implementado; Drive físico pendiente |
| #166 — ampliación de catálogo durante scroll | Ampliar antes de consumir desplazamiento vertical de cualquier signo; cancelar coordenadas anteriores al cambio de altura y continuar el mismo gesto sin salto; mantener control manual y selección | LibraryHomeUxDeviceTest.verticalDragExpandsBothWaysWithoutMovingTheFirstBookDuringResize (startup smoke), prueba física en tres vistas/local/completa | Implementado; CI y dispositivo físico pendientes |
| ANR con 152.604 libros: originales que faltan en el hilo principal | LibraryIndex.missing y BackupRoutine.browseHashes (lectura de todos los hashes del catálogo) se ejecutan en Dispatchers.IO; el recorrido lee solo hash y ruta local. Medido en emulador (Pixel 7a API 34): con el código anterior, «no responde» durante toda la relectura (pila del hilo principal en LibraryIndex.missing) | LibraryIndexDeviceTest.missingOriginalsRunOffTheMainThread | Implementado; prueba física en teléfono pendiente |
| Primera lista lenta con 152.604 libros (23/12/2026) | Antes de la primera lista no se recorre ni se compara la tabla de libros: LibraryIndex.ensure solo mira que existan tablas, índices y disparadores; la comparación (verify) va después y en segundo plano; copias locales y libros abiertos salen de library_shelf_v1 | LibraryIndexDeviceTest.shelfFollowsDownloadsOpeningsRemovalsAndReplacements y accentCasePrefixFiltersTriggersWindowsAndRebuild | Implementado; medición en el teléfono pendiente |

## #142 — importación excepcional ChatGPT
- `ClassificationSyncDeviceTest.exceptionalPatchPreservesExistingDataAndSynchronizesOnce` y `exceptionalPatchRejectsStalePreviewAndMarksDraftForReview`: comprobación de identidad, bajas, datos manuales, repetición, conflicto de vista previa, revisión explícita, versión del JSON y propagación por SHA-256. Pruebas escritas; ejecución CI pendiente.
- Física: importar JSON privado desde Ajustes, comprobar recuentos, argumentos/etiquetas y ausencia de alteraciones de lectura; abrir segundo dispositivo y confirmar sincronización. La opción desaparece en la instalación tras aplicación; retirar de futuras versiones tras aceptar.


## #177 — Retirada local no depende de errores ajenos
- B10/B14/B16: verificar SHA-256 y tamaño de todos los seleccionados antes de borrar cualquiera; no abrir originales ajenos al lote para auditar su integridad ni exigir publicación del catálogo al retirar un original ya recuperable. En ausencia de un original, publicar el seleccionado y verificarlo de nuevo; preservar locales ante fallo. Sincronizar datos aparte, conservar notas y progreso. No relajar guardas de importación o baja global.
- Regresión: `SharedLibraryJourneyTest.localEvictionChecksOnlySelectionDespiteUnrelatedErrors` (startup smoke), junto a `batchCentralEvictionVerifiesAllBeforeRemovingAnyLocalOriginal`. CI y físico A/B pendientes. No considerar cerrada hasta APK oficial y retirada/descarga real.


## #175 — diccionario automático
- Causa de fallo inicial: `DictionaryLookup.java:24`, colisión `Map.Entry` / `DictionaryLookup.Entry`, corregida por tipo explícito en 646ddd24; cinco gates superados sobre ese HEAD.
- Contrato permanente: selección de una sola palabra en EPUB nativo/original y MOBI; panel inferior no modal, definición con fuente, sin IA; cerrar al cancelar/ampliar/salir y descartar respuestas tardías. Mantener menú nativo, notas, subrayados, gestos y posición. `DictionaryLookupTest`, `AutomaticDictionaryDeviceTest`, `AutomaticDictionaryGestureDeviceTest` incorporadas a JVM y gate Scriptura-style annotation parity. CI nuevo y prueba física pendientes; página pública Wikcionario de «rijoso» comprobada, respuesta directa de la API todavía no acreditada.

- 30/11: HEAD 3d77da6e acreditado 8/8, incluida regresión integral reintentada 46393186683 (job 141788375411) y consulta real 46393186703. Back colapsa rango sin cerrar lector; paridad API34/API36 verde. Físico pendiente. Integración con P0 #178 conserva ambas entradas; validar combinación.

## #179 — Estados de lectura
Conservar PENDING/FINISHED históricos y nuevo WANT_TO_READ, estado explícito independiente de progreso/localización/favorito; escrituras parciales de descarga, revinculación y edición impiden sobrescrituras de fichas obsoletas; reconciliación por SHA-256 y fecha por estado (desempate determinista; datos legacy sin fecha no sobrescriben). Pruebas BackupCodecTest, LibrarySearchTest, BackupRestoreInstrumentedTest (migración v7→v8 y estado), SharedLibraryJourneyTest (A/B y cambios offline), LibraryHomeUxDeviceTest (filtros y recreación), BookDetailLaunchTest (selector de ficha y persistencia). Pendiente CI, APK y aceptación física con dos dispositivos actualizados.

## #182 — Importación interoperable Windows/Android
Contrato: Windows solo escribe originales legibles sin sobrescribir y envío de metadatos temporal; Android verifica y publica recibos. Reintento sin duplicados, colisión sin pérdida, paquete antes de original no crea ficha fantasma, hash y tamaño obligatorios, protección de bajas y datos de lectura. Pruebas permanentes: test_pc_importer, EXE --self-test, SharedLibraryJourneyTest.windowsHandoffPublishesOnlyVerifiedNativeOriginalsAndConverges. Implementado WIP, CI y prueba cruzada/real pendientes. No certificar concurrencia distribuida ni aceptación física.

- #182 (cierre): SharedLibraryJourneyTest.windowsHandoffKeepsRequestUntilClassificationIsDurablyQueued y windowsProducerFixtureIsAcceptedByAndroidWithoutConversion protegen pérdida de encolado y contrato cruzado real. Los gates emulador generan fixture con productor Python. Validación del nuevo HEAD pendiente. No certificar exactly-once distribuido en SAF.

- #182 (concurrencia/repetición): descriptor tardío no puede añadir etiquetas a una ficha existente, reemplazar argumento, posición o marca de clasificación ni resucitar bajas. SharedLibraryJourneyTest.windowsHandoffPublishesOnlyVerifiedNativeOriginalsAndConverges amplía regresión. Windows PcImporterTest.test_android_original_appearing_between_scan_and_reservation_is_reused. CI del incremento pendiente.

- #182 (destinatario IA): el productor fija pcCatalogOwner y el consumidor no encola ni retira desde otro dispositivo; prueba cruzada verifica publicación B con A offline y posterior aceptación A, productor verifica identidad inmutable y reintento. CI del incremento pendiente. No prometer exclusión global de IA ajena a un envío.

- #182 (v0.1.264, físico): originales en Drive no visibles; causa física no confirmada. Reapertura de Biblioteca completa encola SharedPcImportWorker, y lectura de handoff con COLUMN_SIZE ausente verifica bytes acotados, tamaño real y hash. SharedLibraryJourneyTest.windowsProducerFixtureIsAcceptedByAndroidWithoutConversion comprueba -1, tamaño conocido discordante y corrupción. CI y prueba real pendientes.

## #155 — regresión física de carpeta plana (02/12/2026)
- Caso sintético exacto: título `epubBiblio`, autor `Desktop` o ya correcto; recuperar desde EPUB verificado por SHA-256 sin afectar ediciones, posición, originales o ID. No admitir un placeholder entrante como evidencia. `MetadataReconciliationTest.flatFolderPlaceholderWithAlreadyCorrectAuthorRepairsOnlyTitle`, `MetadataMigrationJourneyTest.repairCatalogBatchFixesExistingPlaceholdersFromOriginalsAndConverges` (ampliada), incluye listado de portada obsoleto y reutilización del derivado.
- Estado: implementado, CI pendiente. Comprobar publicación progresiva, reinicio, Drive real A/B y biblioteca de cientos de libros; no se acredita exclusión distribuida ni limpieza de duplicados históricos.

- Recuperación histórica excepcional: `MetadataMigrationJourneyTest.historicalRecoveryPacketCompletesOnlyExistingHashesThenPublishesAndRetires`: paquete de metadatos por hash, IDs históricos distintos, campos válidos/posición/etiqueta manual intactos, originales intactos, publicación y retirada del paquete, convergencia del peer. No equivale a aceptación de la biblioteca física real. Pendiente CI del HEAD final.

## #177 — retirada solicitada y guardado diferido (03/12/2026)
- La vista Dispositivo oculta las copias exactas de solicitudes REMOVE persistidas y activas; nunca borra Room ni originales Drive por ocultación. Ficha y multiselección comparten cola. Ante error de Drive, reintento durable; cancelación o selección obsoleta devuelve copias todavía existentes a la vista. La verificación SHA/tamaño de todo el lote precede al borrado físico. Progreso de comprobación y soporte foreground para lotes prolongados. Gates y aceptación física pendientes.

## Catalogación incremental y año en tarjetas (03/12/2026)
- AutoCatalogEngineTest: lote mixto, reintento sin repetir éxitos, categoría obligatoria, checkpoint por petición y avance tras 24 libros; preservación de datos manuales. EPUB: preferencia original explícito y fecha editorial, ignorar fecha de creación/modificación. Room/codec aditivos; CI y físico pendientes.

- Cobertura adicional en BackupRestoreInstrumentedTest (migración encadenada v7→v9, sync y snapshot anterior), LibraryHomeUxDeviceTest (tres layouts, año original/edición/ausente y refresco), MetadataMigrationJourneyTest (original remoto verificado, metadatos manuales, archivo ausente de fecha marcado y reintento idempotente). Pendiente evidencia CI.


## #172 — Persistencia de actividad lectora
Contrato: migración Room v7→v8 aditiva; identidad de actividad por evento estable y original por SHA-256 independiente del UUID local. Reintento idéntico no duplica, colisión revierte lote; intervalos semiabiertos. Pruebas permanentes: ReadingTimeAnalyticsTest (núcleo, primer HEAD e6ae0bb5 validado por CI) y ReadingActivityStorageDeviceTest (fixture v7 versionado, catálogo/posición preservados, reapertura, idempotencia y rollback, incluida en startup smoke). Nuevo HEAD pendiente de CI; captura, sincronización/backup, APK y aceptación física pendientes. No declarar historial disponible todavía.


## #172 — Captura de actividad EPUB/MOBI
Room v8 generado por KSP en artefacto 15316375494; CI 6d1e6b25 4/4. Contrato de captura: pantalla lectora activa y enfocada, carga/selección/diálogos excluidos, escucha solo durante callbacks TTS, reloj monotónico, límite de inactividad y hueco máximo, pausa/cierre sin cambiar posición. ReadingCaptureSessionTest (JVM); EpubReaderLaunchTest.automaticHistoryPersistsOnClosingVisibleEpubWithoutPositionChange; MobiReadingJourneyDeviceTest.automaticHistoryPersistsOnClosingVisibleMobi. Nuevo HEAD pendiente. No certificar exactitud de atención, sincronización ni prueba física.


## #172 — Reconciliación y copia del historial
HEAD anterior 3641860c 7/7 verde. Sección comprimida opcional de snapshot v2; recuento/estructura/integridad validados, unión inmutable y transaccional por evento, historial sin libro conservado. Pruebas ReadingHistoryCodecTest, SharedLibraryJourneyTest.readingHistoryConvergesAfterOfflineReadingWithoutNewFilesPerEvent, CompleteBackupRestoreInstrumentedTest.fullZipPreservesActivityWithoutCatalogueAndRestoresAdditively en CI. Nuevo HEAD pendiente. Límites de instantánea y coexistencia con clientes antiguos requieren validación/particionado antes de publicación; SAF físico A/B no acreditado.

- #172 dashboard: ReadingDashboardViewTest verifica períodos equivalentes, filtros cruzados, agregación temporal DST y ausencia de cobertura; ReadingDashboardDeviceTest comprueba acceso desde Inicio, rango y restauración al recrear. Startup smoke ampliado; CI nuevo pendiente. Exportación SAF física pendiente.

- #172 incremento independiente: ReadingHistoryBlocksTest (partición acotada, hash, deduplicación, corrupción y preservación total), ReadingPlanningTest (objetivo, plazo, escenario sin ritmo y cobertura explícita). Pruebas escritas, CI pendiente; falta conexión a transporte, backup y UI.

- #172: ReadingInsightsTest verifica cartera y cartografía con metadatos reales, unión de intervalos por dimensión, fechas observadas, filtro libro y ausencia de registro. CI pendiente sobre rama next.

- #172 SharedLibraryJourneyTest.readingHistoryConvergesAfterOfflineReadingWithoutNewFilesPerEvent: bloques técnicos separados, recuperación en tercera instalación, idempotencia y unión de actividad concurrente. CI pendiente; Drive real A/B y escala de muchos años pendientes.

- #172 ZIP particionado: CompleteBackupRestoreInstrumentedTest.fullZipPreservesActivityWithoutCatalogueAndRestoresAdditively y ReadingHistoryZipTest comprueban datos separados del JSON, identidad, restauración aditiva, falta/alteración de bloque. CI pendiente.

- #172: corrección del comparador ReadingInsights en 46380548905; se conserva la prueba que falló. UI de objetivos usa ReadingPlanningTest y ReadingForecastTest como regresiones de cálculo; UI física y CI pendientes.

- #172 ManualReadingTest (hora DST ambigua/inexistente, futuro, duplicados y duración explícita); ReadingAnalystRequestTest (alcance acotado, datos ausentes, referencias inválidas y candidatas). CI pendiente, IA real con claves del propietario solo tras APK.

- #172 ReadingReportTest valida Markdown, XLSX real (OOXML parseable, valores numéricos, strings no fórmula, desconocidos en blanco). Exportación PDF/SAF pendiente de prueba instrumental y física. No reintroduce lector PDF/OCR.

- #172: ReadingReportDeviceTest (PDF nativo multipágina, comprobación en emulador), añadido a startup smoke; prueba real pendiente de ejecutar. ReadingInsightsTest conserva prueba de ordenación fallida y verifica relaciones de catálogo.

- #172 SharedLibraryJourneyTest: cero lecturas de bloques inmutables ya verificados en reintento inmediato; cambio de tamaño invalida caché y corrupción produce error sin pérdida de eventos. CI pendiente del incremento 17.

- #172 ReadingGoalSyncTest: codec opcional, conflictos/revisión, tombstones y convergencia; migración Room v7→v9 conserva catálogo e historial. CI pendiente.

- #172 ReadingCorrectionTest: excluir/restaurar, movimiento entre fechas, modalidad corregida y preservación del evento original; CI pendiente.

- #172 ReadingBookRelationTest: identidad de relación simétrica, rechazo de autorrelación, motivo obligatorio y tombstone; CI pendiente.

- #172 ReadingPeriodicReportsTest: períodos completos semanal/mensual, año bisiesto y cambio de año. Prueba de Worker/SAF en dispositivo pendiente; no certificar ejecución exacta por Android.

- #172 SharedLibraryJourneyTest.analyticEditsConvergeAndPreserveRawHistory: dos Room independientes, mismo almacén de prueba, convergencia de objetivo/baja/relación/corrección y rechazo de edición obsoleta; prueba escrita, aún no acreditada. Drive físico pendiente.

- #172 incremento 23: causa startup 46384680737 corregida en TestStore.create sin modificar aserción original; ReadingActivityStorageDeviceTest.keysetPagesPreserveTiedTimestampsAndEveryEvent cubre paginación con empates y vista efectiva. CI pendiente.

- #172 ReadingPatternsTest: rachas observadas, media sobre días registrados, horas repetidas DST y conservación de duración en transición de 30 minutos; CI pendiente.

- #172 ReadingDimensionsTest: intersección de dimensiones, estado/formato/favorito, identidad y round-trip; CI pendiente.

- #172 HistoricalReadingTest: fecha nula, identidad, edición y tombstone; sin eventos sintéticos. CI pendiente.

- #172 AnnotationRelationTest: identidad simétrica estable, baja y ocultación reversible si falta una anotación, revisión y round-trip. CI pendiente.

- #172: ReadingDashboardDeviceTest ampliada con vista guardada/favoritos/recreación; SharedLibraryJourneyTest.analyticEditsConvergeAndPreserveRawHistory ampliada con memoria sin fecha y vínculo de anotaciones/ocultación reversible. CI pendiente.

- #172 AN-003: `ReadingPatternsTest.rollingWindowsExcludeMissingAndOutsideFilterWithoutLookAhead` protege medias móviles 7/30/90, cobertura explícita, recorte y ausencia de registros. Prueba escrita en rama next; CI pendiente.

## #172 — Exportación paginada y acceso desde Conocimiento (30/11)
- ReadingHistoryExportTest: equivalencia CSV/JSON con empates, filtros y escapes; 250.003 registros sintéticos sin colección global, cada página escrita antes de pedir otra; error de destino aborta sin siguiente consulta. ReadingActivityStorageDeviceTest.keysetPagesPreserveTiedTimestampsAndEveryEvent verifica además JSON exportado desde Room con fronteras de página.
- AnnotationEditorDeviceTest.notebookRelationsReuseCanonicalModelAndAnchorTheSelectedNote: crear desde ficha, guardar motivo, identidad común, conservar notas y releer desde menú general. La reconciliación A/B sigue cubierta por SharedLibraryJourneyTest.analyticEditsConvergeAndPreserveRawHistory.
- Implementado; CI del nuevo HEAD pendiente. No equivale a medición de memoria extremo a extremo, SAF físico, integración completa #174 ni cierre AN-001–013.

## #172 — Entorno API36 y selector de prueba (30/11)
- Artefactos de 46394046039 intento 2 y 46417050270: Launcher3 genera ANR antes del comienzo de la suite y retiene mCurrentFocus. scripts/android-emulator-ready.sh restringe recuperación a ese ANR de launcher, solo en emulador CI API36 y una vez; exige foco estable y conserva cualquier fallo posterior. test_android_emulator_ready.py verifica seis escenarios sin dispositivo. No se relajan aserciones EPUB/MOBI.
- AnnotationEditorDeviceTest limita el clic al texto de la tarjeta en RecyclerView; la búsqueda conserva el mismo texto. Causa acreditada por AmbiguousViewMatcherException de 46417050322. La prueba funcional sigue completa.
- JVM de exportación (6 pruebas) y startup de e7eaf1a2 acreditados en 46417050362/46417050579. Nuevas correcciones pendientes de CI exacta.


## #172 — Corte verificable 30/11/2026 13:53 Europe/Madrid
- Código de PR #173: `6dd69d6b3039e2358b5546b1a18ead306ec5fd27`, árbol `70bafd45c0b9dd8defc310be28004943d984953e`. Merge sintético probado `7b3ffb1d1be5adc9dc235e283023711dbe2d5d61` tiene ese mismo árbol; base main `3b23a3865c4d0a07c546f752ea6d6541efbb8ff0`. PR sigue draft; no fusionada ni publicada.
- **6/7 workflows SUCCESS; uno en curso**, todos para ese HEAD: [calidad](https://github.com/JavierRB35/Android_EReader/actions/runs/46419411693), [editor](https://github.com/JavierRB35/Android_EReader/actions/runs/46419411634), [renderizado](https://github.com/JavierRB35/Android_EReader/actions/runs/46419411648), [recorridos](https://github.com/JavierRB35/Android_EReader/actions/runs/46419411791), [startup](https://github.com/JavierRB35/Android_EReader/actions/runs/46419411907), [paridad API34/API36](https://github.com/JavierRB35/Android_EReader/actions/runs/46419411775). [Regresión completa 46419411676](https://github.com/JavierRB35/Android_EReader/actions/runs/46419411676), job 141850375798, IN_PROGRESS; último progreso visible 59/143, 0 fallos/omisiones. No confundir progreso con éxito. Se deja terminar, sin cancelar ni duplicar.
- XML descargados de Actions: JVM 70 suites, 298 casos, 297 ejecutados sin fallos/errores y 1 omitido (DictionaryLiveServiceTest, servicio externo). ReadingHistoryExportTest 6/6, ReadingPatternsTest 4/4; startup 82/82; editor 3/3; recorridos 4/4, sin omisiones en estos últimos. Logs de paridad: API34 22/22 y API36 7/7 sin fallos/omisiones. Python de preparación CI: 11/11 (seis nuevas guardas).
- API36 acredita foco estable antes de ejecutar las mismas siete pruebas. La recuperación de ANR no se activó en este run sano: esa rama está cubierta por pruebas simuladas y por el diagnóstico previo, no por una recuperación forzada en este dispositivo. Ninguna aserción funcional fue relajada.
- Avance funcional validado: exportación por páginas sin colección global (caso sintético 250.003 eventos); acceso a relaciones canónicas desde Conocimiento/ficha; incorporación de #178/P0 y #176 desde main. La rama ajena #174 continúa intacta; integración integral aún pendiente.
- **Bloqueo de cierre AN-001–013:** `EffectiveReadingHistory.between` todavía reúne el historial efectivo completo para dashboard/informes; `ReadingCaptureSession` mantiene 180.000 ms fijos para lectura visual; faltan adaptación al contenido/ritmo, avance/relectura, filtros horarios e idioma/época, exportación explícita de correcciones e integración completa #174. La CI de lo implementado no sustituye estos requisitos.
- Continuación: comprobar primero final de 46419411676 y HEAD/base exactos; si falla, inspeccionar su evidencia antes de cambiar/reintentar. Después resolver los pendientes con pruebas permanentes. Este commit solo actualiza documentación en la rama propia next, sin mover HEAD de #173 ni provocar CI redundante. A/B físico, AndroidIDE y proveedores reales siguen pendientes del propietario; ningún servicio/coste nuevo ni borrado de datos. Sin APK intermedia, firma ni aceptación inventadas.


## #172 — Medición adaptativa y cierre del diccionario (30/11/2026)
- El propietario reitera continuidad hasta publicación oficial del alcance completo. Sin publicaciones intermedias ni nuevo agente competidor. HEAD previo #173 6dd69d6: 6/7 SUCCESS; la regresión 46419411676 terminó FAILURE (142/143, cero omisiones), único fallo AutomaticDictionaryGestureDeviceTest: Atrás dejó visible el panel. La selección de borde tardó ~22 minutos pero terminó; no se canceló la ejecución.
- Corrección en rama propia: NativeSelection consume únicamente tecla Atrás cuando tiene panel, comparte cierre/limpieza de selección con OnBackPressedDispatcher y no reactiva un rango suprimido por un callback tardío del clasificador. Conserva la prueba de gesto real y añade regresión determinista de tecla/selección/callback tardío. Debe validarse en CI; no se afirma causa de plataforma definitiva.
- Estimación adaptativa local EPUB nativo/MOBI: solo texto del layout visible (máximo 16.384 caracteres por observación), unidades por palabras/ideogramas, presupuesto conservador 30–300 segundos; base orientativa 180 unidades/minuto, margen 1,75 + 15 segundos. Ajuste suavizado solo con desplazamiento cercano hacia delante, interacción reciente y tiempo acreditado continuo; descarta saltos, retrocesos, pausas, cambios de reloj y cadencias inverosímiles. No guarda texto ni lo envía; no cambia posiciones.
- Mantiene el rótulo VISUAL_ESTIMATED: no mide atención/comprensión ni prueba avance completado. Readium con maquetación original sin superficie textual nativa mantiene fallback explícito 180 segundos; adaptación en esa superficie sigue pendiente. Un cambio de layout sin interacción no puede reactivar la captura. Escucha conserva callbacks TTS y nunca aprende del texto.
- Pruebas nuevas AdaptiveReadingEstimateTest (cantidad visible, límites, aprendizaje/rechazo, Unicode), ReadingCaptureSessionTest (sin relleno retroactivo, layout inactivo, escucha), comprobación de viewport sin mutar scroll/selección en recorrido MOBI. Pruebas anteriores conservadas. Implementado, CI pendiente del nuevo HEAD.
- Pendientes de publicación: memoria acotada en agregación histórica, cobertura adaptativa Readium original, métricas avance/relectura, filtros horarios/idioma/época, exportación explícita de correcciones, integración integral #174, CI exacta y aceptación física A/B/AndroidIDE del propietario. Continuar hasta publicar APK firmada/versionada/checksum verificados; no afirmar cierre con esta unidad parcial.


## #172 — Exportación explícita de correcciones (30/11/2026)
- Unidad independiente en next mientras #173 4be5eea8 ejecuta CI. No cancelar ni duplicar ese ciclo; inspeccionar su resultado antes de avanzar la PR.
- Exportación JSON de correcciones desde el mismo selector SAF: páginas de hasta 256 ediciones, snapshot transaccional temporal antes de escribir en proveedor. Cada registro conserva identidad, revisión/escritor, acción REPLACE/EXCLUDE/RESTORE y evento original intacto; documento separado del esquema v1 de eventos.
- Incluye la corrección si el evento original o el corregido cumple período/modalidad/libro/dimensiones: permite explicar desplazamientos entre períodos sin perder evidencia. Registra filtros y límites UTC en el documento. Ausencia de original aborta con aviso de sincronización; no omite silenciosamente registros ni anuncia éxito. Sin claves ni texto de anotaciones.
- ReadingCorrectionExportTest cubre movimiento entre períodos/modalidades, exclusión/restauración, filtros, identidad/revisión, 10.003 registros por páginas, fallo de destino y falta de evidencia. ReadingActivityStorageDeviceTest comprueba consulta paginada real Room y preservación original. Implementado, todavía pendiente de CI exacta.
- La medición adaptativa y corrección Atrás ya están en #173 4be5eea818c9949b4f3efa03367b5abfdb70817f. Pendientes de alcance: agregación histórica acotada, adaptación en Readium original, avance/relectura, filtros horarios/idioma/época, integración #174 y gates. Aceptación física del propietario sin inventar. Sin publicación intermedia.


## #172 — Idioma y época declarados (30/11/2026)
- 4be5eea818c9949b4f3efa03367b5abfdb70817f acreditado **7/7 workflows SUCCESS**. Regresión completa [46424726320](https://github.com/JavierRB35/Android_EReader/actions/runs/46424726320) terminó 144/144 sin fallos/omisiones; paridad [46424726399](https://github.com/JavierRB35/Android_EReader/actions/runs/46424726399) completa API34/API36. Calidad 46424726187: 305 casos JVM, 304 ejecutados correctos y 1 omitido externo; adaptación 4/4, captura 6/6. Corrección Atrás y viewport MOBI acreditados. Este resultado no acredita automáticamente los cambios posteriores de next.
- Añadidas dimensiones opcionales idioma y época, introducidas explícitamente desde Cartografía. No se infieren de autor/título/archivo. Identidad por SHA-256, revisión/escritor, edición obsoleta rechazada y tombstone al vaciar; kind BOOK_PROFILE reutiliza ReadingAnalyticsEdit y transporte/backup ya existentes, sin nueva tabla ni migración Room.
- Proyección de catálogo incorpora el perfil compartido; filtros combinables/vistas guardadas, cartografía e informes usan los mismos valores. Desconocido sigue Sin clasificar; tiempos de obras simultáneas se unen, no se suman. No se altera BookEntity ni originales.
- Pruebas permanentes: codec/identidad/revisión/tombstone, compatibilidad de filtros anteriores, desconocidos y unión temporal por idioma; consulta real Room sin cambiar esquema; editor UI; A/B simulado en SharedLibraryJourneyTest con perfil y tombstone. Compatibilidad: clientes sin soporte BOOK_PROFILE no deben declararse capaces de procesar estas ediciones; todos los dispositivos deben actualizarse a la entrega integral antes de la aceptación A/B.
- Este commit incluye exportación de correcciones 37cbed4f. CI nueva pendiente sobre conjunto. Pendientes de alcance: agregación histórica con memoria acotada, adaptación Readium original, métricas avance/relectura, filtros horarios, integración completa Conocimiento y aceptación física/AndroidIDE del propietario. No fusionar WIP ni publicar intermedio.


## #172 — Filtros de horas locales (30/11/2026)
- Selector de horas del día, persistencia en filtros/vistas guardadas y configuración existente de informes periódicos. Hora vacía significa todas; no se permite aplicar selección vacía accidental. Los filtros exclusivamente horarios conservan obras históricas sin ficha de catálogo.
- Un único segmentador local corta intervalos en límites de hora y cambios de offset. Incluye ambas ocurrencias de una hora repetida, no inventa una hora ausente y contempla DST de 30 minutos. Los fragmentos solo existen en cálculo; no se escriben en Room ni reemplazan originales. Sesiones se siguen deduplicando por sessionId.
- Dashboard, comparativas, cartera, cartografía, diario e informes reciben el mismo recorte. Notas fechadas se filtran por su hora de creación; recuerdos históricos sin hora permanecen explícitamente desconocidos. Exportación original conserva intervalos completos cuando intersecan el ámbito horario. Exportación/corrección manual usa pertenencia por original o resultado corregido y todos los filtros; corregido el selector antiguo que solo restringía por libro.
- ReadingHourFilterTest: repetición/salto DST Madrid, media hora Lord Howe, pertenencia por período, originales intactos, reaplicación idempotente, sesiones y persistencia. Regresión UI de selección horaria tras recreación. ReadingPatterns conserva pruebas existentes con el mismo segmentador.
- CI de a69a61bb: calidad, startup, editor, renderizado, recorridos y job API36 correctos. Paridad API34 46427244638 falló antes de tests por Maven HTTP429 (Guava/JUnit/Hamcrest); reintento solicitado solo del job fallido 141877273479, mismo SHA. Regresión 46427244514 aún en curso al preparar este incremento. No cancelar ni duplicar.
- Implementación horaria pendiente de CI exacta. Restan agregación histórica acotada, adaptación Readium original, avance/relectura e integración completa con Conocimiento; aceptación física del propietario. No publicar intermedio.



## #172 — Escalabilidad del cálculo completo (30/11/2026)
- ReadingAggregateTest compara el resultado con los algoritmos de referencia y consume 250.003 eventos generados sin acumularlos. Incluye solapamientos entre libros/modalidades, horas repetidas, omitidas y media hora DST, notas, catálogo ausente y rechazo de entrada sin ordenar.
- ReadingActivityStorageDeviceTest añade snapshot SQLite real sobre 4.100 originales: páginas <=256, correcciones movidas y excluidas, sesiones distintas, máximo 250 candidatos, limpieza del temporal tras éxito y fallo, esquema 9/originales intactos.
- Estado: implementado en commit portador; pruebas todavía pendientes de CI exacta. No equivaler tiempo JVM a rendimiento de Android físico.


## #172 — Observación adaptativa de Readium (30/11/2026)
- ReadiumReadingViewportTest: acepta únicamente observaciones numéricas enteras acotadas, normaliza retorno JSON del motor y rechaza valores inválidos/desmedidos.
- ReadiumReadingViewportDeviceTest ejecuta el observador real en WebView: cambia la posición visible tras scroll; selección, DOM y scroll permanecen idénticos antes/después de observar; texto visible excesivo devuelve desconocido.
- Estado: implementado, pendiente de CI exacta. Conteo por área de línea es aproximado; no representa lectura completada ni prueba física.

## #172 — análisis lector: avance, memoria y correcciones (30/11/2026)
Contrato: eventos inmutables y evidencia de movimiento cercana solo con actividad visual acreditada y gesto observado; no fabricar avance al saltar, restaurar, retroceder o cambiar el tamaño. Migración aditiva 9→10, ausencia de evidencia = desconocido. Unión espacial y temporal de registros de distintos dispositivos; repetición solo con observaciones no simultáneas. Originales y revisiones conservados; formatos v1 legibles y v2 cuando existe evidencia. Pruebas: ReadingAdvanceTrackerTest, ReadingCaptureSessionTest, ReadingHistoryCodecTest, ReadingHistoryZipTest, ReadingHistoryExportTest, ReadingCorrectionExportTest; ReadingActivityStorageDeviceTest (migración v9, barrido y exclusión), SharedLibraryJourneyTest (v1/v2 A/B y restauración). No se acredita CI de esta unidad hasta obtener resultados sobre el SHA exacto. Prueba física A/B y rendimiento real pendientes.

- #172: `ReadingActivityStorageDeviceTest.verifiedHistoryIndexDeduplicatesAcrossBlocksAndRemovesScratch`: 8193 IDs, duplicados por bloque, páginas de consulta acotadas, detección de ID ausente, limpieza de SQLite privado. Pendiente de ejecución CI; no acredita Drive físico ni ZIP integral.

- #172: `ReadingActivityStorageDeviceTest.bulkReplayRejectsConflictAcrossPagesWithoutPartialInsert`: 521 filas, conflicto al final, rollback de todas las páginas y replay idempotente. Pendiente de CI.


- #172 integración #179: esquema 8 oficial conservado; migración 8→9 añade actividad, evidencia y ediciones. Pruebas desde v7 y v8 publicado conservan estado versionado, favoritos, posición y evidencia; pendientes CI. Esquemas previos WIP no publicados se sustituyen, no se degrada ninguna instalación oficial.

- #172 C02: `MobiReadingJourneyDeviceTest.realEditorAndHorizontalGesturePersistSeparateActivityWithoutPassiveDialogTime`: editor real pasivo/activo, foco, gesto por ventana Android y persistencia Room separada; sin avance, solapamiento ni pérdida de nota. Pendiente CI del nuevo HEAD. Antecedente cb6f7a55: regresión 161/161 y API36 7/7; journeys dependencias Maven no resueltas y API34 cancelado, no se presume gate global verde.

- #172 C02: ReadingTimeAnalyticsTest.toleratedClockSkewCannotCreditPastNextWallBoundary y ReadingCaptureSessionTest.toleratedClockSkewDoesNotOverlapAcrossModalities / backwardClockCorrectionNeverRecreditsAlreadyRecordedUtcTime cubren límites UTC y protección tras retroceso. Conservar realEditorAndHorizontalGesturePersistSeparateActivityWithoutPassiveDialogTime (falló en b2de6c98 en API34/API36), revalidar sobre nuevo HEAD. Pruebas añadidas, ejecución aún pendiente.

- #172 C02: b68cedf2 superó 7/7 gates, 162/162 global y la regresión real MOBI en API34/36. `EpubReadingJourneyDeviceTest.historyPersistsInBothEpubSurfacesAndExcludesStoppedActivity` amplía a lector EPUB real con hash válido, ambos modos, stop/resume y recreación; persistencia, no solapamiento, no avance ficticio. Pendiente CI.

- #172 C03: prueba instrumental multipageHistoryReconcilesAndConflictPreventsUnverifiedPublication (8194 eventos en A/B; bloques, unión de tiempo, conflicto, conservación, tercera Room y replay idempotente). Pendiente CI. C02 cerrado 3cbc4713, 7/7 controles.

- #172 C03: d228ca75 7/7 y 164/164, reconciliación de 8194 eventos acreditada. Ampliadas pruebas existentes de retirada seleccionada con historial offline y replay de caché tras pérdida local simulada. Pendiente CI, no declarar C03 cerrado.

- #172 C04: pagedExportStagesOnlyBoundedBlocksAndPreservesAllEvents (8195 eventos, tres bloques y corrupción de temporal). Exportación completa usa páginas Room y staging; lectura/restauración acotadas aún pendientes. CI pendiente. C03 cerrado con regresión 164/164.

- #172 C04: 55c9b411 7/7 verde, global 164/164. Staging de ZIP y replay transaccional paginado con nueva prueba stagedHistoryRestoresMultipageAndRollsBackOnLateCollision. Pendiente CI, no declarar C04 cerrado.

## #172 — C04/C05 (01/12/2026)

- C04: 2571bd5e, siete workflows verdes, XML regresión 166/166 y tres pruebas instrumentales de restauración/reemplazo/migración confirmadas; quality ZIP/codec/bloques 11/11. Drive físico pendiente.
- C05: pruebas permanentes allCalendarPeriodsAndCustomComparisonRespectLocalBoundaries y seasonalMonthProfileKeepsCoverageAcrossYearsAndExcludesUnobservedMonths. Pendiente CI del nuevo HEAD; no sustituir desconocido por cero ni extrapolar estacionalidad de cobertura insuficiente.

## #172 — C05/C06 (01/12/2026)

- C05 cerrado b3053c6e: 22/22 pruebas específicas, regresión general 166/166. API34 interacción cancelada, pendiente gate final.
- C06: ReadingDiagnosticsTest, ReadingInsightsTest.completionUsesOnlyExplicitCurrentStateStampAndRespectsFilters, ReadingActivityStorageDeviceTest.traversalRateUsesOnlyCompleteNonOverlappingEvidence; preservar desconocido, no inferir velocidad, finalizaciones ni fechas. Pendiente CI del nuevo HEAD.

## #172 — C06/C07 (01/12/2026)

- C06 cerrado 66a8fdaa: 7/7 y 167/167, reintento HTTP 429 verde.
- C07: ReadingDashboardDeviceTest.bookShortcutDoesNotOverrideSelectionAfterRecreation, ReadingDashboardViewTest.filterColumnsAdaptToAvailableWidth, ReadingActivityStorageDeviceTest.filteredExportUsesRoomSnapshotAndPreservesOriginalBoundaries. Pendiente CI; no afirmar aceptación visual tableta sin evidencia.

- #172/#182 integración: conservar guardia de importación Windows solo metadatos cuando el formato incorpora historial lector. Regresión SharedLibraryJourneyTest.windowsHandoffPublishesOnlyVerifiedNativeOriginalsAndConverges añade rechazo de eventos inyectados. CI pendiente, no acreditar hasta ejecución.

- #172 C07: recorrido chartTableDrillDownAndSavedViewSurviveNewLaunch acreditado en 47053813517 (XML 110/110); modo tablet añadido al mismo recorrido con aserciones reales de layout y PNG archivadas en startup. Pendiente ejecución tablet; no reemplaza físico.

- #172 C07: 176/176 regresión, incluidos ambos arrastres SelectionEdgeScrollDeviceTest, y 110/110 startup en ce2d1f80; tablet 1/1, captura gráfica duplicada detectada por SHA. Aserciones nuevas de visibilidad completa, frames y PNG distintos, controles secundarios compactos en tablet. CI del ajuste pendiente.

- #172 C08: regresiones voluntarias UI e histórico editado/sincronizado con tombstone y sesión manual sin duplicado preparadas en candidato dependiente C07. No acreditadas todavía.

- #172 C07 CERRADO en 7ac7ce59: 176/176, 110/110, tablet 1/1, 7/7 workflows; tres capturas distintas revisadas y gráfico/tabla visibles. C08 pruebas UI e histórico A/B incorporadas, CI pendiente. #177 conservado íntegramente en integración.

- #172 C08: `HistoricalReadingTest.recalledDatesOutsideMeasuredHorizonRemainAccessibleWithoutInventingTime` y recorrido UI de fecha 1965, cambio de filtro temporal y ausencia de minutos inventados; preparados, no ejecutados.

- #172 C08: histórico voluntario UI, sesión manual y reconciliación A/B acreditados en 675962ab (178/178, 112/112, 7/7). Nueva regresión instrumental de cinco estados y diario con nota sin minutos, y corrección de recuerdo anterior a primer evento medido, pendientes de CI.

- #172 C08 CERRADO cb0a84df: 179/179, 113/113 y 7/7, histórico 1965 y cinco estados/diario acreditados. C09 nuevas pruebas UI de edición bibliográfica y relaciones de obras/anotaciones con entradas compartidas Conocimiento-dashboard, pendiente CI.

- #172 C09 cerrado en dc981cc2 (181/181, 114/114, tablet 1/1, 7/7); nuevo recorrido C10 con objetivo opcional, semanas confirmadas, escenarios y persistencia/borrado A/B pendiente de CI.

## #172 — C10 corrección de diálogo (03/12/2026)
- HEAD 5efd1ba7: 6/7 workflows correctos; regresión 47128667934, XML 15734484119, ReadingPlannerDeviceTest línea 77: Espresso PerformException, botón Cancelar visible pero menos del 90% de su área. Corrección de producción: foco inicial en contenedor, teclado inicialmente oculto y ajuste resize; no se relajan aserciones. Hipótesis de recorte por teclado pendiente de confirmar en CI. C10 abierto, 9/12 (75%). INICIO #7385845831. Sin publicación parcial.

## #172 — integración y recuperación C10 (03/12/2026, 19:34 CET)
- C01–C09 acreditados (9/12, 75%). C10 abierto: 7af8a35b 5/7 workflows; regresión 47157715953, 181/182, falla clic Cancelar del planificador; startup 47157715968, prueba tablet ejecutada pero rechaza PNG duplicadas. No se relajan aserciones. Se sustituye el tercer botón del pie del diálogo por acción de borrado dentro del formulario desplazable con confirmación; quedan dos botones nativos Cancelar/Calcular, prueba exige visibilidad completa. Captura tablet de ventana real con PixelCopy, centrado más alto del objetivo, mismo tamaño de ventana y guardia SHA de tres PNG distintas; se comprueba resolución del emulador y se admite área de ventana sin barras del sistema. Hipótesis de recorte/duplicación pendiente de CI.
- Main 32bbe33e (6 commits nuevos) incorpora catalogación y años de publicación en Room v9, colisión con v9 preliminar analítica. Integración de dos padres: conservar schema 9 oficial intacto; fixture del antiguo v9 analítico archivado en assets de test; mantener migración oficial 8→9 y añadir 9→10 aditiva, detecta columnas existentes y crea tablas analíticas si faltan. Prueba real desde ambos esquemas v9, reapertura, años, posición, estado, favorito, historial y objetivo; cadena v7/v8→10 y codec/sync preservados. Schema 10 debe provenir de KSP del candidato validado, no fabricar hash. Revalidación C01 exigida por cambio de integración, sin invalidar acreditación histórica. No modificar main, ni borrar datos, ni publicar parcial. INICIO #7388370320; SIGUIENTE: revisar CI, verificar schema 10 auténtico, cerrar C10 cuando esté acreditado y pasar C11. Aceptación física pendiente.

## #172 — C10: diagnóstico acreditado y corrección de selector instrumental (03/12/2026)
- HEAD e2dff2e82ed1d3e87298343f8ae0a6ffa6a0a223: 6/7 workflows SUCCESS; Scriptura API36 reintento correcto, API34 preservado. Regresión general 47176401915/15761721758 XML 188/189, 1 fallo, 0 errores/omisiones. `optionalGoalUsesOnlyConfirmedWeeksAndPersistsAcrossReopening` (3.769s): Espresso NoMatchingViewException al buscar EditText con texto 300; jerarquía original muestra campo ya actualizado a 180 y ambos botones Cancelar/Calcular visibles. Causa comprobada: matcher por valor mutable se reevalúa en closeSoftKeyboard después de replaceText. No es evidencia de fallo de persistencia ni del nuevo layout. Se dota a campos de tag estable y labelFor accesible, prueba usa identidad estable y acredita explícitamente valor anterior/posterior y persistencia al reabrir. No se omite ninguna acción ni aserción. Pendiente ejecución del recorrido completo.
- Migraciones acreditadas previamente: startup 120/120 + tablet 1/1, quality 349 correctos/1 skip global, v7/v8 y ambas v9 a v10. Se incorpora esquema 10 exacto KSP (blob d7672048c01cbaa740009f6fae666781e12be2c2, SHA256 f14bfee045c1207a7f4ebf6e6104b9d855dfbb9fae52e8df1bf2851db47e620b) al candidato C10, sin activar C11 antes de cerrar C10. Se conserva C11 preparado c29e8a2d621a87c56e52482c03dd16f659908b85 y se readapta sobre nuevo padre para siguiente ejecución. INICIO #7389680937. 9/12 (75%). No publicar parcial.

## #172 — C11 preparado sobre corrección C10 (03/12/2026)
- Se conserva sin modificar el incremento c29e8a2d621a87c56e52482c03dd16f659908b85 (tres blobs exactos de ReadingPeriodicReports.kt, ReadingReportDeviceTest.kt, ReadingAnalystRequestTest.kt), reaplicado sobre 072ea0f490197878850fb3c40aee55d577cb1ae0. El esquema 10 auténtico ya está en el padre. Regresión de la ruta de producción del Worker con Room aislado: Markdown/XLSX/PDF reales, período cerrado y filtros, exclusión de texto de notas, idempotencia, token obsoleto y desactivación; referencias IA fuera de rango rechazadas. Pendiente compilar y ejecutar. Falta prueba de disparo real por WorkManager y BYOK físico. No se mueve ref ni se cierra C10 hasta acreditar recorrido planificador y controles. No publicar parcial.

## #172 — C10 CERRADO, C11 EN CURSO (03/12/2026)
- C10 acreditado en 072ea0f490197878850fb3c40aee55d577cb1ae0: 7/7 workflows SUCCESS; regresión 47185186307/15766645934 XML 189/189, 0 fallos/errores/skips, `optionalGoalUsesOnlyConfirmedWeeksAndPersistsAcrossReopening` 11.973s. Recorrido cancelar sin crear, modificar y calcular, cinco semanas confirmadas, escenarios y backtest, reapertura, baja con tombstone, preservación de eventos. Migraciones v7/v8 y ambos v9→v10 y años preservados también en regresión. Startup 47185186370/15764069216 120/120 + tablet 1/1 9.237s, tres PNG distintos (chart ecd6100f..., filters 52ae47d2..., table 5827ccc0...). Quality 47185186253/15763854031 350 casos, 349 correctos, 1 skip global, sin errores. Schema 10 auténtico ya en repo. C01–C10 cerrados, 10/12 (83,3%).
- C11 activado con las pruebas preparadas en b2abbd02f23343861ca8bd63f9264f5a15fada4f: ruta de ejecución periódica real, salidas Markdown/XLSX/PDF con datos Room aislados, referencias IA, rechazo publicación obsoleta y desactivación. Pendiente resultados del nuevo candidato; falta acreditar disparo real por WorkManager y BYOK físico. No declarar C11 cerrado ni publicar parcial. INICIO #7391402581.

## #172 — preparación de prueba real WorkManager C11 (03/12/2026)
- Candidato dependiente de 25c6649ea2d6f4401614838a1ffe08484727c982, sin mover referencia mientras se ejecuta CI. `ReadingReportDeviceTest.configuredPeriodicWorkActuallyGeneratesAndDisablesLocalReport` usa exclusivamente paquete QA, requiere configuración inicialmente desactivada, crea obra y sesión sintéticas identificadas por UUID, llama a configure real y espera salida del Worker programado (no llama a runReport), comprueba período cerrado, 11 minutos, trabajo periódico único etiquetado, privacidad, exportación local conservada tras desactivar y cancelación efectiva. Limpieza de IDs sintéticos y restauración de preferencias; no toca datos reales ni añade dependencias. Pendiente compilar y ejecutar. C11 abierto, BYOK físico pendiente.

## #172 — C11: entorno QA de la regresión general (04/12/2026)
- HEAD `2cc5de82`: 6/7 workflows correctos, global 47215042425/job 144642219706, 189/191. WorkManager no llegó a ejecutarse: guardia de paquete `.qa` rechaza el debug ordinario del workflow. Se reutiliza `-PBIBLIOTECA_QA=true` en la suite completa, sin filtro ni exclusión, igual que startup/parity. Preserva aislamiento del trabajo programado; no cambia APK de producción. Se archivan ventanas, actividades y logcat ante fallo conservando el código de salida. El segundo fallo (`SavedAnnotationModalDeviceTest` no muestra «Tu anotación») no se reproduce en Scriptura QA del mismo SHA; `UpdateRuntime` activo fuera de QA puede robar foco (#100), hipótesis aún no demostrada. No relajar aserciones ni declarar corregido el modal hasta CI. C11 abierto 10/12. INICIO #7404616882. SIGUIENTE: acreditar ejecución real WorkManager y modal, después C11/C12; no publicar parcial.

## #138 — PERF-DL-01 descarga individual (04/12/2026)
- Reincidencia física: EPUB de 1,8 MB, espera excesiva; versión y duración exactas no acreditadas.
- Causa de código: inventario fresco seguido de restauración completa de cada estado por dispositivo incluso para un único libro conocido. Dos mutex globales pueden añadir espera; no hay medición física por fase aún.
- Corrección: conservar listado y verificación de estados SHA-256, recibos y bytes; proyectar solo los metadatos del seleccionado para descarga de un libro conocido en carpeta nombrada; reconciliación global por worker existente. Baja del seleccionado, identidad ambigua, libro desconocido y modos históricos conservan reconciliación completa. No modificar originales, esquema ni infraestructura. Trazas BiaDownload sin datos bibliográficos (lock, inventario, merge, transferencia verificada, commit), progreso por fase.
- Regresiones: SharedLibraryJourneyTest.singleKnownDownloadMergesSelectedMetadataAndDefersUnrelatedChanges; permanentDeletionPublishesTombstoneBeforeDeletingExactOriginalAndCanResume ampliada para bloquear descarga desde catálogo obsoleto; conservar downloadSelectionCopiesBothFormatsOnceAndRetainsSuccessfulBooksOnFailure.
- Estado: código y pruebas escritos en rama; CI, publicación y comparación física Drive antes/después pendientes. Las pruebas sintéticas no certifican latencia Drive ni aceptación integral de #138.

## #193 — diario e integridad de importación masiva Windows (06/12/2026)
Rama WIP `feature/windows-bulk-160k-20261206`, base ddc8d06c. `test_bulk_importer`
protege EPUB/ZIP hostil, carátula dañada/ausente, balance SHA y edición distinta,
cancelación/reanudación, muerte real de proceso en cinco fases, disco lleno,
colisión sin sobrescritura, informe CSV seguro, inventario parcial y no escritura
en biblioteca real. 14 pruebas nuevas y 23 anteriores correctas localmente
(Python 3.12/Pillow 13, Linux); CI Windows y aceptación física pendientes.
No se cambia Android ni se habilita producción: catálogo 10k/16 MiB y coordinación
remota pendientes. Ver `docs/qa/WINDOWS_BULK_ACCEPTANCE.md` y auditoría asociada.

#193, incremento Android preparado: BackupManager conserva transacción/planificador
pero consulta libros, bajas, notas y versiones por identidades afectadas en lotes
SQL de 400 parámetros. Regresiones instrumentadas en la clase ya incluida en startup:
`smallImportDoesNotReadUnrelatedBooksNotesOrVersions` (3.000 ajenos, nota, versión y
posición conservadas; versión de nota existente sin libro en el paquete) y
`importOverSqlParameterLimitKeepsIdentityChecksAndRollsBackCollisions` (1.001,
idempotencia y rollback por colisión de UUID). No cambia esquema ni contrato de
sincronización. Escritas, CI pendiente. El límite 10k/16 MiB sigue sin resolver.


#193, 06/12: ensayo local completo de 200k y 6.250 paquetes acreditado en
WINDOWS_BULK_STRESS_20261206.md. f87eddd pasó startup/quality, incluidas consultas
acotadas de restauración. 1a034d8 pasó Windows y self-test EXE16/16; inspección PNG
reveló recorte por barra de tareas. Ajuste de área útil/pie preparado, nueva captura
pendiente. CataloguePagesTest 8/8 local JVM (200k, 782 páginas, truncados/corrupción,
recuentos, rangos, presupuesto de bytes, limpieza y relectura); no activado en sync.
CataloguePagesDeviceTest incluido en startup, pendiente Android real/emulador.
Modal de anotaciones: f87eddd general193/194; XML muestra foco en TextView sin modal.
Se registra duración real de gesto, demora de inyección, foco y scroll en BiaTestTap
para diagnosticar; no existe todavía corrección acreditada ni se omite la prueba.


#193, b1bde3c: siete workflows SUCCESS, incluidos transporte Android y general.
Captura Windows corregida inspeccionada; acciones/estado completos. No convertir
intermitencia anterior en corrección acreditada. Nuevo exportador preparado:
CatalogueExportDeviceTest compara cada campo con exportación legada, incluye PDF
histórico, notas sin libro, bajas de notas/libros, versiones, años, favoritos,
jerarquía y preferencias analíticas. Verifica consultas LIMIT/indexadas sin OFFSET,
1.001 libros, 32 por consulta, cancelación sin tocar ajenos y snapshot frente a escritor
concurrente. CatalogueRowsTest cubre claves/UTF8, campos privados excluidos y
conservación de registros históricos. Nuevas pruebas aún pendientes de CI.


#193, 1293364: startup 128/129. Comparación de contenido aún no ejecutada porque
la guardia de SQL incluyó `SELECT * FROM room_table_modification_log WHERE
invalidated = 1`, consulta interna de Room 2.6.1 (fuente verificada). Guardar XML
local android-exporter-1293364.zip, digest 941928d428fb9a70dac4f460901d7f6f3f7613290dd9619d04dba66a58295078.
Se excluye solo esa lectura de IDs internos; todas las 14tablas siguen obligadas a
usar LIMIT y ninguna consulta puede usar OFFSET. Cancelación y snapshot concurrente
sí pasaron. Transporte Android y quality correctos. Nueva prueba local de partición
por prefijo: una alta mantiene hashes de páginas ajenas; suite 9/9, sin activar sync.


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


## #193 — reconciliación acreditada y origen Drive/local (06/12/2026)

77d824d termina 7/7 workflows SUCCESS. General 47643173538: XML208/208, sin
fallos/errores/skip, artefacto15985805291/SHA43ce89d197fee598c16d460d4d256c33ab550a7b7fbfc03afbeb752231799d7d
verificado. Las siete pruebas CatalogueRestoreDeviceTest pasan (0,076–1,330 s),
incluido rollback con originales privados, corrupción/cancelación y repetición.
El modal antes intermitente pasa con la corrección temporal (2,847 s); no se
elimina su aserción. Evidencia compacta en android-reconciliation-77d824d.json.

El propietario facilita una raíz Drive para escritorio y el enlace a su carpeta,
con alternativa de copia local. Inspección remota únicamente de lectura: raíz con
biblioteca/ por autores/_Otros y auxiliares indice.csv.gz/indice.json.gz/HTML/ZIP.
CSV con ruta, SHA-256, bytes y metadatos: candidato a enriquecimiento verificado,
no sustituye cálculo de SHA de originales. Los datos/URLs/EPUB privados no se
incorporan al repositorio. Índice descargado sólo para inspección, fuera del repo;
no se importan ni modifican originales. Integración de este índice pendiente.

Corregido fallo de clasificación de errores: stat inicial temporalmente fallido
queda reintentable; si falla un nuevo escaneo de un archivo ya analizado, conserva
su estado acreditado y marca exploración incompleta, sin inventar modificación.
Dos pruebas sintéticas nuevas: raíz Unicode/espacios, autores/_Otros y auxiliares,
y proveedor inaccesible/reintento. Candidato Windows ahora .3; CI nueva pendiente.
Benchmark Android preparado en10489f1/1fe63e4; ejecutar base y volúmenes progresivos.


## #193 — aceptación acumulativa de envíos Windows (06/12/2026)
- Causa de riesgo: un envío de PC puede contener un SHA que otro dispositivo ya importó y editó; no es una orden para sobrescribir datos ni una restauración global. Repetir y reconciliar preservando datos previos, con bajas históricas respetadas.
- `SharedLibraryJourneyTest.windowsHandoffPublishesOnlyVerifiedNativeOriginalsAndConverges` ampliada: dos bases Room vinculadas a carpeta sintética preexistente; comparar bytes de original y miniatura previa, argumento, categoría, etiqueta, colección, nota, subrayado, marcador, versión de nota y posición en ambos antes y después de importar. Repetir un SHA existente bajo otro id, título, autor, argumento y etiqueta incompatibles, comprobar cero altas, conservación y reconciliación; se mantienen pruebas originales de corrupción, recepción previa a originales, repetición y baja histórica.
- CI pendiente para este incremento. La prueba usa el receptor actual de paquetes Windows y un SharedStore de archivos locales; no acredita el futuro receptor paginado en producción, ni SAF/Drive físico, ni importación real de 160k originales. Exigir prueba integrada final y aceptación física separada antes de desbloquear `Journal.transfer()`; no tocar biblioteca del propietario.


## #193 — cursor de reconciliación por SHA (06/12/2026)
- Fallo real: #207 run 47689834346, 147 pruebas, una fallida. XML del artefacto 16004472332 sitúa UNIQUE receipts.wire_key en CatalogueReceiptIndex.addBatch llamado desde reconcilePagedCandidate. La consulta catalogueBooks ordena por contentHash; los dos recorridos de migración/reconciliación avanzaban por id, causando repetición o salto de libros.
- Corrección: avanzar ambos cursores por contentHash. Mantener la restricción UNIQUE estricta; no ocultar el fallo deduplicando la salida.
- Regresión permanente: SharedLibraryJourneyTest.migrationAndReconciliationAdvanceByHashAcrossMultipleBookPages prueba 70 libros (más de dos lotes), IDs deliberadamente anteriores/posteriores a SHA, igualdad exacta de hashes y un recibo por original en ambas rutas. Conservar también la prueba Windows que detectó el fallo. Revalidación CI pendiente.

## #193 — importador Windows sobre biblioteca real y adopción sin descarga (07/12/2026)
- Riesgo detectado (lectura de la biblioteca real, sin escrituras): el estado monolítico Android admite ≈4.213 libros más (3.187 bytes/libro, 16 MiB·0,9). El importador no lo comprobaba; una importación masiva habría impedido publicar el catálogo. Corrección: tope previo a copiar, reanudable. Regresión: `test_capacity_guard_stops_before_exceeding_legacy_android_catalogue`.
- Ineficiencia: rehash de originales ya publicados (descarga por Drive para escritorio) y listado completo por libro. Regresiones: `test_published_original_is_trusted_without_reading_destination_bytes`, `test_metadata_is_extracted_only_for_books_that_are_sent`, `test_routine_inventory_trusts_published_receipts_without_reading_bytes`, `test_inspect_library_is_read_only_and_reports_capacity`.
- Defecto latente: el envío Windows declaraba el nombre del origen, no el instalado (colisión «(2)» u original reutilizado). Regresión: `test_handoff_declares_exact_installed_file_name`.
- Decisión del propietario (07/12/2026): los libros importados quedan en la biblioteca, no en el dispositivo; descarga sólo de 10–15. Android acepta el documento Windows con nombre exacto y tamaño conocido idéntico sin leerlo (`SharedPcImports.trustedListing`, rutas legada y paginada); queda listado, no verificado (`catalogue_hashes`, no `hashes`). Tamaño desconocido (−1) conserva la lectura completa. `SharedStore.extract` verifica SHA-256 en cada descarga.
- Pruebas: `pagedWindowsBatchWithKnownSizesListsBooksWithoutDownloadingOriginals` (0 lecturas en 40 libros/5 envíos, tamaño distinto bloquea el lote, descarga corrupta rechazada); adaptadas `windowsProducerFixtureIsAcceptedByAndroidWithoutConversion`, `pagedWindowsHandoffAddsVerifiedBookWithoutReplacingExistingData` y la prueba legada de envío Windows (tamaño distinto rechazado; descarga verifica). Las dos pruebas de 526 libros con tamaño desconocido mantienen 526 lecturas.
- Ejecutado: Python 51/51; `SharedLibraryJourneyTest` 38/38 en emulador local Pixel 7a API 34. Emulador ≠ Drive físico.

## #193 — Índice `indice.csv` opcional en el importador Windows (07/12/2026)

- Petición del propietario: asociar los libros importados al índice externo de metadatos (`indice.csv`, 152.080 filas) como opción, para evitar la clasificación por IA. Sólo existía en el candidato masivo bloqueado (`bulk_index.py`, depende de Pillow); el importador de producción nunca lo usó.
- `source_index.SourceIndex` (sin Pillow): CSV no confiable, SQLite temporal, filas válidas sólo con SHA-256 y tamaño; la metadata sólo se aplica si coinciden la huella y el tamaño verificados del EPUB (`matched`); `size_mismatch`/`ambiguous`/`not_indexed` conservan los metadatos del EPUB. El índice se vuelve a resumir tras leerlo (cambio durante la lectura = rechazo).
- El envío declara `manifest.pcIndexedHashes` (sólo coincidencias). Android `SharedPcImports.indexedHashes/classificationHashes`: valida que sean hashes propios del envío y excluye esos libros de `AutoCatalogQueue` en las rutas legada y paginada. Versiones anteriores ignoran el campo (encolan como antes).
- Pruebas: `test_optional_index_supplies_metadata_by_verified_hash_and_size`, `test_without_index_handoff_is_unchanged`, `test_index_with_incompatible_header_is_rejected`; aserciones nuevas en `windowsProducerFixtureIsAcceptedByAndroidWithoutConversion` (hash ajeno, duplicado o mal formado rechazados).
- Ejecutado: Python 55/55; con el `indice.csv` real: 152.080/152.080 filas válidas, carga 8,7 s; 20 EPUB reales importados a una carpeta temporal (no a Drive): 20/20 coincidencias. Emulador Pixel 7a API 34: `windowsProducerFixture…`, `windowsHandoffPublishes…`, `pagedWindowsBatchWithKnownSizes…`, `productionPagedSync…` 4/4. Pendiente: prueba física Windows + Drive + Android.

## ADR-010 — libros añadidos desde Android (07/12/2026)
Android sube a `_Libros/NN/MM` el original verificado (relectura SHA-256 y tamaño), sin sobrescribir (`Nombre (2).epub`, reutiliza idéntico) y publica `bia-dispositivo-v1-<id>-<seq>-<sha>.json.gz`; borra solo sus versiones anteriores tras verificar la nueva. Otro dispositivo lo lee y descarga el original de la subcarpeta. Prueba permanente: `PcCatalogueDeviceTest.booksAddedOnAndroidJoinTheLibraryAndOtherDevicesSeeThem` (emulador API 34, origen SAF sintético: 7/7). Verificado con Google Drive real (emulador API 34, carpeta de prueba `PruebaBIA`, 08/12/2026): importar desde el móvil creó `_Libros/50/31/` y `_Catalogo/`, subió y releyó el original y el catálogo del dispositivo; un segundo dispositivo (datos de la app borrados, nuevo id) leyó el libro y lo descargó verificando SHA-256. Esa prueba detectó que «Biblioteca completa» exigía un catálogo de Windows; corregido en `BackupRoutine.browseHashes`. Pendiente: teléfono físico.

## ADR-010 — catálogos de dispositivo en `_Catalogo/_Dispositivos` (08/12/2026)

`_Catalogo` de la biblioteca real tiene 199 archivos de Windows (3 punteros, 39+2 paquetes, 155 fragmentos de carátulas) y Drive en Android lista solo 200 hijos por carpeta: un archivo de dispositivo más podía dejar oculto un puntero o paquete. Android escribe ahora `bia-dispositivo-v1-*` en `_Catalogo/_Dispositivos`, sigue leyendo los antiguos de `_Catalogo` y sustituye los propios antiguos al publicar. Prueba permanente: `PcCatalogueDeviceTest.booksAddedOnAndroidJoinTheLibraryAndOtherDevicesSeeThem` (archivo propio antiguo sustituido, nada nuevo en la raíz, archivo antiguo de otro dispositivo leído). Pendiente: Drive real y teléfono físico.

## ADR-010 — índice local antiguo sin tablas `own`/`covers` y año del catálogo (08/12/2026)

v0.1.309 añadió las tablas `own` y `covers` a `pc_catalogue_v2.db` sin subir su versión: en los móviles que ya tenían el índice (v0.1.307/308) toda carátula fallaba (`readCover` lanzaba y se tragaba la excepción) y la subida de libros añadidos en Android también. Corregido con el esquema 2 (`CREATE TABLE IF NOT EXISTS` en `onUpgrade`). Además Android ignoraba `x` de los paquetes: ahora toma «año de publicación» o, si falta, «fecha de publicación» como `publicationYear` (no pisa un año ya conocido) y la subida a esquema 2 vuelve a aplicar una vez los paquetes de Windows para completar los libros ya existentes. Prueba permanente: `PcCatalogueDeviceTest.indexFromBeforeAddedBooksIsUpgradedAndYearsAreFilledIn`. Detectado en el teléfono físico del propietario (sin carátulas ni año tras cargar 152.604 libros). Pendiente: comprobación en ese teléfono.

## Enviar a Kindle por correo (08/12/2026)

Nueva función, no corrección. Envío mediante la aplicación de correo del usuario (`ACTION_SEND` con selector `mailto:` y adjunto por `KindleFileProvider`, que expone solo `cache/kindle-outbox/`), sin SMTP, contraseñas ni OAuth (directriz 20/11/2026). El original se obtiene igual que «Leer» (`TempReadingCache.resolve`/`fetch`, verificado por SHA-256) y se copia a la bandeja comprobando la longitud; no toca Room, `localPath`, Drive ni el esquema. Pruebas permanentes JVM: `KindleRulesTest` (dirección @kindle.com, nombre suelto, rechazo de @free.kindle.com y de otros dominios, remitente distinto del Kindle, límites 25/50 MB, nombre de adjunto) y `KindleTestBookTest` (EPUB de prueba con `mimetype` primero y sin comprimir, OPF con `dcterms:modified` y nav). Pendiente: prueba física con un Kindle real (llegada del libro de prueba y de un libro de la biblioteca, apps Gmail/Outlook).

## Año, géneros y series del índice; orden por año/serie y filtro por época (08/12/2026)

Room v11 (`series`, `seriesIndex`; migración 10→11 solo añade columnas; copia de seguridad y reconciliación las incluyen). `PcCatalogue` lee `serie`/`número de serie` de `x` y deriva géneros de las etiquetas del índice con la lista fija `CatalogueGenres` (separa compuestas como «Novela, Drama»; el resto sigue como etiqueta). Índice local esquema 3: vuelve a aplicar una vez los paquetes de Windows y solo completa lo que falta (año, serie, géneros) sin duplicar vínculos. `LibraryIndex` conserva `library_search_v1` (no se reconstruye el texto), añade el FTS `library_series_v1` para buscar por serie y amplía `library_rank_v1` en su sitio con las claves `ya`/`yd`/`sk,ser,si` (índices NOCASE) para ordenar 152.000 libros sin ordenación completa; disparadores renombrados `_bi2`/`_bu2`/`_bd2`; filtro por época en SQL y en memoria. `LibraryIndexDeviceTest.upgradeFromV1KeepsTheTextIndexAndAddsYearAndSeries` falla si se reconstruye el texto. Escala en emulador (160.000 libros): actualización desde v1 64–72 s una sola vez; ventanas por año/serie/época 1–2,5 s en frío y decenas de ms en caliente. Pruebas permanentes: `LibrarySearchTest.yearSeriesSortsAndPeriodFilter`, `LibraryIndexDeviceTest.yearAndSeriesSortsPeriodFilterAndSeriesSearch`, `LibraryIndexDeviceTest.upgradeFromV1KeepsTheTextIndexAndAddsYearAndSeries`, `PcCatalogueDeviceTest.indexFromBeforeAddedBooksIsUpgradedAndYearsAreFilledIn` (géneros, serie, sin duplicar en una segunda lectura). Pendiente: teléfono físico con 152.604 libros (duración de la relectura y de la reconstrucción del índice de búsqueda).

## Fallo pasajero de Drive al abrir un paquete del catálogo (08/12/2026)

Teléfono real con v0.1.326: la relectura se detenía con «Catálogo no actualizado: tnh: Cello error 2» (error interno de Google Drive al abrir un archivo listado). `PcCatalogue.refresh` reintenta cada paquete hasta 3 veces (3 s, 10 s, 30 s), volviendo a listar `_Catalogo` antes de cada intento; si persiste, el aviso indica el paquete y que la lectura se reanuda (los paquetes aplicados se conservan en `applied`). Prueba: `PcCatalogueDeviceTest.packDriveFailsToOpenIsRetriedAndProgressIsKept`. Pendiente de validación física en el teléfono.

## Diccionario automático: Atrás no cierra el panel (rescatado de PR #200, 08/12/2026)

Fallo intermitente observado en CI el 06/12 (run 47649370038, 211/212): `AutomaticDictionaryGestureDeviceTest.longPressShowsPanelAndBackDismissesItWithoutLosingNativeSelectionActions` deja el panel abierto tras Atrás. Ruta susceptible: Atrás llega a la ventana o a la barra de selección nativa antes del `OnKeyListener` del `TextView`. Corrección (antes 88b046d/8eedbc1 en la PR #200, que mezclaba el catálogo por páginas retirado por ADR-010): la ventana de la Activity intercepta Atrás solo si hay un panel de diccionario nativo visible, y restaura su callback al separar las vistas. Prueba permanente: `AutomaticDictionaryGestureDeviceTest` (dispatch de ventana, reselección y restauración del callback; aserciones originales intactas). Pendiente: comprobación en el teléfono del propietario.

## Enviar a Kindle: «Ninguna aplicación puede realizar esta acción» (08/12/2026)

En el teléfono del propietario (Samsung, Android 14, v0.1.332) el paso 4 del asistente abría el selector del sistema vacío: `Intent.createChooser` de un `ACTION_SEND` con `selector` `mailto:` no lista ninguna app en ese selector. Corregido: se buscan las apps que abren `mailto:` y a cada una se le dirige un `ACTION_SEND` explícito (`setPackage`) con el primer tipo que acepte (`application/epub+zip`, `application/octet-stream`, `*/*`); una sola app se abre directamente y varias van al selector con `EXTRA_INITIAL_INTENTS`. Prueba JVM: `KindleRulesTest.attachmentIsOfferedAsEpubFirstThenAsAnyFile`. La resolución de intents depende de las apps instaladas: requiere validación física (pendiente en el teléfono del propietario).
## Pruebas instrumentadas de Android 16 sin foco en CI (08/12/2026)

Fallos del job «EPUB and MOBI saved note taps on Android 16 (API 36)» en 48046976061, 48073858652 y 48088370622 (main 8cb6422): seis pruebas EPUB/MOBI con `RootViewWithoutFocusException` o «must be focused», y a veces el preflight se detenía con «Unexpected ANR» antes de empezar. Causa: no es código de la app. Mientras el repositorio fue privado, GitHub asigna máquinas de 2 vCPU y 7 GB (los runs fallidos compilan en 4–6 min frente a ~2,5 min); con 2 vCPU el propio sistema del emulador API 36 da ANR al arrancar (`com.android.systemui` «failed to complete startup», `com.android.phone` por `SIM_STATE_CHANGED`, `system` por el despachador de entrada) y ese diálogo retiene el foco. Reproducido limitando el runner a 2 vCPU/7 GB (`systemctl set-property ... AllowedCPUs=0-1 MemoryMax=7G`): 3 de 4 fallos con el preflight anterior; 4 de 4 en verde con el nuevo (run 48113204413, dos recuperaciones de System UI). Reducir la memoria de Gradle y del emulador no lo evitaba.

- `scripts/android-emulator-ready.sh`: exige 20 s de foco estable del launcher (antes 7) y, solo antes de las pruebas, recupera una vez por paquete los ANR de arranque de `com.android.launcher3` (como antes), `com.android.systemui`, `com.android.phone` y `system` (cierra el diálogo con `CLOSE_SYSTEM_DIALOGS`, sin matar procesos). Cualquier otro ANR, incluida la app, o la repetición de uno ya recuperado, sigue siendo un fallo y muestra el ANR en el log. `scripts/test_android_emulator_ready.py`: 9 casos con adb simulado.
- `scripts/android-reader-parity.sh`: traza de la ventana enfocada durante la suite y evidencia de ANR impresas en el log (los artefactos no siempre se pueden descargar).
- `AutomaticDictionaryGestureDeviceTest`: la traza mostró que el launcher o la actividad anterior conservan el foco un instante tras lanzar `MainActivity`; Atrás iba a otra ventana (2 de 3 runs en API 34). Las dos pruebas esperan el foco de la ventana del lector antes del gesto y de Atrás, como hace `pressBack` de Espresso. Ninguna aserción se relaja.

## Diccionario automático: la selección tardía de Android reabre el panel tras Atrás (13/12/2026)

Causa real del fallo intermitente de `AutomaticDictionaryGestureDeviceTest.longPressShowsPanelAndBackDismissesItWithoutLosingNativeSelectionActions` (PR #227, head 659acfc, run 48885726829, 2 de 2; pasó en f665261). No es el aviso de actualización: CI compila con `-PBIBLIOTECA_QA=true` y `UpdateRuntime` no se inicia (paquete `.qa` en el logcat). Android termina la selección de forma asíncrona: cuando el `TextClassifier` responde o agota su tiempo (200–500 ms), `SelectionActionModeHelper.startActionMode` vuelve a aplicar el rango original con `Selection.setSelection` y abre la barra. Si Atrás llega antes (el logcat de CI muestra el registro de la barra unos 40 ms después de levantar el dedo, solo en los runs fallidos), Atrás cerraba la palabra, el rango reaparecía y el `onPreDraw` volvía a mostrar el panel; en el emulador local la palabra reaparece incluso sin llegar a crearse la barra. Corrección: tras cerrar con Atrás, hasta el siguiente toque o tecla en la ventana del lector, `NativeSelection` contrae cualquier selección que reaparezca y rechaza la barra tardía (`onCreateActionMode` devuelve false). Prueba permanente determinista: `AutomaticDictionaryGestureDeviceTest.backBeforeTheDelayedSelectionToolbarKeepsTheDictionaryDismissed` (clasificador lento que fuerza la barra tardía; fallaba sin la corrección). Verificado localmente (emulador API 34 Pixel_7a, build QA): `AutomaticDictionaryGestureDeviceTest` + `AutomaticDictionaryDeviceTest` 5 de 5 ejecuciones (6/6 cada una); conjunto de paridad de notas/selección 21/21; `ReadingJournalDeviceTest` + `BookDetailOrganizationDeviceTest` (900x1900) 2 de 2 (3/3). Ninguna aserción relajada. Pendiente: CI del PR y comprobación en el teléfono del propietario.

## Estrellas de «Mi lectura» en las fichas de la Biblioteca (13/12/2026)

Nueva función, no corrección. La línea de datos de la ficha (año, ★ de favorito, «No descargado», serie) añade tras el año la valoración en estrellas (`★★★★½`, sin huecos) solo si la obra está valorada; la lectura accesible dice «valoración 4,5 de 5». Se busca por `contentHash` del libro y, si no, de sus otras ediciones agrupadas. Rendimiento: las valoraciones se leen aparte (`LibraryRatings.load`, solo `kind = 'REVIEW'`, paginado, fuera del hilo principal) en `onResume`; no se añaden columnas, uniones ni trabajo a `loadCatalog`/`LibraryIndex`. Un cambio de valoración notifica con payload `book_rating` solo las posiciones afectadas, sin `notifyDataSetChanged` ni recarga de carátula.

Pruebas permanentes: `LibraryRatingsTest` (JVM: glifos, filas borradas/vacías/corruptas excluidas, paginación de 1.201 reseñas) y `LibraryHomeUxDeviceTest.cardsShowReadingJournalStarsOnlyWhenRatedInEveryView` (las tres vistas, edición alternativa, borrado con una sola actualización por payload).

## Tab A9+ con 152.604 libros: «no responde» al leer el catálogo y cierre al pulsar «Filtros» (14/12/2026)
Primera conexión física de una tablet Samsung Tab A9+ (Android 16) a la biblioteca de Drive. La selección de carpeta de Drive no aparecía hasta actualizar la app de Google Drive (2.26.077 → 2.26.492); tras actualizarla, el selector de árbol ofrece Drive y la conexión lee el catálogo completo.
- ANR: `MainActivity.catalogChanges` registraba y retiraba el observador de Room en el hilo principal; al detenerse la biblioteca durante la importación del catálogo, `removeObserver` esperó 10 s la conexión ocupada por la transacción. Corrección: `RoomChanges.of(...)` con `flowOn(Dispatchers.IO)`. Prueba: `RoomChangesDeviceTest` (sin la corrección falla con 15 s de bloqueo; con ella pasa).
- Cierre: `showSearchFilters` llamaba a `LibraryIndex.names(db)` en el hilo principal en la vista completa grande (`IllegalStateException` de Room). Corrección: carga en IO y reapertura del diálogo. Prueba: `LargeLibraryStartupDeviceTest.filtersOfLargeCompleteViewOpenWithoutReadingTheDatabaseOnTheMainThread` (sin la corrección reproduce la excepción).
- Petición del propietario: `ScreenAwake` mantiene la pantalla encendida mientras una pantalla de la app está en primer plano (interruptor en Ajustes, activado por defecto). Prueba: `ScreenAwakeDeviceTest`.
Estado: Implementado; verificado en emulador; pendiente comprobar en la tablet tras publicar.
- 14/12/2026, petición del propietario tras probar la tableta: la pestaña `library_scope_device` pasa de «En mi móvil» a «En mi dispositivo». Solo texto; ninguna prueba depende de él.

## 15/12/2026 · Catálogos de otros dispositivos sin leer y fichas ausentes (informe 0.1.370)
- Causa comprobada en el código: en `PcCatalogue.refresh`, un fallo al abrir o aplicar el catálogo de otro dispositivo se silenciaba (`catch { complete = false }`), sin reintento ni aviso. Ajustes mostraba igualmente «Catálogo actualizado… 0 nuevos». Además, si `_Dispositivos` no aparecía en el listado, el índice borraba las entradas ya leídas de todos los dispositivos.
- Corrección: `readDevices` reintenta tres veces volviendo a listar la carpeta. Informa de la fase («abrir» o «aplicar») y de la clase de la excepción en `Outcome.devices` y en el estado. Conserva lo ya leído y solo olvida el archivo anterior de un dispositivo cuando el nuevo de ese mismo dispositivo se ha leído (tabla `device_files`, índice local esquema 4). Ajustes muestra el resultado en un diálogo (`CatalogueRefreshText`).
- Metadatos (caso Yesteryear): la entrada de un libro añadido en Android se serializaba al subirlo y no se actualizaba nunca. Ahora `refreshOwnEntries` rellena los campos vacíos de sinopsis y etiquetas desde el OPF del original local y vuelve a publicar solo el archivo de este dispositivo. `apply` completa la sinopsis y las etiquetas únicamente si están vacías.
- Diagnóstico de solo lectura (`PcCatalogue.diagnose`, Ajustes → «Diagnóstico del catálogo»). Recuperación explícita (`recoverMissing`): vuelve a leer solo las fuentes que contienen las fichas ausentes. Los libros quitados solo vuelven si se marcan.
- Pruebas permanentes:
  - `PcCatalogueDeviceTest.deviceCatalogueAddedLaterIsReadOnceEvenWithTheWindowsPointerUnchanged`
  - `deviceCatalogueFailuresAreRetriedReportedAndNeverLoseBooksAlreadyRead` (apertura fallida, archivo dañado, carpeta oculta)
  - `diagnosisExplainsMissingRecordsAndRecoveryRespectsRemovedBooks` (200 elementos, ficha perdida, borrado voluntario)
  - `publishedEntriesGainMetadataAddedLaterAndOtherDevicesFillOnlyEmptyFields`
  - `CatalogueRefreshTextTest`
- Estado: Implementado; verificado en el emulador (Pixel 7a API 34, CI sintético). La causa en el teléfono queda pendiente del diagnóstico físico; véase `docs/qa/DIAGNOSTICO_0.1.370_CATALOGOS.md`.

## 22/12/2026 · Diccionario automático: formas sin significado
- Causa: `DictionaryLookup` mostraba solo la ficha literal del Wikcionario; en «arracimados» esta remite a «arracimado» y después a «arracimar». Además, el límite de tres acepciones ocultaba la forma verbal de palabras como «vino».
- Corrección: `DictionaryLookup.resolve` sigue la remisión (máximo tres saltos y dos palabras base) hasta una ficha con significado. Si no puede leer la palabra base, conserva el texto literal. El panel indica «Viene de: …» y enlaza a la ficha mostrada.
- Pruebas permanentes: `DictionaryLookupTest` (JVM) y `DictionaryLiveServiceTest.inflectedFormsReachTheMeaningOfTheirBaseWord` (Wikcionario real, solo en su flujo de CI).
- Límite conocido: las palabras sin ficha propia en el Wikcionario siguen sin definición. Comprobación en el teléfono pendiente.
## 26/12/2026 · Lector: la voz dejaba la línea que suena bajo la barra superior
- Causa: `SpokenPassage.word` solo descontaba la barra inferior. Con los controles visibles, al avanzar sola, la página colocaba la línea en el borde superior del texto, que queda debajo de la barra.
- Corrección: se descuentan las dos barras (EPUB y MOBI), y una línea tapada por la barra superior se trae a la vista.
- Prueba permanente: `SpokenPassageDeviceTest`. Sin la corrección fallan 2 de 4; con ella pasan las 4 (emulador API 34).
- En la misma revisión, sin prueba propia (aspecto visual, vistos en el emulador): margen del campo «Buscar en el libro», colores del interruptor de los botones de volumen y separación entre «Marcador» y «Nota» en MOBI.
- Al principio de un capítulo no hay página por encima: mientras se ven los controles, el texto se dibuja más abajo (`clearTopBar`, solo `translationY`; ni layout ni desplazamiento). Comprobación en el teléfono pendiente.
- Revisión de `clearTopBar` en el emulador: al llegar desde el índice la página está desplazada lo que mide el margen superior, y el título seguía tapado; al empezar la voz, el texto saltaba; y al arrastrar con los controles visibles la página volvía al principio, porque se movía la vista que mide el dedo. Ahora se baja el texto, no el contenedor, y la primera línea queda justo bajo la barra en los dos casos. Pruebas permanentes en `SpokenPassageDeviceTest` (cuatro nuevas; las cuatro fallaban antes de cada corrección).

## Lectura continua entre capítulos (27/12/2026)

- Contrato: el final de un capítulo corre hacia el siguiente en los tres lectores, con el título del que empieza; volver hacia atrás entra por el final del anterior. Deslizar de lado abre el capítulo contiguo por su principio.
- Contrato: añadir o quitar capítulos por encima no mueve las líneas en pantalla, y abrir un libro sin leer no cambia la posición guardada.
- Prueba permanente: `ContinuousChaptersDeviceTest` (gestos reales y, en «Diseño original», comprobación de que las dos páginas se dibujan), `ChapterFlowTest`, `ColumnLinesTest`, `ChapterBreakTest`, `MobiBlocksTest`. `EpubReaderLaunchTest` mide ahora las posiciones dentro del capítulo, porque el desplazamiento es común.

## 30/12/2026 · «Filtros» tardaba o parecía no responder
- Causa: la corrección del 14/12 sacó la lectura del hilo principal, pero el diálogo solo se abría al terminar, sin ninguna señal, y las pulsaciones intermedias se descartaban. Los nombres se olvidaban con cada recarga de la lista.
- Contrato: la primera pulsación abre el diálogo siempre, aunque la base de datos esté ocupada; aplicar antes de que lleguen los nombres conserva los filtros puestos; dos pulsaciones no abren dos diálogos; aplicar un filtro no obliga a leer los nombres otra vez.
- Pruebas permanentes (CI de arranque): `LargeLibraryStartupDeviceTest.filtersOfLargeCompleteViewOpenWithoutReadingTheDatabaseOnTheMainThread` y `filtersAreOnScreenBeforeTheirNamesAreReadAndKeepWhatWasSet`; `LibraryIndexDeviceTest` comprueba que los filtros por género, etiqueta y colección dan los mismos libros en todos los órdenes.
- Comprobación en el teléfono pendiente.
