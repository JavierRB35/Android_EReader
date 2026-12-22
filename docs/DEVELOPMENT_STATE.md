# Revisión de UX para la 1.0: bloqueantes (22/12/2026)

- Petición del propietario: revisión crítica de experiencia de uso (en paralelo a la de rendimiento) antes de la versión 1.0. Rama `claude/project-thread-86jxff` (PR #247, borrador). Hallazgos completos con capturas en el informe del hilo; aquí, los tres bloqueantes arreglados.
- **Lector EPUB colgado en «Preparando el texto adaptable…».** Causa demostrada con registros temporales (ya retirados): `showNativeChapter` espera el layout en un `OnPreDrawListener`, pero si el capítulo nuevo mide lo mismo que el anterior `setText` no pide layout y solo invalida; con el `TextView` ya invalidado bajo la superficie `INVISIBLE` (ocurre al tocar la página antes de deslizar) esa invalidación no programa ningún fotograma, y `nativeScroll.invalidate()` tampoco. El listener no se llamaba hasta que otro suceso (p. ej. Atrás) forzaba un fotograma. No depende de la rapidez del gesto: también falla con 1,5 s entre toque y deslizamiento. Arreglo en `showNativeChapter`: `nativeText.requestLayout()` + `loading.invalidate()` tras registrar el listener, y `loading.postInvalidateOnAnimation()` mientras siga esperando. Sin cambios en `NativeEpubText.load` ni en los gestos.
- **Biblioteca: tras buscar desaparecían pestañas y filtros y Atrás cerraba la app.** `leaveSearch`/`searchBack`/`renderNavigationForKeyboard` en `MainActivity` y `stateAlwaysHidden` en el manifiesto (el teclado reaparecía al volver de Ajustes si se había salido con él abierto y texto escrito).
- **Ficha: «Leer» fuera de la pantalla en móviles pequeños.** «Leer» y «Descargar» fijos bajo el contenido desplazable.
- Pruebas realmente ejecutadas (emulador UX_Review_P6, Pixel 6, API 34, variante QA): cuelgue del lector antes 16/24 intentos atascados; después 0/24 (vertical), 0/20 («páginas»), 0/20 (dos deslizamientos seguidos) y 0/10 (giro durante la carga; en 9 de esos 10 el lector estaba en el último capítulo, así que esa tanda prueba poco). Nueva `EpubReaderLaunchTest.sameHeightChapterIsRevealedEvenWhenTheHiddenTextCannotScheduleAFrame`: falla sin el arreglo y pasa con él. En verde: `EpubReaderLaunchTest` 7/7 (con el tema de lectura por defecto; con el tema Sepia que tenía el emulador fallan 2 casos previos que comprueban el color de selección del tema oscuro), `EpubOpeningTest` 1/1, `EpubAnnotationMarksDeviceTest` 11/11, `EpubReadingJourneyDeviceTest` 2/2, `ReadiumMarkedTapDeviceTest` 2/2, `ReadiumNativeNoteBridgeDeviceTest` 3/3, `ReadiumReadingViewportDeviceTest` 1/1, `LibraryHomeUxDeviceTest` 13/13, `CompactLibraryHomeDeviceTest` 1/1, `BookDetailLaunchTest` 2/2, `BookDetailOrganizationDeviceTest` 4/4 (900×1900).
- **Pendiente:** CI sobre el HEAD de la PR, suite JVM (no ejecutada en esta sesión), prueba física en el teléfono, fusión y publicación. Siguen abiertos el resto de hallazgos de la revisión (entre ellos «Cambiar a páginas» sin efecto perceptible).

# Registro semanal de libros añadidos por el servicio (22/12/2026)

- Petición del propietario: ver en la biblioteca un registro de los libros que añade cada semana el servicio activo. Se entiende por servicio el agente actualizador que publica su catálogo en `_Catalogo/_Dispositivos` como dispositivo `78f72` (ver `docs/qa/DIAGNOSTICO_0.1.370_CATALOGOS.md`). Rama `claude/project-thread-ew3mko`.
- Implementado (CI y prueba en teléfono pendientes; sin compilación local, la nube no tiene el SDK de Android):
  - `sync/PcCatalogue`: tabla `arrivals(hash, device, at)` en el índice local (esquema 5). `apply` anota las fichas nuevas que llegan de un catálogo de otro dispositivo, con el dispositivo de origen y el momento de la primera lectura; nunca las de Windows ni las propias. Al actualizar el índice se incorporan los libros de otros dispositivos ya leídos (`at` = 0: se usa `addedAt` de la ficha). Room no cambia de versión.
  - `ui/LibraryArrivals` (agrupación por semana de lunes a domingo y textos) y `ui/LibraryArrivalsActivity` («Libros añadidos por semana», solo lectura, con «Copiar registro»; cada libro abre su ficha).
  - Accesos: chip no seleccionable «Añadidos por semana» al final de los estantes de la biblioteca y botón en Ajustes → Biblioteca.
- Límites: la fecha es la del día en que este dispositivo leyó el catálogo, no la del día en que el servicio subió el libro (el archivo de dispositivo v1 no lleva fecha por libro). El registro incluye cualquier otro dispositivo que añada libros; con más de un origen cada línea indica cuál. Es local: no se copia en el backup.
- Pruebas permanentes: `LibraryArrivalsTest` (JVM) y dos casos nuevos en `PcCatalogueDeviceTest`.
# Análisis de lectura en gráficos (22/12/2026)

- Petición del propietario: que el análisis de actividad se pueda hacer de un vistazo con gráficos. Rama `claude/project-thread-9ylt2d`.
- Implementado (sin compilar en local; verificación = CI; prueba visual en emulador o teléfono pendiente): `analytics/ReadingCharts.kt` (`ColumnChartView` dibujado con Canvas, sin dependencias nuevas, y `ReadingChartViews` para tarjetas, barras horizontales y barra apilada) y `analytics/ReadingChartModel.kt` (escala del eje, variación frente al período anterior, repartos). `ReadingDashboardActivity.show` muestra tarjetas de resumen, columnas por período (toque = dato y «Ver período»), día de la semana, hora del día, modalidad, y barras por libro, autor y categoría; las herramientas pasan al final.
- Contrato conservado: un tramo sin registro no es un cero (círculo hueco, fuera de las medias); la tabla («Ver como tabla») y el desglose por período de un solo tramo no cambian. Sin cambios de datos, Room ni consultas.
- Pruebas permanentes: `ReadingChartModelTest` (JVM); `ReadingDashboardDeviceTest.chartTableDrillDownAndSavedViewSurviveNewLaunch` adaptada al gráfico nuevo (startup smoke).
- Pendiente: CI sobre HEAD, revisión visual del propietario y permiso para fusionar (fusionar publica una APK).

# Rendimiento para la 1.0 — primera tanda (22/12/2026)

- Petición del propietario: revisión crítica de rendimiento (en paralelo a la de experiencia de uso) antes de la versión 1.0. Rama `claude/project-thread-g7dah9`. Hallazgos ordenados y plan por tandas en el informe del hilo (4 bloqueantes: «Mi lectura» y «Notas» cargaban el catálogo entero, lectores con textos enormes en un único TextView, desplazamiento largo por «Toda la biblioteca»).
- Evidencia: análisis de código y banco SQLite de escritorio con 152.604 libros sintéticos (`searchDocuments()` completo: 2,9 s y 160 MB de texto; ventanas de `LibraryIndex`: 6–35 ms; búsqueda de una letra: 0,7 s). **Sin medición en teléfono ni emulador.**
- Primera tanda (Implementado; CI y medición física pendientes): `analytics/ReadingCatalogue` + `BookDao.readingDocuments()` (libros propios y los nombrados por registros de lectura, sin sinopsis) sustituyen a `searchDocuments()` en el panel, informes periódicos, exportación y diálogos; `BookDao.observeAnnotated()` en «Notas»; espera de 250 ms en el buscador; `PcCatalogue.count()` en vez de leer las 152.604 huellas para contarlas, y el modo de biblioteca grande ya no las pide; `PerfLog.slow` anota listas, búsquedas y «Mi lectura» de más de 0,5 s.
- Cambio visible: la «Cartera bibliográfica» y los filtros de «Mi lectura» cuentan los libros propios del lector, no el catálogo completo de Drive.
- Pruebas permanentes: `ReadingCatalogueTest` (JVM), `ReadingCatalogueDeviceTest` (startup smoke).
- Pendiente: tanda 2 (desplazamiento y carátulas), tanda 3 (lectores EPUB/MOBI y validación del EPUB en cada apertura), pantalla de bienvenida de 2 s (coordinar con el hilo de experiencia de uso) y APK con R8/perfil de arranque.

# Búsqueda alfabética de categorías y etiquetas (19/12/2026)

- Rama `fix/busqueda-categorias-etiquetas`. Requisitos cerrados de implementación: (1) orden español A–Z en organizador, filtros y ficha; (2) búsqueda parcial sin mayúsculas ni tildes en listas largas; (3) conservar IDs marcados aunque la consulta oculte filas; (4) acceso inmediato a cada sección del organizador mediante pestañas y lista virtualizada. Se conserva `parentId`, `sortOrder` y todas las relaciones persistidas; se retira el control manual de subir/bajar por incompatibilidad con orden A–Z fijo. Colecciones reciben el mismo tratamiento.
- Causa: organizador dibujaba todas las filas sin búsqueda y respetaba sortOrder/orden DAO; el filtro usaba Spinner sin búsqueda; ficha vinculaba selección a posiciones. Solución de presentación compartida `OrganizationSearch` y `OrganizationSelection`; sin cambios de BD, catálogo, Drive ni dependencias.
- Pruebas permanentes `OrganizationSearchTest` (JVM) y `BookDetailOrganizationDeviceTest` (emulador), incluidas en gates existentes. Pendiente ejecución CI sobre HEAD, fusión, publicación automática y prueba física del propietario.

# Avisos de «Quitar de mi biblioteca» (14/12/2026)

- Petición del propietario: compartir la biblioteca con Mar y Julián, cada dispositivo con sus propias lecturas, pudiendo añadir libros pero no borrarlos. Rama `fix/avisos-eliminar-libro`.
- Análisis: con ADR-010 ya se cumple (lecturas solo locales; cada dispositivo publica su propio `bia-dispositivo-v1`; «Eliminar» solo borra en el dispositivo vía `SharedLibrary.deletePermanent` → `BookDeletion`; Drive no deja a un editor borrar archivos de otro dueño). Pero los avisos prometían borrar el original de Drive y los «dispositivos vinculados».
- Cambio: textos centralizados en `ui/BookRemovalText` («Quitar de mi biblioteca»), usados en la ficha, la selección múltiple y el progreso. Sin cambio de comportamiento. Prueba JVM `BookRemovalTextTest`; `LibraryHomeUxDeviceTest` actualizado. Pendiente: CI y prueba con la cuenta de otra persona (que la carpeta compartida aparezca en su selector de carpetas, compartida como Editor).

# Mejoras de usabilidad acordadas (14/12/2026)

- Revisión UX desde el punto de vista de alguien que abre la app por primera vez; lista de 11 mejoras priorizadas y acordada con el propietario: `docs/ui-ux/mejoras-usabilidad-20261214.md`. Implementada el 14/12/2026 (PR #232, #233 y la de `feature/mejoras-usabilidad`); verificado en emulador Pixel 6 API 34, sin Drive real ni teléfono. Pendiente: lector a pantalla completa con acciones en ⋮ y reordenar el resto de la ficha (tras la PR #231).

# Arranque lento de la lista del dispositivo (13/12/2026)

- Pregunta del propietario: por qué tarda tanto al abrir la app en mostrar los libros del dispositivo. Rama `claude/project-thread-daisjf`.
- Causa (análisis de código; sin medición física previa): `MainActivity.setCentralMode` leía en el hilo principal las 152.604 huellas del catálogo (`PcCatalogue.hashes`) en `onCreate`, aunque solo las usa la vista «Biblioteca completa» de bibliotecas pequeñas; y `onResume` cargaba los 152.604 libros (`booksAll()`) solo para elegir «Retomar lectura». La consulta de libros locales en sí es barata (banco sintético en SQLite de escritorio: 14 ms frente a 295 ms de `SELECT * FROM books`).
- Arreglo: huellas solo en vista completa y en `Dispatchers.IO`; `BackupDao.recentlyOpenedLocal(limit)`; la ficha usa `BackupRoutine.browseContains` (consulta por clave). `PerfLog.firstList` registra «Arranque: primera lista (vista, N libros) en X s». Prueba `LargeLibraryStartupDeviceTest`. Pendiente: CI y medición en el teléfono.

# Estrellas de «Mi lectura» en las fichas de la Biblioteca (13/12/2026)

- Petición del propietario: las fichas de la pantalla Biblioteca muestran la valoración en estrellas como un dato más, solo si el libro la tiene. Rama `claude/project-thread-efc9x6`.
- Diseño: `data/LibraryRatings` lee solo las filas REVIEW de `reading_analytics_edits` (por páginas de 500, en `Dispatchers.IO`, al volver a la pantalla) y entrega SHA-256 → medias estrellas; `BookAdapter.showRatings` refresca con payload solo las fichas cuya valoración cambia (sin recargar carátulas). No toca la carga del catálogo (152.604 libros) ni Room. Detalle en `docs/qa/REGRESSION_REGISTER.md`.

# Mi lectura: historial de lecturas y valoración (11/12/2026)

- Petición del propietario: registrar cuándo se leyó cada libro (también relecturas) y valorarlo con estrellas y comentario tipo reseña. Rama `claude/project-thread-n160h4`.
- Diseño: reutiliza `reading_analytics_edits` (HISTORICAL con `started` opcional; REVIEW nuevo), sin migración Room y ya incluido en la copia íntegra. Pantalla `ui/ReadingJournalActivity` (por código), acceso desde la fila del estado de la ficha; las lecturas siguen apareciendo en el panel como «Histórico no medido». Detalle en `docs/qa/REGRESSION_REGISTER.md`.
- CI del PR 227 en verde (5/5, f665261); fusión y publicación autorizadas por el propietario. Pendiente: prueba física.

# Icono del escritorio sin recortes (11/12/2026)

- Petición del propietario: el icono salía recortado por los bordes y quería verlo entero sin que se hiciera más pequeño. Rama `claude/project-thread-oho1m3`.
- Causa: en `ic_biblioteca_mark` (capa delantera del icono adaptativo, monocromo y splash de Android 12+) el libro llegaba a radio ~36 y la estrella a ~46, fuera de la zona segura (radio 33 alrededor de 54,54), así que cada lanzador recortaba esquinas y estrella.
- Arreglo: el libro mantiene su anchura (42) y pierde 5 de alto, con esquinas más redondeadas; la estrella entra en la esquina superior derecha del libro, que queda abierta. Radio máximo ~32,7. Prueba permanente `LauncherIconSafeZoneTest` (JVM).
- Pendiente: CI y verlo en el teléfono.

# CI de Android 16: ANR del sistema en máquinas de 2 vCPU (08/12/2026)

- Los fallos de foco del job API 36 (desde ~10:00 UTC del 08/12) se debían a las máquinas pequeñas (2 vCPU/7 GB) que GitHub asigna a repositorios privados: el sistema del emulador da ANR al arrancar y su diálogo retiene el foco. Con el repositorio público (4 vCPU) pasó 8/8. Reproducido y corregido simulando 2 vCPU/7 GB; detalle y pruebas en `docs/qa/REGRESSION_REGISTER.md`. Si el repositorio vuelve a ser privado, el preflight absorbe esos ANR de arranque sin relajar pruebas.

# Enviar a Kindle por correo (08/12/2026)

- Petición del propietario: enviar libros al Kindle desde la app, con asistente para que cualquiera lo configure. Rama `claude/project-thread-ju6vtm`.
- Mecanismo elegido: la app de correo del usuario (intent con adjunto EPUB y destinatario @kindle.com); el usuario pulsa Enviar. Descartado SMTP con contraseña de aplicación (guardar credenciales de correo choca con la directriz de no incorporar cuentas/Gmail/OAuth) y USB/OTG (los Kindle recientes usan MTP y no admiten EPUB por cable).
- Código en `kindle/` (`KindleRules`, `KindleSettings`, `KindleSender`, `KindleSetupActivity`, `KindleTestBook`, `KindleFileProvider`); opción en el menú ⋮ de la ficha (solo EPUB; un botón propio rompía la ficha compacta sin desplazamiento) y tarjeta «Kindle» en Ajustes. Sin cambios de esquema Room (no interfiere con PR 216).
- Verificado localmente: `KindleRulesTest` 6/6 y `KindleTestBookTest` 1/1 en JVM aislada. Pendiente: CI del PR, compilación AndroidIDE y prueba física con Kindle real.

# ADR-010 — dispositivos independientes y catálogo de Windows (07/12/2026)

- Orden expresa del propietario: pausar la carga masiva y aplicar la arquitectura de catálogo agrupado **sin sincronización entre dispositivos**. Rama `feature/independent-pc-catalogue`. ADR: `docs/architecture/adr-010-independent-devices-pc-catalogue.md`.
- Causa: el móvil tardó más de 4 h en subir 1.034 páginas para 524 libros (SAF ~10–20 archivos/min) y nunca publicó cabecera; Windows no podía avanzar.
- Windows: `pc_catalogue.py` (estado en `%LOCALAPPDATA%\BibliotecaAI\catalogo-<clave>.sqlite`, siembra única desde el último `bia-state` y los envíos pendientes sin releer originales, paquetes de 4.000 libros, fragmentos de 1.000 carátulas 180×270, puntero con SHA, poda de 3 punteros). Botón «Actualizar catálogo». Siembra real medida: 4.737 libros en 52 s.
- Android: `PcCatalogue.kt` (lee puntero/paquetes verificados por SHA, inserta remotos, respeta bajas locales, descarga y carátulas verificadas). `SharedLibrary.SYNC_DISABLED` anula programación/publicación heredadas; `sync`/`refreshCatalogue` leen el catálogo; Ajustes muestra «Actualizar catálogo de Windows» y oculta la importación Calibre desde Android.
- Verificado localmente: test_pc_catalogue 5/5, suite Python 60/60, PcCatalogueDeviceTest 4/4 en emulador Pixel_7a API 34. Pendiente: CI, publicación, primera publicación real del catálogo, importación de los ~147.867 libros restantes con indice.csv y prueba física en el teléfono.
- 07/12/2026: v0.1.302 publicada (7830a6f, #210). Prueba física: el listado SAF de Drive (~8.000 archivos) llega parcial con EXTRA_LOADING y ocultaba `_Catalogo`; corregido en #211 (b27df03) con PcCatalogueDeviceTest.partialCloudListingIsNeverTakenAsComplete. El quality gate de push de b27df03 no llegó a crearse en GitHub; este commit documental vuelve a lanzar ambos gates para publicar. Importación Windows en curso desde la ventana del importador (catálogo publicado cada 2.000 libros).
- 07–08/12/2026: Drive solo entrega 200 hijos por carpeta a Android → originales en `_Libros/NN/MM` (#212, v0.1.307). Reubicados 50.043 originales por renombrado (0 ausentes). Android añade libros por sí mismo: sube a `_Libros/NN/MM` y publica `_Catalogo/bia-dispositivo-v1-*` (#213, v0.1.309); verificado con Google Drive real en emulador (carpeta `PruebaBIA`), pendiente teléfono físico.
- 08/12/2026: **#216 fusionada y publicada (v0.1.320, 1199211)**: año, serie, ~60 géneros, Room v11, índice de búsqueda actualizado en su sitio sin reconstruir el texto (1175591; 160.000 sintéticos en emulador: ~250 s → ~64 s) y registro de tiempos `PerfLog` (Ajustes → «Ver tiempos medidos», logcat `BiaTiempos`). Pasos de medición: `docs/qa/PR216_MEDICION_TELEFONO.md` (`build-on-phone.sh qa`; un APK de AndroidIDE no se instala sobre la oficial).
- 08/12/2026: **medición con la biblioteca real (152.604) en emulador Pixel_7a API 34 del PC, app QA aislada**: carga inicial completa en main ~41 min (con interferencias de otras pruebas) y ~12 min en una repetición limpia con v0.1.318; relectura única del esquema 3 con 4512f6f: 39 paquetes, 151.760 libros completados en 2.370 s (24–45 s por paquete sin interferencias; descarga de Drive 29 s). **ANR continuo durante la relectura**: `MainActivity.refreshMissingOriginals` → `LibraryIndex.missing` recorría los 152.604 hashes en el hilo principal en cada refresco; corregido en #221 (f5d5499, hilo principal libre en 12/12 muestras). Pendiente: duración total de la relectura con #221, arranque en frío («comprobado sin reconstruir») y prueba en el teléfono físico.
- 08/12/2026: el repositorio pasó a **privado** y `UpdateChecker` (API anónima `releases/latest`) recibe 404 → «No se encuentra la publicación oficial». El propietario decidió volver a hacerlo público (Ajustes del repositorio; la API de este entorno no permite cambiar la visibilidad).
- 08/12/2026 03:56: **carga masiva única terminada**: catálogo seq 75 con 152.604 libros (43.428 añadidos en la última tanda, 108.652 duplicados omitidos, 0 avisos). Un corte de G: (Drive para escritorio) a las 01:17 detuvo la importación; se reanudó sin pérdidas y queda un `bia-pc-stage-*.partial` en `_Libros/03/01` sin borrar. Carpetas de prueba en Mi unidad: `PruebaBIA`, `BibliotecaAI-Prueba`, `BibliotecaAI-PruebaAndroid` (sin borrar).
- No se ha borrado nada de `_Sincronizacion` en Drive; retirar archivos técnicos antiguos requiere confirmación expresa.
- 08/12/2026: **paso 3 implementado** (rama `claude/project-thread-os449w`, PR en borrador): retirado el motor de sincronización y el interruptor `SYNC_DISABLED`; `SharedLibrary` es solo la conexión a la carpeta sobre `PcCatalogue`; identidad en `DeviceIdentity`. Pruebas retiradas y cambios de comportamiento en `docs/qa/REGRESSION_REGISTER.md`. Pendiente: CI de la PR, publicación y prueba física de «Quitar del dispositivo» y de añadir un libro desde Android.

# #193 — importación masiva Windows (06/12/2026)

Encargo autorizado y prioritario, rama `feature/windows-bulk-160k-20261206`, PR #195 WIP. Base actual incorpora `main` e7d58f8 con #194/#196 íntegros y la versión instalada en inicio #170. Candidato Windows con diario SQLite, inventario SHA-256, EPUB/carátulas, auditoría/CSV y ensayo recuperable; estrés local hasta 200.000 EPUB y EXE en CI acreditados (detalles en `docs/qa/WINDOWS_BULK_STRESS_20261206.md`). Producción sigue bloqueada: los límites vigentes Android 10.000 recibos/16 MiB aún no están sustituidos. Códec paginado y exportador Room verificados; reconciliador global con rollback preparado, pendiente CI del HEAD combinado. Continúan pendientes integración, recibos/historial, coordinación de escritores, confirmación remota, rendimiento Android y aceptación física. No fusionar WIP ni presentar el candidato como entrega final. Últimos incrementos y evidencia se registran al final de este documento.

## #170 — versión instalada en inicio (06/12/2026)
- Orden expresa del propietario: finalizar PR #170, cerrada administrativamente el 04/12 sin fusión. HEAD histórico ffa5224 con cuatro gates verdes (46264825710, 46264825610, 46264825584, 46264825601). Main a5c232c no contiene la funcionalidad. Recuperación del cambio original sobre main vigente preservando historial y cambios ajenos; versión real BuildConfig.VERSION_NAME debajo del subtítulo, sin tocar duración de 2 s ni backup. SplashActivityLaunchTest comprueba visibilidad, coincidencia con paquete y transición. Gates del nuevo HEAD, publicación y aceptación física pendientes.

## #194 — lectura bajo demanda (06/12/2026)
- Cierre técnico 06/12/2026: 9/9 jobs del HEAD dcd8bc5; main a5c232c quality 47641353829 y startup 47641353821 SUCCESS. Publicación oficial v0.1.290 (versionCode 100290), commit exacto a5c232c, notas #194, APK firmada y verificada según release, SHA256 a98a425af54fd97e5250e35a0be97c5430ce56c986e065b8034e9b1ce3842db8. Última v0.1.292 (100292) contiene íntegramente el commit (compare ahead 1, behind 0; solo splash y documentación posteriores); APK https://github.com/JavierRB35/Android_EReader/releases/download/v0.1.292/BibliotecaIA-v0.1.292.apk y checksum https://github.com/JavierRB35/Android_EReader/releases/download/v0.1.292/BibliotecaIA-v0.1.292.apk.sha256. SHA256 publicado 9d60fec60dbdcb2d5a4f617332f5600c684e781f8217d064c891af2206263b07. PR #195 sigue draft independiente. Pendiente aceptación física Drive A/B: abrir remoto sin Descargar, comprobar posición/notas en segundo dispositivo, reabrir offline desde caché, descargar permanentemente y comprobar identidad. #194 abierta. No se repite compilación.
- Continuidad: HEAD `4464c5e` (8 workflows / 9 jobs verdes), incluido quality `47637703564`, startup `47637703541`, regresión integral `47637703415` y ficha `47637703447`. Revisión posterior detecta que la ficha deshabilita Leer si el catálogo no está disponible pese a existir caché válida, y que el viaje nuevo solo usaba bytes sintéticos sin probar el motor de lectura. Se habilita Leer con caché válida, se usa EPUB de prueba real y se verifica apertura Readium con ruta temporal `.bin`; se añaden notas de versión y registro permanente. Revalidación del nuevo HEAD y publicación pendientes; no afirmar aceptación física.
- Incidencia #194 y PR #196 (rama `feat/on-demand-reading`). «Leer» abre cualquier libro EPUB/MOBI de la biblioteca sin descargarlo: copia local permanente o temporal válida abre en el acto (también sin conexión); sólo remoto → recuperación verificada con indicador cancelable y apertura automática. «Descargar» conserva el significado actual y reutiliza la copia temporal verificada sin repetir transferencia.
- `TempReadingCache` (`cacheDir/reading-cache/`): identidad por SHA-256, renombrado atómico (el nombre final sólo existe completo), reutilización por hash, vuelo único por libro, barrido de partials huérfanos (arranque + post-recuperación), límite 512 MiB LRU con ventana de gracia 60 s, pines de proceso de lectores activos. No toca Room ni `localPath`: nunca aparece como descargado; su limpieza no elimina datos de lectura. Vía Drive: `SharedLibrary.fetchTemp/fetchTempStore` (inventario reciente + fusión de metadatos + `verifiedCopy`). Vía copia central ZIP: `BackupRoutine.fetchTemp` + `CompleteBackupManager.readForTemp`. Promoción temporal→permanente por `OriginalLinker.link` en `downloadBatchStore`/`restoreFrom` con retirada de la copia redundante.
- Lectores EPUB/MOBI resuelven original permanente o temporal y pinean su copia mientras viven; copia temporal ilegible se descarta. `BookDetailActivity` habilita «Leer» para remotos; PDF histórico sin cambios.
- Regresiones: JVM `TempReadingCacheTest` (7: atomicidad/publicación, interrupción sin restos, pines frente a límite LRU, retire, hash+longitud, barrido sin tocar ajenos) — verdes local. Instrumentadas `OnDemandReadingJourneyTest` (3 viajes: adopción→lectura bajo demanda→nota/posición fusionadas→pin→descarga sin retransferir→retirada→relectura; original central corrupto rechazado sin restos; modo ZIP con reutilización sin red) — corren en el flujo integral de emulador (sin filtro de clases) y en la regresión general de CI.
- Identidad e integridad: mismos id/SHA-256 de Room, misma fusión de metadatos que la descarga (`restoreJson(synchronize=true)`), sin sistemas paralelos ni cambios de esquema; originales de Drive nunca modificados. Gates de PR en curso; pruebas físicas del propietario (dos dispositivos) pendientes, no bloquean fusión.

## #138 — descarga individual lenta (04/12/2026)
- Orden expresa del propietario: corregir #138. Base 857b3640, rama fix/138-selective-download-20261204. Aceptación previa v0.1.202 no equivale a rendimiento actual. Reincidencia B09: EPUB 1,8 MB; duración y versión instalada sin medición.
- Descarga de libro conocido en carpeta nombrada conserva inventario fresco y verificación SHA-256, limita reconciliación inmediata a metadatos del seleccionado y programa reconciliación general existente. Bajas del seleccionado/ambigüedad y modos históricos conservan ruta completa. Progreso por fase y medición local BiaDownload sin datos privados. No tocar rama de #172 ni datos reales.
- Prueba de 100 libros con notas/posiciones de seleccionado y no seleccionado, reconciliación posterior, un único original leído; regresión de baja remota antes de borrado físico. CI exacta pendiente. Siguiente: acreditar gates, integrar/publicar conforme AGENTS, medir Drive físico y verificar criterios restantes de #138 (incluidos originales no localizados, sin reset ni nueva migración).


## C07 — 02/12/2026, diagnóstico instrumental

- 42824388: 6/7 workflows verdes; regresión 46686538548/job 142957603085 cancelada tras 78/169, sin fallos previos. Artefacto 15539847638: último logcat corresponde a SelectionEdgeScrollDeviceTest.dragToTopExtendsSelectionAndStopsOnRelease, sin causa raíz demostrada. Se añade trazado de fases SelectionEdgeQA en d62287946e0a19fd5c12d27e7f54065aea01c3cd, sin alterar gestos ni aserciones. CI pendiente. C07 abierto, 6/12. INICIO #7330432205. Siguiente: examinar trazas del nuevo candidato y completar recorrido dashboard; no publicar parcial.
## Cierre C06 e incremento C07 — 01/12/2026
- C06 CERRADO, SHA 66a8fdaa24a8fd4e46ec871e0e0277d9b74061e2, evidencia XML exacta #7316128373: tres regresiones nuevas aprobadas, 167/167 instrumental sin skip, JVM 339 casos con 1 skip ajeno a las específicas. Interacción 46672331945 reintentada exclusivamente tras HTTP 429; resultado SUCCESS verificado, 7/7 workflows. 6/12 cerrados (50%).
- C07 EN CURSO: ReadingDashboardDeviceTest 3/3, ReadingDashboardViewTest 4/4, ReadingAggregateTest 4/4 acreditadas sobre el SHA anterior. Defecto constatado en onCreate: intent de acceso desde libro prevalecía sobre selección restaurada; corregida precedencia. Controles de filtro en dos columnas desde 600dp, una en móvil. Exportación original/correcciones extraída a ReadingFilteredExport para leer catálogo y filas en la misma transacción Room, manteniendo staging/SAF fuera de transacción y rangos originales. Nuevas regresiones: recreación desde acceso por libro, columnas por ancho disponible, exportación real Room JSON/CSV cruzando libro/modalidad/hora y preservación de límites; CI pendiente. No modificar datos reales ni esquema.
- SIGUIENTE: acreditar las nuevas pruebas; completar recorrido instrumental gráfico/tabla, detalle temporal y por obra, persistencia de vista guardada y evidencia visual tableta sin dar por comprobado un dispositivo no probado. C07 abierto. Inicio manual #7316885653; FIN omitido de activación 16:41 rectificado ahora, sin simular su actividad. No publicar parcial.

## Cierre C05 e inicio C06 — 01/12/2026

- C05 CERRADO técnicamente, HEAD b3053c6e95141b5d7600bc75760b001879ad6e76: XML JVM 15491298943 (quality 46654624397) 337 casos, 0 errores/fallos, 1 skip global; 22/22 específicas sin skip (DashboardView 4, Patterns 5, Dimensions 1, HourFilter 4, Aggregate 4, BibliographicProfile 4). Incluidas las dos nuevas pruebas calendario/estacionalidad. Regresión general 166/166 sin skip (46654624439, artefacto 15494196450); seis workflows verdes, interacción 46654624320 API36 verde, API34 cancelada, log «The operation was canceled», no se atribuye causa sin evidencia. No repetir controles verdes del mismo SHA; C12 exige control integral. Cierre #7314833417, inicio manual #7314812242.
- C06 EN CURSO: XML del mismo SHA: Facts 2/2, TimeAnalytics 6/6, Insights 3/3 y ReadingActivityStorageDeviceTest 11/11; incluye barrido espacial y resumen Room. Detectada carencia: avance/repetición sin denominador de ritmo, finalizaciones sin lectura de readingStatusUpdatedAt, diagnóstico de intensidad/diversidad/anotaciones disperso. Se añade cálculo conservador de cobertura UTF-16/h exclusivamente para observaciones completas no solapadas, con muestra temporal explícita y supresión si se recortan o solapan; no representa velocidad lectora. El catálogo conserva solo último estado, por lo que las marcas Leído fechadas se distinguen de marcas sin fecha y de un historial de finalizaciones (no disponible). Métricas compartidas dashboard/informes; pruebas JVM y Room para concurrencia, filtros, correcciones ya cubiertas, ausencia y estados. Sin cambios de esquema, datos, dependencias o infraestructura.
- SIGUIENTE: acreditar las nuevas pruebas ReadingDiagnosticsTest, ReadingInsightsTest.completionUsesOnlyExplicitCurrentStateStampAndRespectsFilters y ReadingActivityStorageDeviceTest.traversalRateUsesOnlyCompleteNonOverlappingEvidence; revisar resultados del nuevo HEAD y corregir defectos. C06 no cerrado, 5/12 (41,7%). No publicar parcial.

## Cierre C04 e inicio C05 — 01/12/2026

- C04 CERRADO, SHA 2571bd5eeaab532dc237834129b6da8a7d778ef7, siete workflows SUCCESS. Regresión 46640824449/job 142619200111, artefacto 15485703991: XML original 166 tests, 0 failures, 0 errors, 0 skipped. replacementZipPreservesPreviousMultipageHistoryAndOriginalOnCollision (12.163 s), stagedHistoryRestoresMultipageAndRollsBackOnLateCollision (10.634 s), restoreZipPublishesIntoDriveWithoutInstallingLocalOriginals (7.128 s) comprobados individualmente. Quality 46640824382/artefacto 15485912882: ReadingHistoryZipTest 3/3, ReadingHistoryCodecTest 5/5, ReadingHistoryBlocksTest 3/3. Límites y compatibilidad documentados; Drive físico pendiente. Rectificación del FIN omitido de activación 13:44, #172 comentario 7312329343; no se atribuye trabajo posterior a aquella activación.
- C05 EN CURSO: XML del mismo quality: ReadingDashboardViewTest 3/3, ReadingDimensionsTest 1/1, ReadingHourFilterTest 4/4, ReadingPatternsTest 4/4, ReadingAggregateTest 4/4 y ReadingBibliographicProfileTest 4/4, sin errores/skip. Verificados filtros cruzados, DST, comparación equivalente, medias móviles, historial de 250003 eventos y ausencia de datos diferenciada de cero. Carencia de cobertura directa: todos los períodos calendario, año bisiesto y perfil mensual multianual con cobertura desigual. Se añaden dos pruebas deterministas sin cambios de producción, dependencias o alcance. Validación de nuevo HEAD pendiente. No cerrar C05 hasta acreditarlas.
- SIGUIENTE: revisar quality del nuevo HEAD y ambas pruebas concretas. Si verdes, cerrar C05 y pasar a C06, reutilizando evidencias acreditadas; no esperar artificialmente otro ciclo si hay trabajo disponible. 4/12 cerrados (33,3%). Sin merge ni APK parcial.

## #172 — C04: restauración acotada y rollback tardío (01/12/2026)

- 55c9b411: 7/7 SUCCESS, global 164/164 46630608525/job 142583822728, quality 46630608653; exportación paginada acreditada, ANR previo no repetido. No repetir SHA.
- CompleteBackupArchive.readStaged valida y guarda bloques individualmente y usa VerifiedHistoryIndex temporal para IDs repetidos; verifica conflicto con legado antes de mutar Room. CompleteBackupManager usa staging en reemplazo y restore, SharedLibrary.migrateZip usa mismo camino. BackupManager.restoreArchive revalida bloques y aplica páginas de 256 en transacción única de metadatos e historial, con rollback ante fallo tardío. Compatibilidad de lectura antigua y formato ZIP conservados. Límite inline antiguo permanece.
- Prueba instrumental stagedHistoryRestoresMultipageAndRollsBackOnLateCollision: 8195 eventos, tres bloques, original, colisión final, corrupción temporal y rollback, recuperación idempotente. CI pendiente. Falta acreditar reemplazo y migración Drive completos y límites antes de cerrar. INICIO #7309476586.

## #172 — C04 corrección de prueba JVM

C04 — 01/12/2026: HEAD 86e12187, quality 46623056083: 333 tests, 1 failed, 1 skipped; ReadingHistoryZipTest initializationError (InvalidTestClassError). La prueba expression-body infería retorno de assertThrows; se declara Unit explícito para JUnit4. Interacción API34 46623055773: ANR inesperado, preservado por el script; no se relaja control. Otros cinco workflows verdes. Pendiente validar nuevo SHA y completar staging/replay de restauración. INICIO #7308798559.

## #172 — C03 cerrado, C04 exportación paginada (01/12/2026)

- C03 7a1ea2c8: 164/164 general, quality y API36 verdes, journeys reintento verde; interacción API34 cancelada. Cierre técnico #7307265670, Drive físico pendiente. 3/12 cerrados.
- C04: exportación deja de usar DAO.all() y materializar todos los bloques ZIP en heap; obtiene páginas keyset 4096 en transacción Room, prepara bloques verificados en directorio temporal, escribe manifiesto y lee un bloque a la vez. Reintegra historia anterior y ediciones en la misma transacción; formato ZIP/rollback no cambian. Prueba JVM 8195 eventos, tres bloques, daño temporal rechazado. CI pendiente.
- SIGUIENTE: validar esta prueba y sustituir lectura de ZIP, unión de histórico previo y replay de restauración por staging y páginas verificadas dentro de transacción única, incluyendo SharedLibrary.migrateZipStore. La lectura anterior todavía materializa listas; no afirmar cierre C04. INICIO #7307620180.

## #172 — C03: volumen acreditado, retirada y caché (01/12/2026)

- d228ca75: 7/7 SUCCESS, global 164/164 (46610032615), journeys 6/6 (46610032752, reintento de dependencia Maven), API36 9/9 y API34 interacción 25/25 (46610032685), quality verde. Prueba multipágina de 8194 eventos acreditada, incluyendo conflicto, recuperación, unión y ausencia de pérdida. No repetir ese SHA.
- Se amplían dos pruebas existentes SharedLibraryJourneyTest: localEvictionChecksOnlySelectionDespiteUnrelatedErrors con evento publicado y otro offline, retirada exacta del original, persistencia de ambos y recuperación en tercera Room; readingHistoryConvergesAfterOfflineReadingWithoutNewFilesPerEvent con eliminación de fila simulando restauración y replay desde caché sin descargar bloque. No cambiar producción ni alcance P0. Pendiente CI exacta.
- SIGUIENTE: validar esas dos pruebas, cerrar C03 si acreditadas, registrar evidencia física pendiente, pasar a C04 solo después. INICIO manual #172 comentario 7306387036.

## #172 — C02 cerrado, C03 conflicto y volumen (01/12/2026)

- C02 3cbc4713: 7/7 controles verdes, 163/163 general, 6/6 recorridos, 9/9 API36; interacción API34 finalmente verde. Cierre técnico #172 comentario 7305151528. Físico pendiente. C01+C02 cerrados.
- C03: SharedReadingHistory.reconcile ahora bloquea exclusivamente nuevas publicaciones de historial ante lectura remota incompleta/conflictiva, sin borrar datos ni impedir publicar catálogo con HISTORY_PENDING. Se añade SharedLibraryJourneyTest.multipageHistoryReconcilesAndConflictPreventsUnverifiedPublication: 8194 eventos, A/B offline, unión sin duplicar tiempos, bloques acotados, idempotencia, conflicto con hash válido sin publicación ni pérdida, recuperación y tercera instalación. Pendiente CI; C03 sigue abierto.
- SIGUIENTE: verificar CI exacto, corregir defecto demostrado, comprobar caché/retirada y completar C03 antes de C04. No fusionar/publicar parcial. INICIO #172 comentario 7305716976.

## #172 — C02: verificación de corrección y cobertura EPUB (01/12/2026)

- HEAD b68cedf2: 7/7 SUCCESS. Regresión general 162/162 (46596665490, job 142467374116), recorridos EPUB/MOBI 5/5 (46596665532, job 142467374719), API36 8/8 (142467373970) y API34 interacción 24/24 (142467374292); quality 46596665602 SUCCESS. La prueba real MOBI de modalidades está incluida en estos recorridos y ya no falla; se acredita la corrección temporal. No repetir estos controles para el mismo SHA.
- Carencia comprobada: EpubReadingJourneyDeviceTest anterior usa hash UUID de 32 caracteres, por lo que ReaderActivityCapture.bind no inicia historial; el test WebView de Readium prueba viewport sin persistir historia del lector. Se añade una prueba real EPUB con SHA-256, modo nativo y original, parada/reanudación y recreación, comprobación Room y ausencia de avance ficticio/solapamiento. Pendiente CI del nuevo HEAD. No modifica producción ni reduce controles.
- SIGUIENTE EJECUCIÓN: comprobar prueba nueva en journeys y regresión, revisar los resultados exactos y cerrar C02 solo si acredita ambos modos y ciclo de vida; si falla, corregir causa. C03 después. INICIO manual #172 comentario 7304731400. Sin publicación parcial.

## #172 — C02: corrección de solapamiento y control horario (01/12/2026)

- En b2de6c98 la regresión instrumental nueva detectó "Modalities must not overlap" en API34 y API36 (46595033429 y 46595033348). Diagnóstico comprobable en código: el reloj calculaba fin UTC como inicio + tiempo monotónico, incluso si el reloj de pared había avanzado menos; la siguiente modalidad empezaba antes de ese fin. La aserción instrumental no identifica por sí sola cuál fue el intervalo; se conserva íntegra para verificar la hipótesis.
- Corrección: limitar duración al mínimo de tiempo monotónico, inactividad y diferencia UTC observada. Proteger el final UTC ya emitido en la instancia del lector también al cambiar modalidad o retroceder el reloj; descartar intervalos ambiguos, no reescribir originales. Tres regresiones JVM deterministas para desfase de 1 ms, transición y retroceso; no se cambia persistencia/arquitectura. CI pendiente.
- Mandato horario reforzado y leído de vuelta: cada ejecución INICIO y FIN en #172 con fecha/hora real, SHA, requisito, acción, evidencia, resultado y relevo; verificar registro, no cerrar por consulta ni inventar actividad. Registro de inicio manual #172 comentario 7303778114.
- SIGUIENTE EJECUCIÓN: C02, comprobar el HEAD real y resultados de las pruebas nuevas y del recorrido MOBI original en API34/API36. Si persiste el solapamiento, investigar los intervalos concretos y corregir. No repetir controles verdes; separar fallos Maven. C03 solo tras cierre funcional de C02. Sin publicación parcial.

# DEVELOPMENT_STATE — Estado vivo del desarrollo

> **Mantenimiento (25/11/2026):** las entradas antiguas son historial, no tareas vigentes. La cabecera #103 y AGENTS.md prevalecen. Supabase/gateway y OAuth propio quedan definitivamente retirados, sin borrar servicios ni datos.

> **Regla de continuidad:** todo agente debe (1) leer este documento al iniciar, (2) actualizarlo y hacer push al terminar cada sesión o unidad funcional verificable. La continuidad se reconstruye desde este documento + Git, nunca desde conversaciones previas. El «último commit» de una rama es, por definición, el commit que porta este documento.

## Catalogación y año de publicación — 03/12/2026
- Rama fix/catalog-progress-publication-year-20261203. Causas estáticas: los reintentos del Worker vuelven al principio y los PENDING consumen los 24 huecos; el motor marcaba CLASSIFIED incluso con solo etiquetas. Checkpoint por solicitud, recuento final desde Room y reparación de marcadores incompletos; preserva categorías, etiquetas y argumento manual.
- Año original explícito en metadatos, si falta fecha editorial EPUB; no usar fecha de modificación ni inventar años. Room v9 aditiva, codec compatible, reconciliación por hash, extracción en importación y backfill acotado por el worker existente; no abrir originales al dibujar listados. Coordinar esquema con #173 y requisito más reciente con #189. CI, esquema generado, APK y aceptación física pendientes.
- HEAD `44cebe71626ae7c6144d66aa16c38fa59d60a186`: 4/4 gates SUCCESS (quality 47130358364, startup 47130358304, reader 47130358437, annotation 47130358481); 254 JVM correctas y 1 omitida, 0 errores/fallos. Artefacto 15733039504 SHA-256 f01385250683e7b4a8845e19c6dc35a9055680d1aa71faa7c3601431aa94b040; `9.json` recuperado, SHA-256 197de8bfbe1dfe2050944040224be26020c2bc16fdacc62ae3f77eda3d6b63f1, blob idéntico 19cc966ca60686dced7ead2c7da2c6faee5ee310, identidad Room 14f6f9e22e0dcba1f09bd9c1c7fa81e8. Nuevo commit de esquema/documentación: verificar controles y fusionar; #173 conserva su rama, debe adaptar su futura migración. No afirmar aceptación física de IA ni Drive.

## #177 — Retirada visual inmediata y guardado diferido (03/12/2026)
- Mandato nuevo: aceptar retirada aunque falte copia en Drive; ocultar de Dispositivo tras persistir solicitud, preservar archivo local y Room hasta verificar remoto; reintentar en segundo plano. Rama fix/177-long-running-local-removal, base 5b072ba1. Reutiliza cola; ficha y multiselección comparten flujo. Mantiene guardia SHA/tamaño y cancelación, añade progreso de comprobación y foreground para lotes. Causa exacta física no confirmada. CI y prueba física pendientes. No tocar datos reales ni ramas ajenas.

## #155 — Nueva regresión de migración (02/12/2026)
- Evidencia física privada: informe de migración 526/526 registros con título de carpeta `epubBiblio` y autor `Desktop`; catálogo activo v0.1.269 contiene 526 originales EPUB, títulos genéricos incluso con autores ya reparados. 295 derivados de portada, 166 nombres únicos. No se modificó Drive.
- Rama `fix/155-flat-folder-epubbiblio`: se amplía detector explícito de placeholders, se rechazan metadatos entrantes genéricos; reparación desde original verificado (nombre estructurado solo de respaldo), preservación de datos de lectura y ediciones válidas, arranque independiente, reactivación de reintentos, publicación por lote y continuación sana sin backoff creciente. Exclusión de creación de miniaturas redundantes en el mismo proceso con relectura de listado. SAF entre dispositivos no garantiza exclusión distribuida; no borrar derivados existentes a ciegas.
- Regresiones JVM y emulador ampliadas para el caso exacto, autor válido, convergencia y listado obsoleto. Pendientes CI sobre HEAD final, integración, APK y aceptación física. Migrador actual en main ya lee metadatos internos por fichero; EXE concreto usado no identificado.
- Misión secundaria: completar/revisar catalogación sobre identidades reparadas, conservar aportaciones existentes, no catalogar a partir de título genérico, sin nuevos servicios ni costes. Coordinar con #142/#165; no publicar datos privados.
- SIGUIENTE EJECUCIÓN: comprobar gates exactos; corregir cualquier fallo; integrar y verificar publicación firmada antes de pedir aceptación física. Comprobar cobertura real de miniaturas y clasificaciones después de reparación. 

- 02/12, mandato posterior: aplicar recuperación en Drive. Se compararon dos snapshots íntegros por SHA-256: los 526 hashes de la biblioteca actual están presentes en el catálogo histórico más reciente (534 libros). Se ha depositado un único paquete temporal privado de metadatos `bia-catalog-recovery-v1-<digest>.json` en la carpeta técnica activa, no un estado de dispositivo. Contiene 526 fichas, 517 con categorías y etiquetas, 507 con argumento, clasificación histórica 477 clasificadas/40 revisión/9 pendientes. No incluye notas, posiciones, colecciones ni bajas; no se modifican originales ni estados existentes. SHA del paquete revalidado tras subirlo. La app actual aún no lo consume.
- PR #187 ampliada: SharedCatalogRecovery valida hash, tamaño, estructura y pertenencia a la biblioteca; solo repara metadatos genéricos y rellena campos vacíos de hashes existentes, respeta bajas y ediciones, publica por el sincronizador ordinario y retira el archivo temporal exacto tras publicación correcta. Prueba de recorrido A/B y conservación. Reparación de portadas continúa lotes sanos sin backoff creciente; copia directa parcial de miniaturas históricas en Drive, sin borrar duplicados previos. CI inicial 3/4: fallo JVM por fixture de autor genérico «Autor» ahora rechazado; fixture corregido con nombre real, pendientes gates del HEAD definitivo y APK. No declarar aplicada la recuperación hasta comprobar catálogo real publicado.

## #182 — Importador Windows de libros (01/12/2026)
- Publicación v0.1.264 (main 1f081f24, PR #183, publicador 46688307434 correcto). Informe físico posterior: originales en Drive pero no visibles en APK. Rama de reparación fix/182-pc-import-cloud-visibility. Se corrigen dos defectos verificables: refresco de catálogo sin encolar adopción y rechazo de descriptor sin COLUMN_SIZE; se conserva comprobación SHA-256 acotada y revalidación previa a retirada. Ajuste de estado de éxito. Regresión ampliada del fixture; CI nuevo pendiente, causa física específica aún sin confirmar. No tocar datos reales ni reimportar a ciegas.
- Rama propia feat/182-windows-importer, base f959c07d; #103 avisada; no tocar #173/#174/#181. Lista cerrada W01–W08 en incidencia #182.
- Implementación WIP: PC GUI y selección múltiple/carpetas EPUB/MOBI, metadatos/portadas/argumento/etiquetas por utilidades existentes, SHA-256, recibos existentes, colisiones y reintentos. Originales legibles copiados sin sobrescribir, descriptor ZIP solo metadatos temporal. Android verifica cada original remoto y adopta por migrateZipStore, no modifica estados desde Windows, excluye bajas y usa cola IA vigente si habilitada.
- HEAD 8cf41bcf: los cinco gates completos con éxito (Windows 46671548970, quality 46671548848, startup 46671549064, lector 46671548985, anotaciones 46671548849); EXE artefacto 15499564695. Nuevo incremento: destinatario de IA inmutable en cada envío; cualquier Android puede integrar, solo el destinatario encola IA/retira, con marcador de incorporación para los demás. Evita encolado concurrente del mismo envío; no promete exactly-once de llamadas independientes. Pruebas del productor y consumidor ampliadas; nuevo CI pendiente. 
- HEAD f4d85fba: los cinco gates completados con éxito: Windows #46652147917, quality #46652147779, startup #46652147960, lector #46652148768, anotaciones #46652147760. Contrato Python→Android y recuperación local del encolado verificados. Incremento posterior: descriptor tardío solo añade fichas nuevas, conserva edición/posición/clasificación existente y respeta bajas; Windows detecta original aparecido entre escaneo y reserva; pruebas permanentes añadidas. Nuevo HEAD pendiente de CI. No fusionar WIP. No se acredita atomicidad distribuida de SAF ni prueba física Drive A/B; publicación pendiente. Ver docs/architecture/WINDOWS_PC_IMPORT.md.


## C04 — verificación de reemplazo y migración multipágina

- 5c1fa6cd: regresión general 46635608921/job 142601164389 completada 165/165, quality y otros cuatro workflows SUCCESS; interacción API34 pendiente al consultar. La suite incluye la restauración multipágina y rollback tardío. No confundir emulador con Drive real.
- Añadida prueba instrumental de reemplazo de ZIP por ContentResolver con FileProvider restringido existente (sin cambios de permisos): preservación del ZIP anterior ante colisión tardía, historial local, historial de bloques e inline legado, dos reemplazos idempotentes, recuperación en Room nueva y bytes del original. Ampliada la migración existente a bloques reales, dos Room y reintentos, sin instalación local adicional. Pendiente CI del nuevo HEAD; C04 sigue abierto.
- Límites de seguridad vigentes: bloques hasta 4096 eventos/4 MiB; manifiesto/JSON hasta 16 MiB, máximo 10.000 libros, 512 MiB por original y 4 GiB de originales; historial inline legado hasta 500.000 eventos y 6 MiB empaquetados. El historial particionado se reproduce por páginas de 256 y no se trunca silenciosamente. La capacidad efectiva depende del tamaño del manifiesto y del espacio de almacenamiento temporal. No afirmar capacidad física ilimitada.
- SIGUIENTE: acreditar ambas pruebas instrumentales, cerrar C04 con resultados exactos y pasar a C05. No publicar parcial.

## #172 — C02 validación y prueba de modalidades (01/12/2026)
- HEAD cb6f7a55: quality 46523122823, editor 46523122811, render 46523122864, startup 46523122851 y regresión 46523122835 SUCCESS. Regresión general 161/161, Android16 7/7 (job 142216940836); no se reprodujeron fallos anteriores de modal/diccionario en suite general. Journeys 46523122810 falló antes de instrumentación por JUnit/Hamcrest no resolubles en Maven Central; no es una aserción funcional ni duplicidad demostrada. Job API34 142216941372 cancelado tras 6/23 sin fallos informados. No afirmar causa del bloqueo sin evidencia.
- Prueba nueva en el recorrido MOBI existente: `realEditorAndHorizontalGesturePersistSeparateActivityWithoutPassiveDialogTime`. Usa lector real con SHA-256, editor real, ventana/foco, entrada de texto, gesto horizontal por Instrumentation y comprobación Room de ANNOTATION/NAVIGATION, ausencia de actividad en diálogo pasivo, no solapamiento, avance nulo y nota preservada. Se añade al mismo gate journeys/regresión sin servicios ni cambios de infraestructura. Pendiente ejecución.
- SIGUIENTE EJECUCIÓN: C02, verificar HEAD exacto y resultado de la nueva prueba; corregir causa de cualquier fallo, acreditar EPUB nativo/Readium y MOBI, foco/pausa, tiempo efectivo y modalidades. No reintentar gates antiguos al existir HEAD nuevo; no iniciar C03 hasta cierre C02. C01 permanece cerrado; sin APK parcial.

## #172 — C01 cerrado (30/11/2026)
- HEAD probado ae1735b5776354e8f885b7da79664801a38f0005: quality 46475537420 SUCCESS; artefacto KSP 15404928182, schema 9 versionado 9bbfccbe578422f4d86e2bcb28933ca84437ddd3, blob exacto 8938379945603513d9e7c98aeea144bd3592fc6c. Inventario actualizado dceb861dea83f7a22019141940a7feddb501c36c.
- Run 46475537413: Room 11/11, BackupRestore 7/7, CompleteBackupRestore 2/2; suite global 160/161, único fallo AutomaticDictionaryGestureDeviceTest (coordinar #175). No publicar ni fusionar. Aceptación física pendiente.
- SIGUIENTE EJECUCIÓN: C02, auditar captura diferenciada navegación/anotación y pruebas EPUB/MOBI, corregir defectos demostrados, verificar CI nuevo HEAD. C03 solo tras cierre C02.

## #172 — Preparación del gate integral de avance (30/11/2026)
- 48cd067ef2486f5d806dab62b97bbf8b7b40c1dc acreditado 7/7 SUCCESS. Calidad 46435444669, regresión 46435444510, paridad 46435444494, startup 46435444667, editor 46435444575, renderizado 46435444634 y recorridos 46435444603. No reutilizar como acreditación de la nueva unidad.
- Añadidas regresiones de migración v9 con actividad histórica, ZIP de historial mixto, reconciliación A/B por bloques y exclusión de avance corregido; documentación de formatos y notas españolas. Sin evidencia, el cálculo omite barrido espacial. Pendiente CI del nuevo HEAD y revisión AN-001–013/Conocimiento.
- #174 continúa draft 20bf8ca7: no tocar su rama ni fusionar WIP. Los metadatos de análisis y Room 10 necesitan coordinación si #174 amplía la persistencia. A/B físico pendiente, sin costes/servicios nuevos ni borrado.

## #172 — Cobertura y repetición observada (30/11/2026)
- 48cd067e ha superado los siete workflows. Esta unidad añade señal de movimiento distinta de pulsaciones, invalida navegación explícita/reflow y conserva evidencia solo para desplazamientos cercanos tras crédito continuo.
- Panel, informes y analista utilizan rangos estimados UTF-16 por motor/sección. Unión espacial y repetición no simultánea por barrido SQLite temporal; se deduplican solapamientos, no se suman dos dispositivos. Se atribuye al final del evento dentro del filtro horario; correcciones REPLACE/EXCLUDE eliminan la evidencia efectiva, RESTORE recupera el original. Sin evidencia = desconocido. No se convierte a palabras/páginas ni comprensión; motores diferentes no comparten coordenadas.
- Pruebas nuevas: captura sin pulsaciones, salto invalidado, persistencia/exportación y barrido real Room/SQLite con dispositivos concurrentes y repetición disjunta. Pendiente compilar/ejecutar sobre este HEAD; revisar esquema/migración y todas las referencias antes de promover. #174 sigue draft ajena. No fusionar WIP ni publicar hasta aceptación AN-001–013.

## #172 — Evidencia de avance observada, primera unidad (30/11/2026)
- Rama propia next: detector conservador de movimiento cercano con crédito continuo, evidencia opcional por evento visual, hash de sección y rango UTF-16 (no páginas, palabras ni comprensión). Migración Room 9→10 aditiva; históricos desconocidos. Codec v1 intacto para eventos sin evidencia, v2 para bloques mixtos; corrección manual no hereda avance. Exportaciones v2 incluyen evidencia/ausencia.
- Pruebas nuevas de detector, codec y exportación. Falta integrar invalidación de navegación explícita en los lectores, verificar las migraciones, agregar cobertura/relectura con memoria acotada, presentar resultados y auditar aceptación completa. No promover este WIP a #173 hasta completar esos puntos. No se toca main, #174 ni la CI activa de 48cd067e.
- Pendiente CI exacta de este incremento. No se afirma compilación ni aceptación física.

## #172 — Reparación compilación de agregación paginada (30/11/2026)
- HEAD 9c08892d: 7/7 workflows fallidos; calidad 46433925956, job 141900718289, acredita referencia Kotlin ensureActive sin resolver en ReadingPeriodicReports.kt:116, tanto debug como release. Se incorpora el import de la extensión de coroutines; no se elimina la comprobación de cancelación ni se modifica ninguna prueba. Nuevo commit pendiente de CI exacta.
- PR #174 permanece ajena en 20bf8ca7. Restan avance/relectura, auditoría AN-001–013/Conocimiento, controles finales y publicación. No declarar aceptación física ni publicar WIP.

## #172 — Estimación adaptativa en maquetación EPUB original (30/11/2026)
- ReadiumReadingViewport consulta geometría existente del documento EPUB mediante el evaluador JavaScript ya disponible. Devuelve solo tres números (inicio/fin aproximados y unidades visibles), no texto. Pondera palabras/ideogramas por área visible de las líneas; es estimación de contenido visible, no comprensión ni finalización.
- Límites conservadores: 4.096 nodos, 4 millones de posiciones UTF-16, 16.384 caracteres examinados visibles, 256 rectángulos por nodo y presupuesto temporal comprobado por bloques. Documento no medible/función no disponible devuelve desconocido y conserva fallback; no se sustituye por un total inventado.
- Solicitudes limitadas a una cada 2 segundos, reutilizando el muestreo existente; cache transitoria de 15 segundos, respuesta descartada si cambia página, motor, foco o estado. Se cancela/limpia al pausar. Coordenadas con prefijo readium separado de las nativas; no convierte offsets a CFI ni escribe posiciones.
- Pruebas permanentes: decoder numérico acotado y WebView real que comprueba seguimiento del texto visible al desplazar, invariancia de selección/DOM/scroll y fallback para nodo excesivo. Implementado, pendiente de CI del commit portador; no se acredita aún rendimiento físico.
- CI a69a61bb: regresión completa 46427244514 terminada 147/147 sin fallos/omisiones; paridad API34 reintento pendiente al preparar esta unidad. Cambios de horas/agregación permanecen en next 250de9b3 esperando el ciclo final agrupado. Sin publicación intermedia.
- Restan avance/relectura y revisión de aceptación Conocimiento/AN-001–013, gates finales y aceptación física A/B del propietario.

## #172 — Histórico calculado por páginas y ordenación en disco (30/11/2026)
- EffectiveReadingHistory visita páginas de 256 originales y correcciones, conserva cambios que entran/salen del período y evita materializar todas las revisiones. Consulta inicial de fecha más antigua también paginada. El adaptador between permanece solo para compatibilidad/pruebas; los cálculos de producción usan visita.
- ReadingSummary usa SQLite temporal privado para ordenar correcciones efectivas y contar sesiones distintas en disco, con caché SQLite limitada a 1 MiB y borrado en finally, también en error/cancelación. No cambia Room 9 ni transporte/backup, no recorta datos ni impone límite al histórico. Lectura transaccional; cada escritura del archivo temporal es síncrona por página para no mantener una transacción SQLite de hilo a través de una suspensión.
- ReadingAggregate une intervalos ordenados antes de dividir horas locales; respeta concurrencia, horas repetidas/ausentes, filtros y comparativa. Mantiene estado por libros, dimensiones y días de salida, no una lista por latido ni un conjunto completo de sesiones. Dashboard, informes y objetivos usan el mismo cálculo. Recuento de notas consulta solo identidad/libro/fecha por páginas, sin cargar su texto; histórico voluntario del informe también paginado.
- Selector de correcciones conserva como máximo 250 candidatos mediante cola acotada; comprobación de duplicado manual usa páginas. Originales, revisiones, sesión y evidencia exportable intactos.
- Pruebas añadidas: equivalencia con cálculo de referencia para solapamientos, modalidades, dimensiones, notas, comparación y DST; 250.003 eventos disjuntos generados en JVM, con tiempo de ejecución registrado; Room/SQLite real con 4.100 originales, correcciones movidas/excluidas, conteo de sesiones y páginas <=256; limpieza del temporal ante éxito/error y preservación del original. Implementado, pendiente de CI exacta; no afirmar medición física ni AndroidIDE.
- Incluye filtros horarios 844194b9. #173 a69a61bb conserva su CI en curso (paridad API34 reintenta descarga HTTP429; regresión completa pendiente al preparar este commit). Sin nueva ejecución manual ni publicación intermedia.
- Pendientes del alcance: adaptación del motor EPUB original Readium, avance/relectura y revisión final de Conocimiento/AN-001–013; validación física A/B por el propietario y gates finales antes de integrar/publicar.

## #172 — Filtros de horas locales (30/11/2026)
- Selector de horas del día, persistencia en filtros/vistas guardadas y configuración existente de informes periódicos. Hora vacía significa todas; no se permite aplicar selección vacía accidental. Los filtros exclusivamente horarios conservan obras históricas sin ficha de catálogo.
- Un único segmentador local corta intervalos en límites de hora y cambios de offset. Incluye ambas ocurrencias de una hora repetida, no inventa una hora ausente y contempla DST de 30 minutos. Los fragmentos solo existen en cálculo; no se escriben en Room ni reemplazan originales. Sesiones se siguen deduplicando por sessionId.
- Dashboard, comparativas, cartera, cartografía, diario e informes reciben el mismo recorte. Notas fechadas se filtran por su hora de creación; recuerdos históricos sin hora permanecen explícitamente desconocidos. Exportación original conserva intervalos completos cuando intersecan el ámbito horario. Exportación/corrección manual usa pertenencia por original o resultado corregido y todos los filtros; corregido el selector antiguo que solo restringía por libro.
- ReadingHourFilterTest: repetición/salto DST Madrid, media hora Lord Howe, pertenencia por período, originales intactos, reaplicación idempotente, sesiones y persistencia. Regresión UI de selección horaria tras recreación. ReadingPatterns conserva pruebas existentes con el mismo segmentador.
- CI de a69a61bb: calidad, startup, editor, renderizado, recorridos y job API36 correctos. Paridad API34 46427244638 falló antes de tests por Maven HTTP429 (Guava/JUnit/Hamcrest); reintento solicitado solo del job fallido 141877273479, mismo SHA. Regresión 46427244514 aún en curso al preparar este incremento. No cancelar ni duplicar.
- Implementación horaria pendiente de CI exacta. Restan agregación histórica acotada, adaptación Readium original, avance/relectura e integración completa con Conocimiento; aceptación física del propietario. No publicar intermedio.

## #172 — Idioma y época declarados (30/11/2026)
- 4be5eea818c9949b4f3efa03367b5abfdb70817f acreditado **7/7 workflows SUCCESS**. Regresión completa [46424726320](https://github.com/JavierRB35/Android_EReader/actions/runs/46424726320) terminó 144/144 sin fallos/omisiones; paridad [46424726399](https://github.com/JavierRB35/Android_EReader/actions/runs/46424726399) completa API34/API36. Calidad 46424726187: 305 casos JVM, 304 ejecutados correctos y 1 omitido externo; adaptación 4/4, captura 6/6. Corrección Atrás y viewport MOBI acreditados. Este resultado no acredita automáticamente los cambios posteriores de next.
- Añadidas dimensiones opcionales idioma y época, introducidas explícitamente desde Cartografía. No se infieren de autor/título/archivo. Identidad por SHA-256, revisión/escritor, edición obsoleta rechazada y tombstone al vaciar; kind BOOK_PROFILE reutiliza ReadingAnalyticsEdit y transporte/backup ya existentes, sin nueva tabla ni migración Room.
- Proyección de catálogo incorpora el perfil compartido; filtros combinables/vistas guardadas, cartografía e informes usan los mismos valores. Desconocido sigue Sin clasificar; tiempos de obras simultáneas se unen, no se suman. No se altera BookEntity ni originales.
- Pruebas permanentes: codec/identidad/revisión/tombstone, compatibilidad de filtros anteriores, desconocidos y unión temporal por idioma; consulta real Room sin cambiar esquema; editor UI; A/B simulado en SharedLibraryJourneyTest con perfil y tombstone. Compatibilidad: clientes sin soporte BOOK_PROFILE no deben declararse capaces de procesar estas ediciones; todos los dispositivos deben actualizarse a la entrega integral antes de la aceptación A/B.
- Este commit incluye exportación de correcciones 37cbed4f. CI nueva pendiente sobre conjunto. Pendientes de alcance: agregación histórica con memoria acotada, adaptación Readium original, métricas avance/relectura, filtros horarios, integración completa Conocimiento y aceptación física/AndroidIDE del propietario. No fusionar WIP ni publicar intermedio.

## #172 — Exportación explícita de correcciones (30/11/2026)
- Unidad independiente en next mientras #173 4be5eea8 ejecuta CI. No cancelar ni duplicar ese ciclo; inspeccionar su resultado antes de avanzar la PR.
- Exportación JSON de correcciones desde el mismo selector SAF: páginas de hasta 256 ediciones, snapshot transaccional temporal antes de escribir en proveedor. Cada registro conserva identidad, revisión/escritor, acción REPLACE/EXCLUDE/RESTORE y evento original intacto; documento separado del esquema v1 de eventos.
- Incluye la corrección si el evento original o el corregido cumple período/modalidad/libro/dimensiones: permite explicar desplazamientos entre períodos sin perder evidencia. Registra filtros y límites UTC en el documento. Ausencia de original aborta con aviso de sincronización; no omite silenciosamente registros ni anuncia éxito. Sin claves ni texto de anotaciones.
- ReadingCorrectionExportTest cubre movimiento entre períodos/modalidades, exclusión/restauración, filtros, identidad/revisión, 10.003 registros por páginas, fallo de destino y falta de evidencia. ReadingActivityStorageDeviceTest comprueba consulta paginada real Room y preservación original. Implementado, todavía pendiente de CI exacta.
- La medición adaptativa y corrección Atrás ya están en #173 4be5eea818c9949b4f3efa03367b5abfdb70817f. Pendientes de alcance: agregación histórica acotada, adaptación en Readium original, avance/relectura, filtros horarios/idioma/época, integración #174 y gates. Aceptación física del propietario sin inventar. Sin publicación intermedia.

## #172 — Medición adaptativa y cierre del diccionario (30/11/2026)
- El propietario reitera continuidad hasta publicación oficial del alcance completo. Sin publicaciones intermedias ni nuevo agente competidor. HEAD previo #173 6dd69d6: 6/7 SUCCESS; la regresión 46419411676 terminó FAILURE (142/143, cero omisiones), único fallo AutomaticDictionaryGestureDeviceTest: Atrás dejó visible el panel. La selección de borde tardó ~22 minutos pero terminó; no se canceló la ejecución.
- Corrección en rama propia: NativeSelection consume únicamente tecla Atrás cuando tiene panel, comparte cierre/limpieza de selección con OnBackPressedDispatcher y no reactiva un rango suprimido por un callback tardío del clasificador. Conserva la prueba de gesto real y añade regresión determinista de tecla/selección/callback tardío. Debe validarse en CI; no se afirma causa de plataforma definitiva.
- Estimación adaptativa local EPUB nativo/MOBI: solo texto del layout visible (máximo 16.384 caracteres por observación), unidades por palabras/ideogramas, presupuesto conservador 30–300 segundos; base orientativa 180 unidades/minuto, margen 1,75 + 15 segundos. Ajuste suavizado solo con desplazamiento cercano hacia delante, interacción reciente y tiempo acreditado continuo; descarta saltos, retrocesos, pausas, cambios de reloj y cadencias inverosímiles. No guarda texto ni lo envía; no cambia posiciones.
- Mantiene el rótulo VISUAL_ESTIMATED: no mide atención/comprensión ni prueba avance completado. Readium con maquetación original sin superficie textual nativa mantiene fallback explícito 180 segundos; adaptación en esa superficie sigue pendiente. Un cambio de layout sin interacción no puede reactivar la captura. Escucha conserva callbacks TTS y nunca aprende del texto.
- Pruebas nuevas AdaptiveReadingEstimateTest (cantidad visible, límites, aprendizaje/rechazo, Unicode), ReadingCaptureSessionTest (sin relleno retroactivo, layout inactivo, escucha), comprobación de viewport sin mutar scroll/selección en recorrido MOBI. Pruebas anteriores conservadas. Implementado, CI pendiente del nuevo HEAD.
- Pendientes de publicación: memoria acotada en agregación histórica, cobertura adaptativa Readium original, métricas avance/relectura, filtros horarios/idioma/época, exportación explícita de correcciones, integración integral #174, CI exacta y aceptación física A/B/AndroidIDE del propietario. Continuar hasta publicar APK firmada/versionada/checksum verificados; no afirmar cierre con esta unidad parcial.

## #172 — Corte verificable 30/11/2026 13:53 Europe/Madrid
- Código de PR #173: `6dd69d6b3039e2358b5546b1a18ead306ec5fd27`, árbol `70bafd45c0b9dd8defc310be28004943d984953e`. Merge sintético probado `7b3ffb1d1be5adc9dc235e283023711dbe2d5d61` tiene ese mismo árbol; base main `3b23a3865c4d0a07c546f752ea6d6541efbb8ff0`. PR sigue draft; no fusionada ni publicada.
- **6/7 workflows SUCCESS; uno en curso**, todos para ese HEAD: [calidad](https://github.com/JavierRB35/Android_EReader/actions/runs/46419411693), [editor](https://github.com/JavierRB35/Android_EReader/actions/runs/46419411634), [renderizado](https://github.com/JavierRB35/Android_EReader/actions/runs/46419411648), [recorridos](https://github.com/JavierRB35/Android_EReader/actions/runs/46419411791), [startup](https://github.com/JavierRB35/Android_EReader/actions/runs/46419411907), [paridad API34/API36](https://github.com/JavierRB35/Android_EReader/actions/runs/46419411775). [Regresión completa 46419411676](https://github.com/JavierRB35/Android_EReader/actions/runs/46419411676), job 141850375798, IN_PROGRESS; último progreso visible 59/143, 0 fallos/omisiones. No confundir progreso con éxito. Se deja terminar, sin cancelar ni duplicar.
- XML descargados de Actions: JVM 70 suites, 298 casos, 297 ejecutados sin fallos/errores y 1 omitido (DictionaryLiveServiceTest, servicio externo). ReadingHistoryExportTest 6/6, ReadingPatternsTest 4/4; startup 82/82; editor 3/3; recorridos 4/4, sin omisiones en estos últimos. Logs de paridad: API34 22/22 y API36 7/7 sin fallos/omisiones. Python de preparación CI: 11/11 (seis nuevas guardas).
- API36 acredita foco estable antes de ejecutar las mismas siete pruebas. La recuperación de ANR no se activó en este run sano: esa rama está cubierta por pruebas simuladas y por el diagnóstico previo, no por una recuperación forzada en este dispositivo. Ninguna aserción funcional fue relajada.
- Avance funcional validado: exportación por páginas sin colección global (caso sintético 250.003 eventos); acceso a relaciones canónicas desde Conocimiento/ficha; incorporación de #178/P0 y #176 desde main. La rama ajena #174 continúa intacta; integración integral aún pendiente.
- **Bloqueo de cierre AN-001–013:** `EffectiveReadingHistory.between` todavía reúne el historial efectivo completo para dashboard/informes; `ReadingCaptureSession` mantiene 180.000 ms fijos para lectura visual; faltan adaptación al contenido/ritmo, avance/relectura, filtros horarios e idioma/época, exportación explícita de correcciones e integración completa #174. La CI de lo implementado no sustituye estos requisitos.
- Continuación: comprobar primero final de 46419411676 y HEAD/base exactos; si falla, inspeccionar su evidencia antes de cambiar/reintentar. Después resolver los pendientes con pruebas permanentes. Este commit solo actualiza documentación en la rama propia next, sin mover HEAD de #173 ni provocar CI redundante. A/B físico, AndroidIDE y proveedores reales siguen pendientes del propietario; ningún servicio/coste nuevo ni borrado de datos. Sin APK intermedia, firma ni aceptación inventadas.

## #172 — Continuación GitHub y verificación integral (30/11/2026)
- Verificación de e7eaf1a2518ab73dacf15631c098c857cc92b1c6: calidad 46417050362 SUCCESS (compilación debug, pruebas instrumentales compiladas, release sin firmar y JVM); ReadingHistoryExportTest XML tests=6, failures=0, errors=0, skipped=0. Caso 250.003 eventos 0,436 s en ese runner (no es benchmark físico ni medida de heap). Startup 46417050579 y renderizado 46417050354 SUCCESS.
- Corrección de test: 46417050322 falló por AmbiguousViewMatcherException: el texto del buscador y la tarjeta coinciden. El clic se limita ahora al RecyclerView, preservando creación/relectura/identidad/motivo y conservación de notas.
- API36 46417050270 job 141842289009 reproduce cuatro fallos de foco. Artefactos del intento previo 15371175680 y del nuevo job acreditan ANR de Launcher3 antes de instrumentación (10:39:20 y 12:20:40 UTC), ventana actual Application Not Responding: com.android.launcher3. Preparación CI nueva: únicamente emulador verificado API36, recuperación del launcher una vez ante ese foco exacto, siete observaciones estables, error si recurre o si hay ANR de otra app. Se archiva diagnóstico; nunca se repiten ni omiten aserciones. Seis pruebas Python con adb simulado cubren guardas, recuperación y fallos. Validación nueva pendiente.
- Recorrido 46417050375 falló antes de ejecutar tests por HTTP429 de Maven (JUnit/Hamcrest). No relanzarlo mientras se prepara el nuevo HEAD corregido.
- Base analítica next `7849c91142776bce44d263d855f34136359bbf24`; incorpora main `3b23a3865c4d0a07c546f752ea6d6541efbb8ff0` mediante commit de dos padres, conservando P0 #178, diccionario #176, pruebas y notas. No se toca ninguna rama ajena ni se publica APK intermedia.
- Exportación CSV/JSON: páginas Room de hasta 2048 eventos, escritura progresiva sin lista/índice global del historial, snapshot transaccional a caché privada y copia al destino SAF fuera de la transacción. Se conserva esquema v1, filtrado, orden, identidad, intervalos completos y protección CSV. Caché temporal eliminada en finally; cualquier fallo/cancelación se informa sin declarar éxito. La API de listas conserva validación de conflictos para entradas no confiables.
- Pruebas permanentes nuevas: equivalencia byte a byte paginado/lista con empates y escapes, 250.003 eventos sintéticos generados por páginas con comprobación de escritura antes de la siguiente carga, fallo de destino y paginado Room real. Estas pruebas NO acreditan todavía consumo máximo de memoria de toda la app ni Drive físico.
- Conocimiento: menú general y opciones de anotación llaman al único AnnotationRelationsDialog, con anchorId para la ficha. Regresión UI crea vínculo canónico, relee motivo y conserva ambas notas. #174 notificada; su rama permanece intacta y su integración completa sigue pendiente.
- Evidencia previa: #173 `1affbbaa59e417037f4481cea50daf7a64240e8b` 6/7 workflows SUCCESS; run 46394046039 intento 2, job 141788493859: 4/7 pruebas API36 fallan por foco, incluida automaticHistoryPersistsOnClosingVisibleMobi. Los logs inspeccionados no acreditan por sí solos la causa launcher. No reintentar a ciegas ni relajar aserciones. CI del nuevo HEAD pendiente.
- Alcance abierto AN-001–013: agregación histórica del dashboard/informes aún materializa eventos; captura todavía usa inactividad fija (180 s) sin adaptación a contenido visible/ritmo; faltan avance/relectura, filtros horarios/dimensiones idioma/época y exportación explícita de correcciones. No declarar alcance completo, fusionar a main ni publicar hasta resolver y validar. Aceptación física A/B y AndroidIDE corresponde al propietario; no inventarla.

## #172 — Análisis de lectura (29/11/2026)
- Incremento 29 independiente en rama next: medias móviles de 7/30/90 días sobre días registrados, puntos en extremos de los grupos del gráfico, cobertura explícita y recorte a filtros; sin imputar ceros ni anticipar observaciones. UI Patrones y los informes usan el mismo cálculo. ReadingPatternsTest cubre ventanas, huecos y exclusiones. HEAD #173 1affbbaa observado 6/7 verdes y 1 en curso; no alterar ese HEAD mientras CI. Integrar next mediante fast-forward después de acreditar los controles y coordinar #174/#176. No publicar intermedio; mandato integral confirmado.
- Incremento 28: regresión A/B ampliada a recuerdos sin fecha y relaciones de anotaciones, ocultación/restauración; prueba de UI de guardar/aplicar vista y persistir favoritos al recrear. Informes muestran recuento separado de recuerdos fechados y sin fecha, nunca imputan minutos. Exportación original disponible aunque todas las sesiones estén excluidas. Preparar CI de incrementos 25–28. #174 debe reutilizar AnnotationRelationsDialog; no fusionar ni publicar aún.
- Incremento 27: contrato único AnnotationRelation, enlaces manuales entre IDs de anotación persistentes, motivo, edición/baja, ocultación reversible si una anotación va a papelera, sincronización por revisiones Room/SAF/ZIP; selector y búsqueda desde Cartografía. Punto público AnnotationRelationsDialog.show(activity,db,anchorId) listo para reutilizar por #174 en Conocimiento sin segunda tabla ni tocar rama ajena. CI y acceso directo desde Conocimiento pendientes.
- Incremento 26: histórico voluntario no medido, con fecha exacta nullable y contexto libre, edición/baja, misma reconciliación Room/SAF/ZIP. Registros desconocidos visibles como tales, nunca generan eventos, minutos ni días de actividad. Prueba de codec y separación; integración en informes de cobertura pendiente. CI pendiente.
- Incremento 25: filtros combinables por autor, categoría, etiqueta, colección, estado, formato y favoritos; alcance coherente en dashboard, comparativas, diario, cartera, exportación original y reportes manuales/periódicos. Vistas nombradas locales (hasta 50), restauran período relativo/custom, libro, modalidad, dimensiones y gráfico/tabla. Sin alterar catálogo. HEAD previo 9fd7413: 7/7 CI verdes, incluido startup corregido. #174 sigue 6/7, no intervenir rama ajena; relaciones entre anotaciones pendientes de su coordinación. Nuevo CI pendiente.
- Incremento 24: indicadores de intensidad observada, continuidad registrada, media de últimos 7 días observados, patrones por día de semana/mes/hora local, mismos datos en informes. Distribución horaria sobre unión de intervalos, corta en transiciones de zona (DST incluso 30 minutos), sin rellenar ausencias con ceros ni afirmar estacionalidad causal. ReadingPatternsTest verifica cobertura y conservación temporal. Pendiente serie de medias móviles, filtros horarios y restantes dimensiones/AN.
- Incremento 23: fallo startup 46384680737 (79/80 pruebas, namedOriginalsKeepReadableNamesAndReuseByHashWithoutOverwriting): TestStore.create devolvía modifiedAt=null mientras list incluía fecha real; ambos retornan ahora metadatos coherentes, sin relajar aserción. Paginación Room por clave estable id y (startMs,id), sincronización local sin dao.all ni segunda copia completa de eventos verificados, diario en páginas de 50 días; prueba instrumental de fronteras y empates. La agregación histórica todavía materializa el resultado efectivo completo y el conjunto de IDs verificados; no certificar memoria ilimitada. CI nuevo pendiente.
- Incremento 22: prueba instrumental A/B de objetivo/tombstone, relaciones y corrección de historial con evidencia original y rechazo de edición obsoleta; informe periódico enlaza archivo por configuración y fecha de período, publica primero contenido y luego puntero, retira solo archivos privados propios tras éxito, evita atribuir bytes nuevos a fecha antigua y solapar diálogos. CI pendiente.
- Incremento 21: informes periódicos opt-in semanal/mensual, formato Markdown/XLSX/PDF, ámbito de libro/modalidad y zona capturados, WorkManager local único, período cerrado y última copia privada reemplazable de forma atómica. Exportación manual SAF, cancelación, sin red ni envío automático. Comparte motor de informes con exportación manual; fechas de calendario probadas. Preferencias de programación por dispositivo deliberadamente, no crear informes duplicados en Drive. CI pendiente.
- Incremento 20: relaciones intelectuales manuales entre obras identificadas por SHA-256, motivo editable, eliminación por tombstone y reconciliación/backup mediante revisiones existentes. No duplica ni altera relaciones de anotaciones de #174; integrar posteriormente las de Conocimiento. Prueba JVM de identidad simétrica, borrado y validación.
- Incremento 19: corrección manual de eventos (reemplazar fecha/duración conocida, excluir, restaurar) mediante revisiones sincronizadas sin editar evidencia original; vista efectiva para dashboard, objetivos e informes con movimiento entre períodos, persistencia y respaldo de correcciones mediante v9. Exportación granular conserva originales (pendiente exportar correcciones por separado). Lista de edición acotada a 250 recientes en el período, reducible por filtros. Pruebas JVM de overlay/undo y conservación. CI pendiente.
- Incremento 18: Room v9 aditivo, registro de objetivo compartido con revisión y escritor, resolución determinista, comprobación de edición obsoleta, tombstone al borrar, integración en snapshot y respaldo previo ZIP. La UI sustituye preferencias locales por Room (ofrece datos legacy solo cuando no hay registro compartido). Prueba de migración v7→v9 ampliada. Se conserva historial inmutable. #174 notificada para reservar la migración y reutilizar sus relaciones de anotaciones. CI pendiente.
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

## #177 — Retirada local independiente (30/11/2026)
- Rama `fix/177-selected-local-eviction`, base c5f09516. Reporte físico: retirada de 1 libro bloqueada por error genérico de comprobación. Causa estática acreditada: `evictSelection` exigía `publishImports.errors.isEmpty()`, incluso cuando la publicación tenía una advertencia de compactación ajena al seleccionado. El activador exacto en el dispositivo no se conoce.
- Retirada explícita: inventario y comprobación SHA-256/tamaño de seleccionados, sin exigir publicación general cuando ya existe recibo recuperable; si falta, publicar únicamente hashes faltantes y volver a verificar el lote. Si inventario incompleto impide deduplicación segura del ausente, conservar todas las copias. Mantener metadatos Room, sincronización aparte y contrato de verificación de todos los seleccionados antes del primer borrado. Importación y legado conservan guardias estrictas; no se toca Drive real.
- Prueba instrumental `SharedLibraryJourneyTest.localEvictionChecksOnlySelectionDespiteUnrelatedErrors` incluida en gate startup existente: selección única/múltiple, errores técnicos ajenos, escritura denegada, original corrupto/ausente y reparación, conservación de progreso/nota y recuperación. CI, APK y físico pendientes. #173 coordinada; no modificar rama activa.



## #175 — Diccionario automático (30/11/2026)
- PR #176, rama `feature/automatic-word-dictionary`. HEAD 646ddd24: cinco gates SUCCESS (46381132504, 46381132412, 46381132407, 46381132335, 46381132430), corregida colisión Java en caché de definiciones. No equivale aún a aceptación funcional.
- Siguiente incremento: decorador ReadiumDictionaryCallback, una sola asignación del callback en EpubReaderActivity, sin cambiar captura #173 ni su rama; coordinación registrada en #173. Panel nativo EPUB/MOBI y maquetación original Readium; consulta Wikcionario sin claves, caché acotada. Pruebas específicas de pulsación larga, Back, definición renderizada y cancelación incorporadas al gate de paridad (antes solo se compilaban).
- Pendientes del nuevo HEAD: controles obligatorios, consulta API real y aceptación física. No fusionar ni publicar WIP. Tras validación, integrar y publicar versión creciente con firma/checksum y enlace directo.

- HEAD f6e8f3e3: cuatro gates verdes; 46383628217 y 46383628122 fallaron por la misma aserción de gesto: XML del artefacto 15360351882 acredita selección «rijoso» correcta, panel ausente (línea 43); 46383628203 falló por HTTP 429 al descargar JUnit/Hamcrest, no por aserciones. Corrección: observación de rango nativo desde attach/pre-draw, independiente del ActionMode asíncrono, supresión tras cierre y limpieza al desmontar. Prueba de gesto íntegra con mensajes de diagnóstico. Nuevo gate Dictionary live service acceptance usa cliente de producción para rijoso/ávido/rijosos y archiva XML de resultados; los tests normales no dependen de red. No se ha acreditado aún la respuesta API ni la corrección en emulador. No fusionar hasta CI verde y prueba real. 

- 30/11: HEAD 3d77da6e acreditado 8/8, incluida regresión integral reintentada 46393186683 (job 141788375411) y consulta real 46393186703. Back colapsa rango sin cerrar lector; paridad API34/API36 verde. Físico pendiente. Integración con P0 #178 conserva ambas entradas; validar combinación.

## #182 — APK: recepción de importaciones Windows masivas (02/12/2026)
- Evidencia real: APK 0.1.269, Drive 526 EPUB, 66 envíos PC y único estado inicial con 0 libros. Primer ZIP real íntegro: ocho títulos/autores/miniaturas JPEG, SHA y CRC correctos; nombres/tamaños de sus originales coinciden con Drive. No se conoce todavía la excepción SAF concreta del equipo. No editar datos privados ni borrar ZIP existentes.
- Continuidad en PR #187 (rama propia; control funcional anterior cancelado, no fusionado). Apertura/refresco/sync solicita recepción; Ajustes muestra diagnóstico persistente por carpeta y permite ejecutar directamente un lote sin depender de la cola. Cadena WorkManager v2 resetea backoff legado y distingue progreso de error, sin esperas crecientes entre lotes sanos. Búsqueda original prioriza nombre exacto manteniendo SHA y tamaño obligatorios; un candidato inaccesible no oculta otro legible, ni autoriza duplicado.
- Regresión Android: 66 lotes, 526 originales sintéticos, tamaño SAF desconocido, solo 526 verificaciones de bytes, catálogo A/B y títulos/autores completos, sin duplicados. Conserva pruebas de portadas y handoff Python real, integridad, estados de lectura y bajas. Controles del nuevo HEAD y aceptación física aún pendientes. No fusionar hasta CI verde; no reimportar desde Windows.

## #172 — continuidad 30/11/2026, agente único
- HEAD anterior d7623eb3: 6/7 controles verdes, 46438139743 cancelado tras 67/153 sin fallos informados; reintento individual solicitado. No se repiten controles verdes. Main f959c07d incorpora #179; reconciliar esquema de estados y analítica antes de fusión.
- Incremento independiente en rama next: índice SQLite privado de IDs verificados para reconciliación de bloques de historial, memoria acotada por página, limpieza en finally, replay de bloques cacheados a Room para no depender de una restauración previa. Prueba instrumental de 8193 IDs y limpieza añadida; CI pendiente. No se afirma escalabilidad integral del ZIP.
- SIGUIENTE EJECUCIÓN: comprobar reintento exacto; investigar cualquier bloqueo de instrumentación; integrar main sin perder migración #179 y validar compatibilidad de bases; completar ZIP acotado y captura diferenciada. Criterio: gates pertinentes verdes sobre HEAD integrado, sin pérdida de historial, sin duplicados. Si CI sigue activo, avanzar en ZIP o modalidades en rama propia next. Sin publicación parcial.

- Reproducción masiva de Room en lotes de 256 con detección de colisiones por consulta agrupada; transacción completa preservada incluso cuando el conflicto está en la última página. Nueva regresión con 521 filas, replay y rollback. CI pendiente.


## #179 — Estados de lectura (30/11/2026)
- Rama propia `feat/179-reading-status`, base 3b23a386; #173/#174 informadas del alcance y migración. No tocar ramas ajenas. Si se integra primero, la migración de analítica WIP deberá ser v8→v9.
- Cinco estados en ficha/filtros; PENDING y FINISHED conservan códigos, WANT_TO_READ es nuevo. Favoritos independiente. Transición al abrir/leer conserva criterio anterior; edición actualiza solo estado. Descarga/revinculación/importación existente y edición bibliográfica/favoritos también actualizan únicamente campos propios para no sobrescribir un estado concurrente. Causa detectada: restauración previa no reconciliaba estados de fichas existentes. Nuevo campo versionado Room v7→v8, codec aditivo y reconciliación por hash/fecha con desempate determinista; las copias históricas sin fecha no degradan decisiones versionadas. Dispositivos antiguos no entienden el nuevo estado: actualizar todos para usarlo.
- Pruebas JVM de codec/filtros y emulador Room/migración/recorrido A/B sintético, UI de filtros y ficha. CI y APK pendientes; físico Drive A/B pendiente. El esquema 8 generado por KSP debe incorporarse desde CI antes de fusión.



- #172 integración #179: esquema 8 oficial conservado; migración 8→9 añade actividad, evidencia y ediciones. Pruebas desde v7 y v8 publicado conservan estado versionado, favoritos, posición y evidencia; pendientes CI. Esquemas previos WIP no publicados se sustituyen, no se degrada ninguna instalación oficial.


## #172 — Orden vinculante de cierre y consolidación (30/11/2026)
- Inventario cerrado, secuencial y verificable: `docs/qa/reading-analytics-closure-172.md` (C01–C12, trazabilidad AN-001–013). Sustituye la dispersión de pendientes históricos sin recortar alcance.
- Única rama activa `feat/reading-analytics-172`, PR #173. La rama next queda congelada, preservada como referencia; no más commits allí. El árbol consolidado conserva 2b5a3658 y main f959c07d. 6/7 controles del antiguo d7623eb3; regresión cancelada, no acreditada. No repetir innecesariamente suites completas ni relajar controles.
- SIGUIENTE EJECUCIÓN: cerrar C01 (esquema Room 9 auténtico, migración desde v8 oficial y v7, replay atómico), evidencia focalizada y registro. Después seguir orden C02–C12. Sin cambios funcionales nuevos en esta sesión de planificación.

## #172 — C07: reconciliación con main y desbloqueo CI (03/12/2026)
- HEAD anterior 67cc8c2634f23295aaa9b5c4495dac730c054c9d: nueva regresión gráfica/tabla, período/obra y persistencia de vista tras nueva Activity; no ejecutada. Actions REST y check-runs devuelven 0. PR REST `mergeable_state=dirty`; main real 5b072ba1040cbc3202d9512939141c0d54aa3a98, 53 commits desde f959c07d. Se integra ese main por merge de dos padres en la rama exclusiva, conservando ambas historias y cambios de biblioteca publicados.
- Resolución semántica en SharedLibrary: los envíos PC conservan validación estricta, filtro de altas y bajas y restoreJson filtrado; las copias ordinarias usan restoreArchive con replay acotado. Historial pendiente bloquea retirada de paquete de recuperación. El esquema ampliado no permite introducir historial/ediciones mediante handoff PC; nueva aserción instrumental. No se toca main, Drive real ni rama Windows. Documentación, pruebas y workflows de main conservados.
- INICIO #7370299310. C01–C06 acreditados históricamente; C07 abierto, 6/12. SIGUIENTE: comprobar mergeability y disparo CI sobre el merge exacto; verificar nueva prueba de dashboard, trazas SelectionEdgeQA y protección de handoff. Falta evidencia visual tableta; no fusionar/publicar parcial.

## #172 — C07: pruebas del panel acreditadas y candidato tableta (03/12/2026)
- Candidato 6218a8d1: quality 47053813547/artefacto 15694401336, XML 347 tests, 0 failures, 0 errors, 1 skip global; ReadingDashboardViewTest 5/5, ReadingAggregateTest 4/4. Startup smoke 47053813517/artefacto 15694632392, XML 110/110 sin skips: ReadingDashboardDeviceTest 5/5, chartTableDrillDownAndSavedViewSurviveNewLaunch (8.846s), bookShortcutDoesNotOverrideSelectionAfterRecreation (2.847s), filteredExportUsesRoomSnapshotAndPreservesOriginalBoundaries (0.028s), Windows handoff y 66 lotes superados. Evidencia por XML descargado, no mera compilación. C08 evidencia anticipada reutilizable del mismo SHA: ReadingInsightsTest 4/4, HistoricalReadingTest 1/1, ManualReadingTest 2/2; no es cierre de C08 ni acredita recorrido UI, edición/sync completos.
- API36 47053813499/job 144072081979 falló en preflight antes de instrumentación. Artefacto 15693682333: ventana enfocada `Application Not Responding: com.android.systemui` (no app). No relajar detector de ANR; reintento focalizado de ese job cuando termine workflow. Regresión general 47053813515 aún activa al preparar este incremento.
- Validación tableta preparada: startup conserva la suite original y ejecuta, en el mismo emulador aislado QA, el recorrido gráfico/tabla/fecha/obra/vista guardada a 1200x1920, 240dpi. El test exige ancho real >=600dp, tres filas horizontales de dos controles completos, sin solapes ni elipsis; archiva tres PNG (filtros, gráfico, tabla), salida instrumentación y resolución. No acredita hardware físico ni resultado hasta ejecución y revisión visual. No añade servicio, dependencia ni runner. INICIO #7370551032. C07 abierto, 6/12. Publicar este candidato solo cuando controles anteriores terminen sin interferir, respetando SHA esperado; acreditar test tableta y regresión antes de continuar C08.

## #172 — 03/12/2026: tableta y bloqueo de selección
- API36 reintento SUCCESS; 6/7 workflows verdes en 6218a8d1. Regresión 47053813515 cancelada a los 50 minutos, 80/176 sin fallos previos. Artefacto 15695913282: arrastre inferior completo; superior última fase edge-move 07:02:31 UTC, sin center-move. Hipótesis concreta: ActivityScenario.onActivity espera idle global mientras autoscroll publica frames; se sustituye únicamente la observación durante arrastre por runOnMainSync, conservando aserciones y eventos reales, y se añaden fases edge-injected/edge-asserted para distinguir inyección de espera. Causa aún no confirmada. Se activa candidato tableta previo junto a este ajuste; C07 abierto, 6/12. Sin cambios productivos.

## #172 — C07: regresión completa acreditada, ajuste de evidencia visual (03/12/2026)
- HEAD ce2d1f80bf1cdfeb41d290b7cbbae01de9e067b2: 7/7 workflows SUCCESS; XML regresión 47063259368/15697867408 176/176, 0 fallos/errores/skips; SelectionEdgeScrollDeviceTest inferior 3.961s y superior 3.953s, ambos SUCCESS; dashboard 5/5, exportación Room 0.029s. Startup 47063259385/15698746760 110/110; test adicional tablet 1200x1920/240dpi 1/1 en 9.738s; quality 47063259442/15698781202 347 casos, 0 errores/fallos, 1 skip global. Validación funcional tablet correcta, filtros en dos columnas sin truncamientos/solapes por aserción. Inspección visual real de PNG: filtros y tabla visibles, pero chart.png idéntico a filters.png (SHA256 d701eeb110d6a17e06624208959cffea02d0081ceadf1214d0db27e5519c0356), sin gráfico visible. No se acepta prueba visual incompleta pese al verde.
- Ajuste C07: indicador principal antes de herramientas, 14 acciones secundarias en dos columnas en tableta (móvil mantiene una); preserva todos los manejadores y textos. Captura centrada en elemento medido, exige visibilidad completa, espera dos frames y rechaza PNG duplicados. No se alteran datos, métricas ni criterios de prueba. C07 sigue abierto solo por validación del ajuste visual; repetir gates automáticos del nuevo SHA, no reintentar verdes del anterior.
- C08 evidencia reutilizable: Insights 4/4, Historical 1/1, Manual 2/2; BookDetailLaunchTest.readingStatusDialogSavesNewAndRenamedStatuses, SharedLibraryJourneyTest.readingStatusReconcilesAcrossExistingDevicesAndOfflineEdits y analyticEditsConvergeAndPreserveRawHistory acreditados en XML 176/176. Revisar recorrido histórico/diario y registro voluntario extremo a extremo al cerrar C07, sin inventar fecha/tiempo. INICIO #7372105362; 6/12 (50%). No publicar parcial.

## #172 — preparación C08 (03/12/2026)
- Candidato dependiente del cierre C07, sin declarar este cerrado. Amplía ReadingDashboardDeviceTest con recorrido UI de histórico voluntario: fecha desconocida, edición con fecha explícita, retirada con tombstone, cero minutos inventados, registro manual exacto de 17 minutos y reintento sin duplicado; usa Room aislado. Amplía analyticEditsConvergeAndPreserveRawHistory para editar recuerdo en B, sincronizar A/B, borrar y rechazar resurrección obsoleta; sesión manual conserva intervalo exacto en ambos. Pruebas escritas, pendientes de compilación y ejecución. No altera código productivo, datos reales ni criterios C07. SIGUIENTE tras cierre C07: acreditar este incremento, completar cartera/diario y valorar cobertura biográfica; no afirmar cierre por pruebas escritas.

## #172 — Cierre C07 e inicio C08 (03/12/2026, 14:06 CET)
- C07 CERRADO, evidencia exacta 7ac7ce59046a346268777b18b6a31f9648c008fb: 7/7 workflows SUCCESS; regresión 47065967986/15699653229 176/176; startup 47065967906/15699797643 110/110; tableta 1200x1920/240dpi 1/1 en 9.138s; JVM 47065967889/15699412859 347 casos (346 ejecutados correctos, 1 skip global, 0 errores/fallos). Se inspeccionaron los tres PNG: filtros y 14 herramientas en dos columnas, indicador principal visible, gráfico con barras 1/2 minutos y tabla sin barras; tres SHA256 distintos, no duplicadas. Evidencia visual válida en emulador, aceptación física pendiente. Se conserva el registro previo de corrección de captura y selección; no repetir controles del SHA ya verde.
- C08 EN CURSO: se incorpora candidato preparado 84770460f9ec69baa4517a0bd918581edd2fcf72, histórico voluntario UI crear/editar/borrar y sesión manual sin duplicidad, convergencia A/B y protección tombstone. Main real d4f18413285e1591297237e541420c3fe7076225 añade 4 commits de #177: 9 archivos, 6 solapados; integración no destructiva, merge de dos padres preserva retirada diferida, foreground y verificación previa de originales. Sin cambiar main ni ramas ajenas. CI del candidato integrado pendiente; no afirmar cierre C08. SIGUIENTE: acreditar UI e histórico A/B del SHA integrado; completar cartera, diario y biografía según inventario, cerrar C08 antes de C09. 7/12 (58,3%). INICIO #7379347408. Reserva anterior #7374633239 rectificada tras verificar ejecución completed y ausencia de escritor activo. No APK parcial.

## #172 — preparación C08: recuerdos anteriores al registro medido (03/12/2026)
- Defecto comprobado por lectura de código: `ReadingDashboardView.window(HISTORY)` arranca en el primer evento medido, pero `HistoricalReadingDialog` aplicaba ese límite a recuerdos con fecha explícita. Un recuerdo más antiguo podía desaparecer tras guardar, aunque siguiera persistido; además, las obras elegibles no respetaban filtros de catálogo avanzados.
- Candidato dependiente de 675962ab: `HistoricalReading.visibleIn` conserva fechas desconocidas y bajas; vista de todos los recuerdos independiente del período medido, conserva filtros por obra/catálogo; el modo Histórico abre todos por defecto y guardar/editar una fecha fuera del período revela el recuerdo sin inventar tiempo ni ampliar los indicadores. Orden cronológico de fechas conocidas, desconocidas al final. Nueva regresión JVM y ampliación del recorrido UI con fecha 1965, cambio de filtro, edición/borrado y conservación de cero minutos ficticios. Sin cambios de esquema, datos reales o servicios.
- C08 abierto. Pruebas escritas, no compiladas/ejecutadas en este incremento. No mover HEAD mientras gates del candidato integrado sigan activos. Tras verificar CI, corregir defectos acreditados y activar este candidato con SHA esperado; completar cartera y diario/biografía antes del cierre C08. C07 cerrado históricamente; aceptación física pendiente.

## #172 — C08: regresión acreditada y cierre funcional preparado (03/12/2026)
- HEAD 675962ab1299bd6c7c4b6600589c5cd1226bf60b: 7/7 workflows SUCCESS; XML regresión 47113092870/15723024019: 178/178, 0 fallos/errores/skips; startup 47113092792/15724227477: 112/112, tablet 1/1 con PNG distintos; JVM 47113092811/15722408191: 347 casos, 346 correctos, 1 skip global, 0 fallos/errores. XML inspeccionados: voluntaryHistoryDialogPreservesUnknownDatesAndManualTime 8.901s (startup 10.395s), analyticEditsConvergeAndPreserveRawHistory 0.277s (startup 0.480s), retirada diferida #177 0.025s (startup 0.053s), chartTableDrillDownAndSavedViewSurviveNewLaunch 9.218s (startup 9.599s). Se acredita creación, edición y baja de recuerdos, fecha desconocida, sesión manual exacta sin duplicado y reconciliación A/B con tombstone, conservación de originales y regression C07. No repetir estos workflows en el mismo SHA.
- Siguiente candidato incorpora corrección histórica ya preparada 5c7daa0178f9dd88e69166a03791be1d182092ba (recuerdo anterior al horizonte medido, filtro de fechas separado, fecha 1965) y nueva prueba instrumental `portfolioAndDiaryDistinguishCatalogueStateFromObservedActivity`: catálogo sintético aislado mediante autor único, cinco estados con dos obras observadas y tres sin registros, nota de referencia en día sin tiempo medido, drill-down por fecha y conservación del filtro bibliográfico; verifica que no se alteran los estados. Limpia solo IDs sintéticos y restaura preferencias. La nueva prueba no está compilada ni ejecutada todavía. C08 EN CURSO, 7/12 (58,3%); si las pruebas del candidato pasan, revisar criterios del inventario y cerrar C08 antes de C09. INICIO #7379890652. Sin tocar main, ramas ajenas, datos reales, dependencias o servicios; aceptación física y APK final pendientes.

## #172 — C08 CERRADO, C09 iniciado (03/12/2026)
- C08 acreditado en cb0a84dfb04de43ba65d6ab3ce0e7221718b836b, 7/7 workflows SUCCESS. XML regresión 47116757110/15725243572: 179/179, 0 errores/fallos/skips; startup 47116757127/15724838381: 113/113, tablet 1/1 9.015s; JVM 47116757052/15724513325: 348 casos, 347 correctos y 1 omitido global, 0 errores/fallos. Recorrido cartera/diario 6.019s (startup 4.954s), histórico voluntario 11.408s (startup 9.348s), edición analítica A/B 0.427s (startup 0.302s); HistoricalReadingTest 2/2, ManualReadingTest 2/2, ReadingInsightsTest 4/4. Los cinco estados y cobertura no alteran estados, nota sin tiempo no se penaliza, recuerdo fechado en 1965 accesible fuera del horizonte medido sin fabricar minutos, fecha desconocida conservada, sesión manual exacta sin duplicado, borrado sincronizado. Scriptura 47116757158 ambos jobs SUCCESS; captura móvil del propietario mostraba progreso obsoleto. No repetir verdes de este SHA. 8/12 (66,7%).
- C09 EN CURSO: JVM acreditado en mismo SHA: ReadingBibliographicProfileTest 4/4, ReadingBookRelationTest 1/1, AnnotationRelationTest 1/1; cartografía y agregados ya existentes. KnowledgeActivity en #173 dispone de accesos general y anclado al mismo AnnotationRelationsDialog; coordinación documentada en #174, no se modifica su rama ni se supone cierre de #174. Nuevas regresiones: crear relación desde Conocimiento y releer/eliminar desde dashboard conservando notas y tombstone; editar idioma/época con Room aislado, calcular dimensiones reales (sin tiempo inventado), crear/editar/borrar vínculo entre dos obras preservando entidades. Pendientes compilar y ejecutar. SIGUIENTE: acreditar UI y sincronización C09 del nuevo candidato y completar criterios; no declarar C09 cerrado anticipadamente. INICIO #7381046231. Aceptación física y APK final pendientes.

## #172 — C09 CERRADO, C10 iniciado (03/12/2026)
- C09 acreditado en dc981cc2c6c52e249133bafb43f581494e17f72e: siete workflows SUCCESS; XML regresión 47124591959/15732851067 181/181, startup 47124592226/15733090281 114/114, tablet 1/1 (9.867s); JVM 47124592123/15731304979 348 casos, 347 correctos y 1 omitido, 0 errores/fallos. Recorrido bibliographicFieldsAndBookRelationAreEditableWithoutChangingOriginals 8.996s, sharedAnnotationRelationFromKnowledgeAppearsInDashboardAndPreservesNotes 14.405s (startup 11.433s), notebookRelationsReuseCanonicalModelAndAnchorTheSelectedNote 8.497s, editor bibliográfico 3.493s, búsqueda relacional 0.219s; seis pruebas de modelos bibliográficos/relaciones correctas, agregados y reconciliación A/B por contrato común acreditados. Se conserva #174 y sus reservas; no se declara cerrado #174. 9/12 (75%).
- C10: ReadingPlanningTest 2/2, ReadingForecastTest 3/3, ReadingGoalSyncTest 2/2 correctos en el mismo SHA. Añadida prueba instrumental ReadingPlannerDeviceTest.optionalGoalUsesOnlyConfirmedWeeksAndPersistsAcrossReopening en Room aislado: cancelar sin crear, objetivo 180 minutos con 30 observados, escenario manual, insuficiencia de cobertura, cinco semanas confirmadas con escenarios 40/60/80 min, retrospectiva sin incluir semana objetivo, excluir 500 min de semana no confirmada, persistir confirmaciones y eliminar objetivo sin tocar eventos. Ampliada prueba A/B existente para propagar objetivo inicial y revisado con semanas confirmadas y tombstone sin resurrección. Nuevo candidato pendiente de compilar/ejecutar; C10 abierto. SIGUIENTE: revisar XML de estos recorridos y corregir cualquier fallo; cerrar C10 antes de C11. INICIO #7381645539. Aceptación física y APK final pendientes; no modificar main ni ramas ajenas.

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

## #193 — candidato PC acreditado y restauración Android incremental preparada
- PR #195 borrador, c66b538: Windows 47635826657, quality 47635826538 y startup
  47635826456 SUCCESS. EXE candidato descargado, ZIP comprobado contra digest GitHub,
  ejecutable 20.365.123 bytes, SHA256 03f0459ff448d965f76fd9c12ad8c00696dd5e021a816558fa6a6984cf18dea3.
  No release estable, no aceptación física Windows 11/Drive.
- Análisis local de 200.000 EPUB pequeños distintos completado, 200.000 hashes,
  339.229.814 bytes originales, 158.416 portadas extraídas/40.000 ausentes/1.584 dañadas;
  RSS máximo 42.876 KiB. Transferencia local con interrupción/reanudación en curso.
- Nuevo incremento: consultas Android dirigidas en restauración, sin cambiar esquema,
  identidades ni reconciliador. Dos nuevas regresiones en BackupRestoreInstrumentedTest;
  CI aún pendiente. PC rechaza SQLite ajeno y exportaciones que sobrescriban origen;
  16 pruebas nuevas correctas localmente. Self-test GUI real y captura añadidos a CI.
- Prioridad autorizada expresamente por el propietario: #194 es un encargo anterior;
  #193 tiene prioridad. Conservar lectura bajo demanda y coordinar cambios reales.
  Corrección publicada en #194/#193. No reabrir ramas históricas.

## #193 — objetivo activo y continuidad
El propietario hará aceptación física Windows 11 + dos Android cuando estén listos
los ejecutables. Misión todavía abierta. Punto exacto y siguientes acciones en
`docs/qa/WINDOWS_BULK_NEXT.md`; no confundir candidato de diagnóstico/ensayo con
importador masivo final. Corrección local del fixture SQLite Windows pendiente de
publicación al finalizar gates actuales; estrés de copia/reinicio de 200k en curso.


## #193 — ensayo local completo de 200k y revisión CI (06/12/2026)
Copia/reanudación local completada, todos los SHA origen/destino comparados:
200.000 originales, 6.250 paquetes y 158.416 miniaturas correctos. Informe y evidencia
permanentes en `docs/qa/WINDOWS_BULK_STRESS_20261206.md`. f87eddd: quality, startup y
anotaciones correctos; regresión general 193/194, modal de nota pendiente de diagnóstico.
Windows falló por conexión SQLite del fixture sin cerrar; cierre corregido y 16/16
locales. Publicar nueva build para verificar GUI/EXE. No hay entrega final ni release.


## #193 — transporte acotado preparado y EXE Windows comprobado (06/12/2026)
HEAD 1a034d8: Windows 47638053573 SUCCESS, 16/16 dentro del EXE y trabajador GUI
real. ZIP y checksum del EXE comprobados: 20.371.702 bytes,
825d3c2ee21af489f6c01977654701c69562763e6e80557faedf28874c95799b.
Captura inspeccionada: pie oculto por barra de tareas en pantalla baja. Corrección
preparada: área útil Windows y panel desplazable que cede espacio a acciones/estado;
versión de candidato 0.1.0-candidate.2. Pendiente nueva captura CI.

CataloguePages implementa páginas de 256 filas/1 MiB, manifiesto verificado y
preparación local completa antes de replay; NO ACTIVADO en SharedLibrary. Ocho
pruebas locales JVM correctas, incluido recorrido 200.000 registros/782 páginas
con heap máximo 192 MiB. Prueba real org.json Android de 1.001 preparada en startup.
Ver docs/architecture/SHARED_CATALOGUE_PAGES.md para integración pendiente: Room
por clave, remapeo global de identidades, transacción total, migración y concurrencia.
No confundir este transporte con catálogo integrado ni con cierre del hito 3.
Se añaden diagnósticos de duración/foco/desplazamiento al inyector de gestos del test
para esclarecer fallo intermitente del modal; sin reintentar ni suavizar aserciones.


#193: 1a034d8 completó 4/5 controles correctos (Windows, quality, startup, anotaciones).
General47638053516 falló1/194 por panel del diccionario que no desaparece con Atrás,
antecedente ya registrado; modal de nota no falló en esta ejecución. Ambos requieren
diagnóstico, no declarar corregidos por intermitencia. Nuevo incremento067c242
prepara transporte por páginas no activado, pruebaAndroid, diagnósticos de gesto y
ajuste visualWindows. Desconexión temporal resuelta; HEAD comprobado antes de push.


## #193 — b1bde3c acreditado y exportador Room preparado (06/12/2026)
Los siete workflows de b1bde3c terminaron SUCCESS: Windows47639177199,
quality47639177196, startup47639177249, general47639177244, anotaciones47639177274,
Scriptura47639177246 y lectura47639177286. CataloguePagesDeviceTest se ejecutó en
startup; transporte todavía no activado. El general correcto no acredita una
corrección de los fallos intermitentes anteriores; se conservan diagnósticos.
Nueva captura Windows inspeccionada: pie y estado visibles, sin solapamiento con
barra de tareas. Self-test EXE 16/16, evidencia en docs/qa/evidence/windows-bulk-193.

Preparado CatalogueExporter: snapshot consistente dentro de transacción Room,
consultas por clave con índices y lotes de 32, codificación incremental a 256 filas/1 MiB,
serializadores BackupCodec compartidos sin cambiar campos, preparación local y
limpieza propia ante cancelación/fallo. CatalogueRows conserva orden SQL BINARY
mediante claves hex UTF-8 y reutiliza validador de entidades existente. No publica
catálogo ni recibos/historial, no se conecta aún a SharedLibrary.
Ocho pruebas de transporte reejecutadas tras adaptar Encoder: correctas localmente,
6,041s Xmx192m. EXPLAIN localSQLite confirma índices, no pruebaAndroid. Cinco nuevas
pruebas JVM de filas y tres instrumentadas de exportación (1001 libros, todos los
campos/relaciones, cancelación, escritura concurrente e índices) preparadas; CI pendiente.


## #193 — resultados de exportación y partición estable (06/12/2026)
1293364: quality47640317321 SUCCESS (compila queries Room con tuplas y pruebas JVM).
Startup47640317348:128/129. XML descargado/verificado: transporte Android correcto
0,278s, exportación frente a escritor concurrente correcta 0,602 s, cancelación correcta
0,226s. Comparación de contenido se detuvo en línea91, antes de comparar datos:
la guardia genérica SELECT * incluyó la consulta interna sin LIMIT de
Room 2.6.1 InvalidationTracker (`room_table_modification_log`). Fuente de la dependencia
inspeccionada. Se excluye únicamente ese registro interno y se exige consulta
acotada para cada una de las 14tablas de metadatos; aserciones de contenido e índices
conservadas. No afirmar todavía igualdad completa ni planes Android acreditados.

Partición por prefijo preparada: el encoder corta también entre los primeros 5
caracteres de la clave (k + 4 dígitos hex UTF-8, dos caracteres de SHA/UUID). Una inserción
no desplaza páginas de otros prefijos. Regresión nueva verifica hashes invariables
de seis páginas ajenas tras añadir un registro. Nueve pruebas JVM locales correctas,
5,321s Xmx192m; 200k registros conservados. Catálogo todavía no activado.

General 47640317320 terminado: 197/198, mismo único fallo de guardia SQL del test
de exportación; sin errores adicionales. Todos los controles de 1293364 finalizaron.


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


## Base actualizada con #194
Main `a5c232c` incorporado a la rama WIP #193: todos los archivos de código,
pruebas y notas de #196 se conservan idénticos. Único conflicto manual en cabecera
de DEVELOPMENT_STATE, resuelto conservando ambos registros. CI del resultado
combinado pendiente; ningún merge de #193 a main ni publicación parcial.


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


## #193 — continuidad ChatGPT, 06/12/2026
- `ee6dde0` corrige extracción del informe tras desinstalación QA por Gradle. Startup run 47647799968, job 146076660816: SUCCESS, 160.000 libros, 720.244 filas, 4.258 páginas, 232.900.960 bytes de páginas, manifiesto 1.405.260 bytes. Semilla 60.058 ms; exportación 55.786; staging 24.705; restauración 154.497; verificación 41.711; repetición 147.759; reverificación 40.977. Pico Java muestreado 40.140.728 B; PSS 144.233 KiB (519 muestras). Artefacto 15987117966, SHA-256 declarado por GitHub 3c4b0c76085744e05288008e483f717b15d43958dea05b5c48f3cf8a1ae4afcd; informe y gate JUnit correctos en log. Sin SAF, originales ni UI. Otros 5 workflows verdes; Scriptura-style falló por HTTP 429 de dependencias, no defecto funcional acreditado. No repetir benchmark Windows.
- PR #197: startup 47646771454, 139 pruebas finalizadas sin fallos; fusionada exclusivamente en rama #195, commit `6e6d128e4091d86ebde44b6b1be550c673529313`. CI de conjunto 47649369909 y demás workflows en curso. No fusionada a main.
- Rama derivada `feature/193-receipt-index-scale`: índice SQLite privado desechable de recibos, búsqueda por hash y clave incremental, comparación de todos los recibos sin listas globales, transacción por lote, alias preservados, duplicado revierte lote. Amplía benchmark a 160k recibos y exige sus conteos, tiempos de indexación y lookup en CI. Pruebas pendientes; no activar en SharedLibrary. Los recibos siguen siendo declaraciones, no verificación de bytes remotos. Se mantiene la rama #195 intacta mientras ejecuta CI útil. Pendientes: lectura selectiva remota, historial, coordinación/migración de escritores, integración de producción, navegación/búsqueda/UI, EXE/APK y aceptación física.


## #193 — 160k con recibos, 06/12/2026
- PR #198 HEAD b52d096: run 47649599925, startup job 146082376364 SUCCESS, 140 pruebas; stress job 146082376046 SUCCESS, 160.000 libros + 160.000 recibos sintéticos, 880.244 filas, 5.026 páginas, 296.343.642 bytes, manifiesto 1.914.883 bytes (cerca del límite de 2 MiB: no garantizar volúmenes o densidades de metadatos superiores). Semilla 173.419 ms; export 76.553; stage 21.963; índice 45.948; comparación de todos los recibos y búsquedas selectivas 3.741; restore 149.595; verify 59.487; repeat 144.456; verifyRepeat 59.854. Heap 39.202.536 B; PSS 145.025 KiB, 725 muestras. Artefacto 15988860473, SHA256 declarado d8dfe1c8ff145480030ed176668b01a9ca0c2b7a2a71b9bf4e97efe65649c9c6. CI confirma informe y JUnit. No se ha probado Drive/originales reales ni UI a escala. #195 revalidación de regresión general 47649370038/job 146087130426 aún en curso; no cancelar con fusión de #198.
- Trabajo independiente en rama feature/193-selective-receipt-pages, base #198: e8a1da8 incorpora consulta de recibos por SHA y cursor en un manifiesto explícito; abre solo páginas intersectadas y verifica tamaño/digest/códec; las declaraciones no acreditan original ni generación completa. 01dff17 añade regresión con 270 alias y corrupción relevante/irrelevante. No activado en producción. Falta CI de este incremento y completar coordinación de escritores, historial, catálogo UI y compatibilidad/migración. El límite de manifiesto requiere solución acotada con compatibilidad, no una eliminación indiscriminada del límite.


## #193 — selección y enriquecimiento CSV en Windows, 06/12/2026
- Encargo explícito del propietario: ChatGPT desarrolla este incremento en rama independiente `feature/193-windows-index-metadata`, base 1566132d; no modificar Android ni ramas de otros agentes. `bulk_index.py` acepta CSV/CSV.GZ UTF-8 de cabecera libid,title,authors,description,labels,published,pagecount,filename,sha256sum,size,serie,serieseq. SQLite temporal en disco, lectura acotada, identidad SHA/tamaño del índice revalidada, ruta relativa validada sólo como etiqueta (nunca apertura desde CSV), asociación por SHA calculado y tamaño, rechazo de duplicados ambiguos, filas inválidas y discrepancias. Etiquetas separadas por ' & '. Metadatos de índice prevalecen si no vacíos; fallback EPUB, sin IA. Fecha/páginas/serie en metadatos extendidos (no afirmar visualización Android). Se conserva índice y metadatos analizados en diario; si cambian bytes/selección tras análisis, iniciar diario nuevo. No se toca biblioteca real ni se incorpora CSV privado.
- `bulk_app.py` candidato .4: selector independiente de CSV/CSV.GZ, detección automática junto a raíz o su contenedora, opción sin índice, diario local automático si vacío, resumen de coincidencias/argumentos/filas inválidas/discrepancias; `bulk_importer.py` persiste resultados y añade estado de índice a CSV de auditoría. Pruebas sintéticas: ruta/renombre, gzip, comillas/multilínea/Unicode, argumentos y etiquetas en paquete, hash/tamaño erróneos, ambiguos, traversal, pausa/reinicio y cambio del índice, cabecera inválida, detección ambigua, protección contra sobrescritura; prueba del selector real (diálogo simulado) y GUI/EXE con tres argumentos. CI Windows pendiente; transferencia de producción sigue bloqueada, no fusionar a main ni publicar candidato como entrega final.


## #193 — controles y reducción del manifiesto, 06/12/2026
- PR #198 fusionada exclusivamente en #195 mediante b4d1fcb; #199 HEAD 99314c1 startup run 47651665766/job 146088882379 SUCCESS, 141 pruebas. #199 fusionada exclusivamente en #195 mediante 3df5a4e063980f6a162eeb1971e3f53663ebfb1e. Consulta selectiva probada con alias y páginas corruptas, no equivale a verificar el original remoto.
- #195 b4d1fcb: seis workflows verdes, incluida regresión general 47652249936; viaje lector 47652249899/job 146090733343 falla antes de instrumentación por HTTP 429 Maven Central. Nuevo HEAD 3df5a4e requiere sus propios gates (no repetir el antiguo si el HEAD cambia). No fusionar a main ni tocar #194/#196.
- PR #200 c11f184: startup 47652413588 SUCCESS, paridad Android 14 job 146091234718 SUCCESS (26 tests), Android 16 job 146091234904 falla por HTTP 429 antes de emulador. Reintento exclusivo de jobs fallidos 47652413638 solicitado y confirmado; pendiente. No eliminar aserciones originales. La causa exacta de la intermitencia de Back aún no está acreditada; corrección candidata y prueba de ventana separadas.
- Rama derivada feature/193-compact-manifest: nuevo formato V4 con referencias compactas y codificación reversible de claves/digests, sin aumentar límites de bytes (2 MiB), páginas (8192), filas, profundidad ni tamaño de clave; conserva lectura V3 y verifica versión de nombre/bytes. Cambios sólo en el transporte candidato (no activado en SharedLibrary). Prueba JVM de 7.000 descriptores con claves largas que exceden V3, rechazo de malformaciones y duplicados, compatibilidad V3; instrumentación de publicación V4 + lectura V3 + rechazo de nombre erróneo. Benchmark Android 160k con recibos exige manifestVersion=4. Pendiente CI, medir ahorro real. No se afirma capacidad ilimitada ni que se haya resuelto toda densidad de anotaciones. Pendiente navegación: MainActivity.observeCatalog sigue materializando todos los searchDocuments y entradas normalizadas; preservar búsqueda difusa, filtros, agrupación bibliográfica y selección múltiple cuando se sustituya. Pendiente coordinación de escritores e historial, integración con SharedLibrary, confirmación física, publicación.


## #193 — controles acreditados y coordinación de ramas
- #202 851578ae: Windows 47665073538 (22 pruebas masivas + EXE) y startup 47665073551 SUCCESS. Fusionada en #195 mediante ed4e6d4; nuevos gates iniciados. No activar producción.
- #201 dce3c53: startup 47663990792 y benchmark job 146127714924 SUCCESS, 160000 libros y recibos, manifiesto V4 1.183.356 bytes, Java heap muestreado 28.464.632 bytes, PSS 155.173 KiB. No acredita originales ni Drive físico.
- Se incorporan los archivos de #195 sin modificar navegación ni perder cambios de splash/Windows. Resolver únicamente la divergencia documental conservando ambos registros. Prueba de aceptación acumulativa de #193 comentario 7459770114 obligatoria.

## 07/12/2026 — #193 publicado en v0.1.297

- PR #208 → #195 → `main` 5055e1414f3905d389adaa2bbf9a79ac66ebabec (squash). CI #195 9/9
  (incluye estrés de catálogo 160.000 sintéticos; dos fallos de infraestructura —descarga
  junit y ANR de sistema previo a pruebas en API 36— superados al repetir). CI `main`:
  quality gate, startup smoke y Windows en verde.
- Release automática **v0.1.297** (versionCode 100297 > 100292), marcada como última,
  commit 5055e14, firma idéntica a v0.1.292 (cert SHA-256 ad267ccb…6ae), APK
  sha256 17c952ec3178677c139a6560e2cc76788f1824de72a885c51972dfc896547f30 verificado.
  Descarga: https://github.com/JavierRB35/Android_EReader/releases/download/v0.1.297/BibliotecaIA-v0.1.297.apk
- Incluye: importador Windows con inspección de solo lectura, tope legado y puerta de
  compatibilidad paginada; adopción Windows sin descarga (verificación al descargar);
  catálogo paginado activo en syncMetadata con caché verificada de páginas; biblioteca
  grande (>5.000) por ventanas FTS4. Detalle: docs/qa/WINDOWS_BULK_NEXT.md,
  SHARED_CATALOGUE_PAGES.md, REGRESSION_REGISTER.md.
- Biblioteca real (solo lectura): 524 libros, catálogo íntegro, modo legado, capacidad
  4.213; pasará a paginado (≤200.000) cuando cada Android publique su cabeza con v0.1.297.
- Ramas `feature/193-paged-windows-batch` y `feature/windows-bulk-160k-20261206` íntegras
  en main y sin PR dependiente; **no eliminadas** porque una sesión bifurcada podría
  usarlas. Eliminar tras confirmarlo.
- Pendiente: aceptación física (Windows 11 + dos Android) por lotes crecientes; el
  propietario descarga sólo 10–15 libros. Limitación previa: títulos/autores no se
  sobrescriben entre dispositivos (MetadataReconciler). Nota de la release arrastra una
  viñeta histórica («importación masiva de producción sigue bloqueada»), válida sólo
  para el candidato masivo, no para el importador Windows publicado.
