# Diagnóstico 0.1.370 · Dos libros ausentes tras actualizar el catálogo

El trabajo parte de `v0.1.370` (f1bf5d2), que coincide con `main`. Ninguna rama abierta toca `PcCatalogue`, `LibraryIndex` ni `SharedNamedOriginals`.

## Evidencia de Drive (15/12/2026, solo lectura)

Los dos catálogos de dispositivo se descargaron con el conector de Drive.
- Su SHA-256 coincide con el nombre.
- Formato v1 válido: `version` = 1; libros con `h`, `s`, `p`, `n`, `f` = "EPUB", `t`, `a` y `x`.
- La aplicación los acepta: el patrón del nombre, `validDir`, `validName` y el formato EPUB son correctos.

**El archivo del agente no tiene ninguna incompatibilidad que haya que devolver.**

| Archivo | Creado | Última lectura por esta cuenta (`viewedByMeTime`) |
|---|---|---|
| `78f72…` n.º 1 (piloto, 1 libro) | 15/12 10:24:00 | **ninguna**: ningún cliente lo ha abierto nunca |
| `440ab…` n.º 1 (4 libros) | 14/12 20:07:27.9 | 14/12 20:07:28.2: 0,3 s después de crearse |

En el archivo `440ab…`, la lectura 0,3 s después de crearlo es la verificación que hace quien lo escribe (`writeDeviceCatalogue` relee lo subido). No consta ninguna lectura posterior.

Hay dos explicaciones posibles:
- El teléfono es el dispositivo `440ab`. En ese caso no lee su propio archivo (correcto) y sus 4 libros cuentan como propios.
- Lo escribió otro dispositivo y el teléfono tampoco lo ha leído.

El diagnóstico nuevo lo resuelve con la línea «Este dispositivo: …».

## Causas encontradas

**1. Fallo silencioso con un catálogo de otro dispositivo (causa comprobada en el código).**
- En v0.1.370, cualquier excepción al abrir o aplicar ese archivo terminaba en `catch { complete = false }`: sin reintento, sin aviso y sin registro.
- Ajustes construía el mensaje solo con `books` y `added`. Por eso decía «Catálogo actualizado: 152608 libros; 0 nuevos» aunque no se hubiera leído nada.
- Drive ya fallaba al abrir archivos recién publicados por otro cliente («Cello error 2»). Los paquetes de Windows tenían reintentos; los catálogos de dispositivo, no.
- Encaja con que `78f72…` no tenga ninguna lectura.
- La otra posibilidad es que el proveedor de Drive del teléfono aún no listara el archivo. Ahora el diagnóstico distingue ambos casos: el archivo aparece «SIN LEER» con un fallo, o no aparece en la lista.

**2. Pérdida de entradas si `_Dispositivos` no aparece (defecto latente).**
- Si `_Dispositivos` faltaba en el listado y no había fallos, se borraban del índice local las entradas de todos los catálogos de dispositivo ya leídos.
- Las fichas de Room se conservaban, pero el recuento bajaba y fallaba la descarga de esos libros.

**3. Metadatos de Yesteryear (causa comprobada en el código).**
- `publishLocal` serializa la entrada al subir el libro y la guarda congelada en la tabla `own`.
- El importador no guarda la descripción ni los temas del OPF. Solo los añade después la catalogación automática, si se ejecuta.
- Por eso el archivo `440ab…` se publicó sin `d` ni `g`, aunque el EPUB los tiene. Nunca se actualizaba.

**4. Diferencia entre 152.608 y 152.607 (resuelta en el teléfono: Yesteryear, quitado a propósito).**
- 152.608 = 152.604 de Windows + 4 de `440ab`. Ese recuento sale de `entries`, que incluye las entradas propias.
- La pantalla principal cuenta las filas de `books`.
- Una huella está en el catálogo y no tiene ficha. Puede ser un libro quitado a propósito (las entradas se conservan; `apply` lo salta) o una ficha perdida.
- Solo el diagnóstico del teléfono puede decir cuál y cuál de las dos situaciones es. `BibliographicEditions` no lo explica: dos EPUB distintos siguen siendo dos fichas, como comprueba la prueba.

## Resultado en el teléfono (v0.1.372, 15/12/2026)

Diagnóstico ejecutado por el propietario con `McFadden, El novio, El_novio, Burke, Yesteryear`. Comprobaciones de Drive hechas después con el conector, en solo lectura.

- **Este dispositivo: `440ab`.** El archivo `440ab…` es el del propio teléfono y no se lee (correcto). Sus 4 libros cuentan como propios.
- **`_Catalogo`: 200 elementos** (41 paquetes, 155 portadas, 3 punteros y `_Dispositivos`). Punteros visibles 73, 74 y 75; aplicado el 75. Salta el aviso del límite de 200.
- **Catálogos de dispositivo visibles: 1**, solo el propio. `78f72` es el agente actualizador, que se ejecuta en Google Cloud y publica como otro dispositivo. **El archivo `78f72…` no aparece en el listado SAF del teléfono.** Según el conector, sigue en `_Dispositivos` (mismo padre que `440ab…`), no está en la papelera y sigue sin ninguna lectura. `_Dispositivos` solo tiene dos archivos, así que no es el límite de 200.
  - Se descarta la hipótesis de la causa 1 (fallo al abrirlo): el archivo no figura como «SIN LEER», sencillamente no se lista.
  - **Esta es la causa de que falte el `El novio` del piloto (`7ab02234`).** El proveedor de Drive del teléfono no ve un archivo que otro cliente creó hace más de una hora. Queda pendiente averiguar por qué (caché del proveedor de Drive o forma en que el agente crea el archivo) y comprobar si aparece tras refrescar la carpeta en la app de Drive.
