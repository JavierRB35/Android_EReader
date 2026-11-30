# Exportación de correcciones de lectura

El selector de Análisis ofrece «Correcciones y sus originales · JSON». Es un documento independiente del historial original `bibliotecaai-reading-events-v2`. No aplica cambios a Room, no es un archivo de sincronización ni una copia completa de la biblioteca.

Esquema `bibliotecaai-reading-corrections-v2`:
- `scope.from_utc_ms` y `scope.until_utc_ms`: intervalo semiabierto de los filtros.
- `scope.membership`: `original_or_corrected_event_matches_filters`.
- `scope.filters`: hash de libro o null, modalidades y dimensiones del catálogo seleccionadas.
- `corrections[]`: `id` estable `event:<id original>`, `kind=CORRECTION`, `revision` y `writer` del contrato sincronizado.
- `correction`: acción `REPLACE`, `EXCLUDE` o `RESTORE`; `startMs/endMs/zoneId` solo contienen valores para REPLACE. REPLACE genera modalidad efectiva MANUAL; nunca cambia el evento original.
- `original`: identidad, sesión, hash de libro, dispositivo, intervalo UTC, zona y modalidad originales con los nombres de campos del exportador de eventos v2. `advance` es null o una evidencia de rango estimado UTF-16 (`hash_seccion:inicio:fin`); REPLACE no conserva avance en la actividad efectiva, RESTORE recupera el original.

Una corrección pertenece al ámbito si el original o su resultado efectivo satisface todos los filtros. EXCLUDE conserva el original como evidencia; RESTORE cancela una modificación anterior. La exportación contiene la última revisión reconciliada de cada corrección, no un historial inventado de revisiones descartadas.

El DAO pagina por clave primaria id dentro de una transacción. El fichero temporal privado mantiene snapshot consistente y memoria acotada; SAF se escribe fuera de la transacción. Si falta un original, hay cancelación o falla la escritura, no se declara éxito. El temporal se elimina en finally. No incluye notas, claves, rutas de archivos ni contenido de los libros.
