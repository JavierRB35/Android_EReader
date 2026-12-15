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

**4. Diferencia entre 152.608 y 152.607 (pendiente de comprobar en el teléfono).**
- 152.608 = 152.604 de Windows + 4 de `440ab`. Ese recuento sale de `entries`, que incluye las entradas propias.
- La pantalla principal cuenta las filas de `books`.
- Una huella está en el catálogo y no tiene ficha. Puede ser un libro quitado a propósito (las entradas se conservan; `apply` lo salta) o una ficha perdida.
- Solo el diagnóstico del teléfono puede decir cuál y cuál de las dos situaciones es. `BibliographicEditions` no lo explica: dos EPUB distintos siguen siendo dos fichas, como comprueba la prueba.

## Tabla por huella (con la evidencia disponible sin el teléfono)

| Huella | Visible por SAF | Catálogo elegido y motivo | Integridad | applied / own | entries | Room books | Eliminación local | Índice de búsqueda | Resultado sin filtros |
|---|---|---|---|---|---|---|---|---|---|
| 7ab02234 | sin confirmar | `78f72` n.º 1, el único de ese dispositivo | correcta (SHA del archivo y del EPUB) | no / no (nunca se abrió) | no (152.608 no lo incluye) | no | sin confirmar | no (no hay ficha) | no aparece |
| 598f0d11 | sí (paquete del puntero 75) | Windows, puntero 75 | correcta | sí / no | sí | probablemente sí | sin confirmar | probablemente sí | confirmar con el diagnóstico |
| 98cb523d | sin confirmar | `440ab` n.º 1; propio si el teléfono es `440ab` | correcta | sí, o propio | sí (entra en 152.608) | sin confirmar: posible huella de la diferencia de 1 | sin confirmar | sin confirmar | no aparece, según el propietario |

Las celdas «sin confirmar» se rellenan con «Ajustes → Diagnóstico del catálogo» y los términos del informe.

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

**Límites:** no se ha probado con Drive en el teléfono. El emulador no reproduce el proveedor real (listados desactualizados, límite de 200 elementos, «Cello error»). No se ha medido el tiempo de actualización con los 152.609 libros reales.

## Pasos para el propietario (sin desinstalar ni borrar nada)

1. Instala la nueva versión encima de la actual.
2. Ajustes → «Actualizar catálogo de la biblioteca». El diálogo dice cuántos catálogos de otros dispositivos ha leído y cualquier aviso.
3. Ajustes → «Diagnóstico del catálogo». Escribe `McFadden, El novio, El_novio, Burke, Yesteryear`, pulsa «Analizar», luego «Copiar», y pega el texto en la conversación.
4. Si el diagnóstico indica fichas «sin ficha», pulsa «Recuperar fichas…» → «Recuperar N». No se descarga ningún libro.
5. Si Yesteryear aparece como «quitado» y lo quieres de nuevo: «Recuperar fichas…» → «Elegir quitados…», márcalo y pulsa «Recuperar».

## Nota para el responsable del importador de Windows (sin cambios en esta entrega)

`_Catalogo` tiene exactamente 200 elementos: 41 paquetes (39 en uso), 3 punteros, 155 archivos de portadas y `_Dispositivos`. Android enumera como máximo 200 por carpeta. Una publicación nueva que añada aunque sea un archivo, sin retirar los paquetes que ya no usa ningún puntero, haría que Android no pudiera listar `_Catalogo` completo. Se recomienda que el importador retire los paquetes y punteros superados, o que mueva las portadas a una subcarpeta. El diagnóstico avisa en cuanto la carpeta llega a 200.