- Índice local: 152.608 libros (152.604 de Windows, 0 de otros dispositivos, 4 de este dispositivo). Fichas: 152.607.
- **La diferencia de 1 es `98cb523d` (Yesteryear)**, marcado como quitado. El propietario confirma que lo quitó a propósito para que el agente actualizador tuviera un libro que incorporar en su prueba. Fichas perdidas: 0. Fichas solo de este dispositivo: 0.
  - Como `apply` salta los libros quitados vengan de donde vengan, el teléfono no lo volverá a mostrar aunque el agente lo incorpore al catálogo de Windows. El agente actualizador se ejecuta en Google Cloud y publica como otro dispositivo (`78f72`), no como Windows. Para comprobar la prueba hay que mirar el diagnóstico: Yesteryear tendrá que aparecer con origen «dispositivo 78f72 n.º …» y seguirá «quitado: sí». Eso solo ocurrirá cuando el teléfono liste el archivo de `78f72` en `_Dispositivos`, que hoy no ve. Para recuperarlo: «Recuperar fichas…» → «Elegir quitados…».
- Los 17 libros de «McFadden» y los resultados de «El novio», «El_novio» y «Burke» tienen ficha y están en el índice de búsqueda. No hay ninguna huella con ficha que falte en el índice.
- El otro `El novio` (`598f0d11`) viene de Windows (paquete `33843710`) con el título «El_novio_Freida_McFadden», que es el nombre del archivo. Hay que corregirlo en el importador de Windows: Android solo rellena campos vacíos.
- La diferencia entre 152.609 (Drive) y 152.608 sigue sin confirmar. Lo más probable es `7ab02234`, el libro del archivo `78f72…` que el teléfono no ve. El catálogo de prueba `de4194…` del 7/12 está fuera de `_Dispositivos`.

### Prueba con el teléfono conectado por depuración inalámbrica (15/12/2026, 12:43)

Hecha desde el PC por adb, sin borrar ni cambiar nada a mano:
1. En la app de Google Drive del teléfono, `_Catalogo/_Dispositivos` **ya mostraba los dos archivos** (`440ab…` del 14/12 y `78f72…` de las 11:24). Se refrescó la carpeta deslizando hacia abajo.
2. Diagnóstico antes de actualizar: «Catálogos de dispositivos visibles: 2»; `78f72 n.º 1` **SIN LEER**. Es decir, el proveedor SAF ya lo listaba tras abrir y refrescar la carpeta en la app de Drive.
3. «Actualizar catálogo de la biblioteca»: «152609 libros en el catálogo; 1 fichas nuevas en este dispositivo. Catálogos de otros dispositivos: 1 (1 leídos ahora, 0 ya leídos antes)».
4. Diagnóstico después: `78f72 n.º 1` **leído**; índice 152.609 (Windows 152.604, otros dispositivos 1, este dispositivo 4); fichas 152.609; sin fichas perdidas. `7ab02234 · El novio · Freida McFadden · origen: dispositivo 78f72 n.º 1`, con ficha e índice de búsqueda.

Conclusiones:
- **La causa de que faltara el `El novio` del piloto era que el proveedor de Drive del teléfono no listaba el archivo `78f72…`**, creado desde Google Cloud. Al abrir y refrescar la carpeta en la app de Drive, el listado SAF se puso al día y la app lo leyó a la primera. No hubo ningún fallo al abrirlo ni al aplicarlo.
- **Los tres recuentos coinciden ahora: 152.609** (Drive, índice y fichas). La diferencia con Drive era ese libro.
- Yesteryear ya no figuraba como quitado antes de esta prueba: se recuperó entre los dos diagnósticos (no lo hizo esta sesión). Aparece con título, autora y año. El teléfono republicó su archivo propio como `440ab n.º 2`, con los metadatos completados (`refreshOwnEntries`).
- Pendiente: el listado SAF de Drive puede quedarse atrasado con archivos que crea otro cliente. Si se repite, el remedio no destructivo es abrir y refrescar `_Catalogo/_Dispositivos` en la app de Drive y volver a «Actualizar catálogo». El diagnóstico ya muestra si el archivo no se lista o está «SIN LEER».

## Tabla por huella

