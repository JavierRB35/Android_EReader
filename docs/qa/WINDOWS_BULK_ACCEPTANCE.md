# #193 — Matriz de aceptación y procedimiento de candidato

Estado: **WIP, no apto para importar la biblioteca real**. La auditoría está en
[WINDOWS_BULK_AUDIT](../architecture/WINDOWS_BULK_AUDIT.md). No se declara entrega
completa ni autorización para 160.000 originales remotos.

## Uso del candidato

`tools/calibre-migrator/bulk_app.py` es la interfaz de diagnóstico. Instalar la
versión fijada de Pillow en un entorno Python 3.12; SQLite y Tk son parte del
runtime. El workflow Windows genera un EXE autónomo separado, sin sustituir el
importador anterior. Versión de candidato 0.1.0-candidate.3; no firmado con un
certificado inventado. No se distribuye como release estable.

1. Crear un diario SQLite **local**, fuera de las carpetas de origen y destino.
2. Añadir carpetas o EPUB; destino opcional para el primer análisis.
3. Analizar/reanudar: solo lee el origen y guarda inventario/miniaturas en el diario.
4. Seleccionar una carpeta BibliotecaAI existente para comparar su vista local con
   el catálogo. Verificar biblioteca calcula hashes completos; un fallo al listar
   impide inferir ausencias. CSV separa inventario e incidencias; no borra archivos.
5. Simular muestra el balance del diario, sin escribir en la biblioteca.
6. Ensayo: exclusivamente datos sintéticos, carpeta nueva vacía y separada. Copia
   originales y paquetes temporales del contrato existente sin activar IA. No
   crea un catálogo paralelo. Los estados terminan en confirmación remota pendiente.
7. Pausar o cerrar: volver a abrir el mismo diario y repetir la acción. No cambiar
   de destino. Reintentar errores recuperables; las modificaciones del origen y
   colisiones de contenido requieren intervención, no se sobrescriben.
8. Exportar CSV. Contiene rutas/metadatos locales: tratar como información privada;
   nunca adjuntar informes reales a GitHub público. El diario no contiene claves.

El botón Estado de publicación explica el bloqueo. `Journal.transfer()` rechaza
producción: no hay ruta que disfrace una copia local como importación completada.
La reparación/publicación real, recuperación remota de carátulas y rollback
selectivo aún no están implementados en este candidato.

## Implementado y comprobaciones

| Requisito | Implementación | Evidencia / límite |
|---|---|---|
| Inventario incremental | Cola persistente de directorios, SQLite e índices; un EPUB en memoria | Test de balance, reanudación, estrés opt-in |
| EPUB hostil | Límites previos a descompresión, rutas, duplicados, CRC, XML sin DTD | `test_zip_hostility_and_xml_limits`, OPF ausente rechazado |
| Metadatos/carátula | EPUB 2/3, OPF Calibre no ambiguo, decodificación real Pillow, SHA miniatura | Pruebas cover_states y hash_metadata; campos ampliados preservados en diario, no todos consumidos por Android |
| Deduplicación local | SHA-256, edición distinta independiente, índice destino | Balance exclusivo; no certificado entre escritores Drive |
| Reanudación | WAL FULL, estado por archivo, exclusión OS entre procesos del mismo diario | Proceso terminado realmente en cinco fronteras, reanudación sin recopia |
| Disco lleno/colisión | Error reintentable o intervención, jamás sobrescribir | Inyección de ENOSPC, reserva ocupada y comparación de bytes |
| Publicación | ZIP v1 existente, sin pcCatalogOwner/IA, solo ensayo | Contenido ZIP/hash comprobado; recepción de la muestra del productor probada en CI Android; carga masiva integrada pendiente |
| Reconciliación | Vista local de originales/recibos/bajas, no borra | Archivos huérfanos, referencias sin original visible, duplicados, listado fallido |
| UI | Tk en hilo principal, trabajo en segundo plano, cola acotada, CSV | EXE/self-test CI e inspección PNG acreditados; Windows 11 físico pendiente |
| 160k remoto | **No habilitado** | Límites Android de 10k/16 MiB, coordinación y confirmación remota sin resolver |
| Android | Códec y exportador paginado preparados y verificados; reconciliador en CI | No activado; integración, recibos/historial, mantenimiento y evidencia remota pendientes |

## Reproducción automatizada

Desde `tools/calibre-migrator`:

```sh
python -m unittest -v test_migrator test_pc_importer test_bulk_importer
python bulk_stress.py --work /ruta/nueva/ensayo --transfer
```

La prueba intensiva crea EPUB distintos con texto, tamaños, EPUB2/3, JPEG/PNG,
ausencias y carátulas dañadas. Son EPUB **pequeños**, no una distribución de tamaños
representativa de libros reales. Niveles 100/1.000/10.000/50.000/160.000/200.000,
identidades distintas verificadas con SQLite. Copia real local, termina el proceso
tras 100.000 originales verificados y reanuda. Compara TODOS los hashes fuente y
destino, no un muestreo. No hay acceso ni carga a Drive. `results.json` contiene
mediciones reales. El volumen del diario durante ejecución puede excluir WAL;
consignar tamaño final tras checkpoint/cierre al reportar almacenamiento total.

El workflow intensivo se ejecuta solo manualmente. El workflow ordinario Windows
mantiene pruebas anteriores, añade regresiones y ejecuta `--self-test` dentro del
EXE empaquetado. No se deshabilita ningún gate Android.

## Aceptación aún necesaria

- Catálogo Android incremental que soporte 160k sin materializar todos los datos,
  con versión compatible, migración, backup y conservación completa de anotaciones,
  posiciones, categorías, etiquetas, colecciones y bajas.
- Exclusión de escritores incompatibles durante mantenimiento, preservando cambios
  offline; no basta un mutex local o asumir consistencia instantánea de Drive.
- Comprobación independiente de originales, catálogo y portadas desde Android;
  confirmación remota por identidad, y acreditación de lectura en dispositivo nuevo.
- Instalación Windows 11, reinicio de Windows, desconexión de red, cuota/espacio
  efectivos del proveedor y rendimiento Android con 160k.
- Recuperación no destructiva, miniaturas compartidas y conservación de manuales.
- Prueba física progresiva Windows + dos Android, inicialmente muestra sintética:
  importar, ver portada sin descargar libro, abrir/leer/anotar, sincronizar A/B,
  repetir, interrumpir, reanudar, verificar todos los hashes y datos de lectura.
- Solo después de gates pertinentes: integración main, EXE/APK si corresponde,
  versión creciente, release, checksum y enlace verificado. No publicar WIP.


## Orígenes en Drive para escritorio o copia local

Seleccionar la raíz de la colección conserva la exploración recursiva de
biblioteca/autor y biblioteca/_Otros. Nombres de directorios no son metadatos del
libro. HTML, índices CSV/JSON comprimidos y ZIP auxiliares no se importan como
EPUB. Los índices podrán aportar datos mediante coincidencia verificada; esa
integración todavía está pendiente. No se descomprime el ZIP web completo.

Leer una unidad montada puede descargar los originales para validarlos. Puede
usarse una copia local con idéntica estructura; cada diario mantiene sus orígenes
vinculados, de modo que cambiar de ruta requiere otro diario en este candidato.
Un error temporal de acceso se distingue de un EPUB corrupto. El análisis no
modifica el origen ni acredita la presencia de todos los archivos del índice.
