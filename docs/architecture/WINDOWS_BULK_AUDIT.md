# Auditoría previa de importación masiva — #193

Base examinada: `ddc8d06c14390183d2c111cdcfb8f1f45945b740`, 06/12/2026.
Trabajo nuevo autorizado por el propietario; no reabre ramas canceladas el 04/12.

## Hallazgos acreditados por código

| Área | Evidencia | Consecuencia |
|---|---|---|
| Catálogo | `SharedLibrary.receipts`: máximo 10.000 recibos; `readBounded` y `publish`: 16 MiB | El contrato actual no admite 160.000 originales. Subir límites sin medir memoria no resuelve el problema. |
| Publicación | `SharedLibrary.publish` exporta y serializa todo el snapshot, incluyendo datos de usuario | El coste crece con catálogo y anotaciones; cada lote PC provoca reconciliación/publicación completa. |
| Navegación Android | `BookDao.observeAll`, `searchDocuments` devuelven `Flow<List<...>>` | No existe paginación del conjunto consultado. RecyclerView no limita la memoria de esas listas. Latencia real a 160k no medida. |
| Importador PC | `scan_selection` acumula todos los Record; `find_original` recorre y ordena raíz por archivo | Coste cuadrático de enumeración y rehash; no hay diario duradero por libro. |
| Integración PC | ZIP temporal v1, 8 libros/productor, máximo 32/receptor; Android comprueba bytes y publica catálogo | Reutilizar contrato y prohibición de escribir estados Android desde Windows. Copia local no prueba llegada remota. |
| Metadatos | `file_metadata` devuelve campos vacíos ante excepciones; `identify` solo comprueba mimetype EPUB | Un EPUB con ZIP/OPF defectuoso puede llegar a la transferencia con metadatos de respaldo; validar antes de extraer. |
| ZIP | `epub_metadata` ejecuta `testzip` antes de limitar volumen descomprimido y lee XML antes de validar tamaño | Posible consumo abusivo. Preflight de entradas y lecturas acotadas necesario. |
| Portadas | Pillow opcional; workflow Windows instala PyInstaller pero no Pillow; fallback JPEG comprueba marcadores, no decodificación | PNG/otras portadas pueden omitirse, JPEG dañado puede pasar el productor. No acredita visualización Android. |
| IA | Productor v1 fija `pcCatalogOwner`; consumidor puede encolar IA automáticamente según preferencias Android | El flujo masivo debe omitir destinatario para desactivar IA, ruta sin IA admitida expresamente por `SharedPcImports`. |
| Concurrencia | Exclusión de creación local y relectura; sin reserva global PC/Android | No permite certificar cero duplicados entre dos escritores con vistas desfasadas. No convertir bloqueo SQLite en bloqueo distribuido. |
| Copias | `CompleteBackupArchive`: 10.000 libros, 16 MiB JSON y 4 GiB total | Recuperación de catálogo masivo exige evolución compatible y pruebas propias. |

## Incidencias e hipótesis

#182 documenta dos defectos corregidos: entrar a Biblioteca completa no encolaba
adopción PC y tamaño SAF desconocido rechazaba envíos. No demuestra que fueran la
causa exacta de cada informe físico. #155 documenta títulos derivados de carpetas;
el extractor actual resuelve metadatos por archivo. #126 protege portadas remotas
sin descargar originales y evita caché negativa falsa. #138/#135 documentan
reevaluaciones globales costosas. No afirmar pérdidas de notas sin comparación de
inventarios: no se dispone de biblioteca real y no se toca.

## Arquitectura conservada y plan

Una biblioteca Drive; originales legibles, SHA-256 por bytes; estados inmutables
por instalación en `_Sincronizacion`; miniaturas `bia-cover-v1-<libro>-<imagen>.jpg`;
Room y reconciliador Android autoritativos para estado del usuario. Windows no
reescribe esos snapshots. Su SQLite es un diario de trabajo, reconstruible a partir
de fuentes y evidencias; nunca un segundo catálogo de lectura.

1. Diario SQLite local, exploración incremental, EPUB seguro y decodificación de
   imágenes; inventario indexado del destino y simulación sin escritura compartida.
2. Transferencias locales exclusivas, hashes, reanudación por identidad y paquetes
   del contrato existente sin IA. Guardar evidencia antes/después de cada fase;
   impedir activación incompatible con capacidad o concurrencia no acreditadas.
3. Antes de habilitar 160k en producción: evolucionar catálogo Android por bloques
   inmutables acotados, manifiesto confirmado al final y lectura incremental en
   Room; preservar generaciones antiguas, bajas, conflictos y cambios offline.
   No basta segmentar bytes y volver a concatenarlos íntegros en memoria.
4. Acreditar exclusión de escritores incompatibles durante importación o protocolo
   de reserva distribuida; cambios del lector antiguo deben mantenerse pendientes,
   nunca desecharse. Prueba A/B y versiones mezcladas obligatoria.
5. GUI, informes y pruebas sintéticas 100/1k/10k/50k/160k/200k. Separar análisis
   real EPUB, catálogo, transferencias locales, Drive y dispositivos físicos.

Hitos 3–5 no se cierran con un motor PC verde. No fusionar WIP ni anunciar capacidad
real de 160k antes de resolver los límites acreditados.

## Drive: capacidades verificadas documentalmente, cuenta no inspeccionada

Referencias oficiales consultadas 06/12/2026:
- [Límites de almacenamiento y carga](https://knowledge.workspace.google.com/admin/drive/storage-and-upload-limits-for-google-workspace): 500.000 elementos directamente en carpeta de Mi unidad; límites de carga Workspace y cuota dependen de la cuenta.
- [Unidades compartidas](https://support.google.com/a/users/answer/7338880): límite de 500.000 elementos por unidad; contar originales, miniaturas y estados, no solo libros.
- [Drive para ordenadores](https://support.google.com/drive/answer/10838124): estado de sincronización visible en cliente; el sistema de archivos local no es confirmación independiente del servidor.

160.000 miniaturas de 512 KiB como techo equivalen a 78,125 GiB, además de los
originales; el volumen real debe medirse. No se conoce cuota libre, tipo de unidad,
estado de sincronización ni capacidades SAF de los dispositivos del propietario.
`disk_usage` de una ruta montada no demuestra cuota remota. Presentar desconocido,
no inventar capacidad ni estimación de red a partir de velocidad del disco.

## Verificación y recuperación

Antes de escribir: diagnóstico revisado, copia local verificada de los estados que
se vayan a afectar, mismo destino y fuentes intactas. Ninguna eliminación de
originales ni estados; rollback propuesto de forma selectiva, nunca restaurar un
snapshot antiguo encima de información nueva. Enumeración parcial produce error o
ausencia no confirmada, jamás eliminación. Pruebas de fallos: parada por fase,
reinicio de proceso, disco lleno, corrupción mismo tamaño, ZIP hostil, archivo
modificado, fuente repetida, renombrado, colisión y catálogo concurrente.

Aceptación física pendiente: Windows 11 y dos Android con muestra sintética,
portadas sin descargar EPUB, apertura/lectura/notas/offline/reconexión, interrupción
y repetición sin duplicados. Este documento no certifica el proveedor real.