| Huella | Visible por SAF | Catálogo elegido y motivo | Integridad | applied / own | entries | Room books | Eliminación local | Índice de búsqueda | Resultado sin filtros |
|---|---|---|---|---|---|---|---|---|---|
| 7ab02234 (`El novio`, piloto) | no en el primer diagnóstico; **sí tras refrescar la carpeta en la app de Drive** | `78f72` n.º 1, el único de ese dispositivo | correcta (SHA del archivo y del EPUB) | sí / no | sí | sí | no | sí | aparece, origen «dispositivo 78f72 n.º 1» |
| 598f0d11 (`El_novio_Freida_McFadden`) | sí (paquete `33843710`) | Windows, puntero 75 | correcta | sí / no | sí | sí | no | sí | aparece, con el título mal puesto |
| 98cb523d (Yesteryear) | sí (archivo propio) | `440ab`, propio, no se lee | correcta | sí / sí | sí | quitado a propósito en el primer diagnóstico; recuperado después, con ficha | no en la prueba final | sí | aparece con título, autora y año |

## Cambios

En `sync/PcCatalogue.kt`:
- `readDevices`:
  - tres reintentos, volviendo a listar la carpeta en cada uno;
  - informe por catálogo (`DeviceReport`): encontrados, propios, ya leídos, leídos ahora y fallidos, con la fase y la clase de excepción;
  - conserva lo ya leído; el archivo anterior de un dispositivo solo se olvida cuando se ha leído el nuevo de ese mismo dispositivo (tabla `device_files`, esquema 4).
- `refreshOwnEntries` y `completeFromOriginal`: sinopsis y temas desde el OPF local, solo en campos vacíos; vuelven a publicar únicamente el archivo de este dispositivo.
- `apply` completa la sinopsis y las etiquetas vacías de fichas que ya existen.
- `diagnose` (solo lectura) y `recoverMissing` (vuelve a leer solo las fuentes afectadas; los libros quitados, solo si se marcan).

Además:
- `ui/SettingsActivity.kt` y `ui/CatalogueRefreshText.kt`: diálogo con el resultado real y los avisos, «Diagnóstico del catálogo», «Recuperar fichas…» y «Elegir quitados…».
- `data/BackupDao.forgetDeletedBooks`: solo para la recuperación expresa.
- `ui/LibraryIndex.indexed`: comprobación del índice de búsqueda para el diagnóstico.

## Pruebas ejecutadas (emulador Pixel 7a, API 34; datos sintéticos)

- `PcCatalogueDeviceTest`: 13/13. Cuatro pruebas nuevas:
  - puntero de Windows sin cambios, un catálogo anterior de cuatro libros y uno nuevo de uno: se añade una vez, cero en la segunda actualización y también tras reabrir; el archivo propio no se lee; dos EPUB de la misma obra; búsqueda por autora y por título con y sin guion bajo, con filtro de época y sin él;
  - fallo transitorio y fallo persistente al abrir, archivo dañado y `_Dispositivos` oculta: se informa y no se pierde nada;
  - diagnóstico con 200 elementos, ficha perdida en dos fuentes y borrado voluntario: la recuperación no resucita lo quitado y no duplica;
  - metadatos completados más tarde: el otro dispositivo solo rellena los campos vacíos.
- `CatalogueRefreshTextTest` (JVM) y la suite JVM completa: correctos.
- `SettingsBackupJourneyDeviceTest`, `LibraryIndexDeviceTest`, `LargeLibraryHomeDeviceTest`, `OnDemandReadingJourneyTest` y `AiSetupJourneyDeviceTest`: correctos.

**Límites:** en el teléfono solo se ha ejecutado el diagnóstico de la v0.1.372 (ver «Resultado en el teléfono»); la recuperación no se ha probado con Drive real. El emulador no reproduce el proveedor real (listados desactualizados, límite de 200 elementos, «Cello error»). No se ha medido el tiempo de actualización con los 152.609 libros reales.

## Pasos para el propietario (sin desinstalar ni borrar nada)

1. Instala la nueva versión encima de la actual.
2. Ajustes → «Actualizar catálogo de la biblioteca». El diálogo dice cuántos catálogos de otros dispositivos ha leído y cualquier aviso.
3. Ajustes → «Diagnóstico del catálogo». Escribe `McFadden, El novio, El_novio, Burke, Yesteryear`, pulsa «Analizar», luego «Copiar», y pega el texto en la conversación.
4. Si el diagnóstico indica fichas «sin ficha», pulsa «Recuperar fichas…» → «Recuperar N». No se descarga ningún libro.
5. Si Yesteryear aparece como «quitado» y lo quieres de nuevo: «Recuperar fichas…» → «Elegir quitados…», márcalo y pulsa «Recuperar».

## Nota para el responsable del importador de Windows (sin cambios en esta entrega)

`_Catalogo` tiene exactamente 200 elementos: 41 paquetes (39 en uso), 3 punteros, 155 archivos de portadas y `_Dispositivos`. Android enumera como máximo 200 por carpeta. Una publicación nueva que añada aunque sea un archivo, sin retirar los paquetes que ya no usa ningún puntero, haría que Android no pudiera listar `_Catalogo` completo. Se recomienda que el importador retire los paquetes y punteros superados, o que mueva las portadas a una subcarpeta. El diagnóstico avisa en cuanto la carpeta llega a 200.
