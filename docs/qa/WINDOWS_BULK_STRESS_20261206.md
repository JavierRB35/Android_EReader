# #193 — ensayo local de 200.000 EPUB (06/12/2026)

**Verificado localmente en Linux.** Sin Drive, Android ni biblioteca del propietario.
EPUB sintéticos pequeños, distintos de contenido, título y tamaño; EPUB 2/3,
carátulas PNG/JPEG, ausentes y dañadas. No representa la distribución de tamaños
de una biblioteca real ni certifica rendimiento de Windows o del proveedor.

| Nivel | Hashes distintos | Bytes originales | Análisis de archivos nuevos (s) | RSS máximo del analizador (KiB) |
| ---: | ---: | ---: | ---: | ---: |
| 100 | 100 | 160678 | 0,191 | 25664 |
| 1000 | 1000 | 1630331 | 1,531 | 28992 |
| 10000 | 10000 | 16558213 | 14,831 | 36588 |
| 50000 | 50000 | 83944073 | 67,086 | 39468 |
| 160000 | 160000 | 270807966 | 189,754 | 42876 |
| 200000 | 200000 | 339229814 | 67,380 | 42876 |

Los tiempos son incrementales: cada nivel analiza solo la diferencia respecto al
anterior. RSS mide el proceso analizador, no el árbol de procesos ni Android. La
medición del archivo SQLite de cada nivel excluye WAL aún abierto.

La copia local terminó en 1039,255 s, incluida reanudación y comparación SHA-256 de
**cada original y su destino**, sin muestreo. El trabajador salió realmente mediante
`os._exit(73)` tras verificar 100.000 originales y fue relanzado. Resultado final:
200.000 destinos distintos y 200.000 `remote_pending`, **cero confirmados remotos**.
No equivale a corte eléctrico, reinicio de Windows o sincronización de Drive.

Comprobación independiente adicional: 6.250 paquetes, SHA-256 de cada ZIP contra
su nombre, CRC de todas las entradas, correspondencia de hashes, tamaños y nombres
de los 200.000 registros; SHA-256 de las 158.416 miniaturas contra el diario. Todos
correctos. Otras 40.000 carátulas ausentes y 1.584 dañadas constan explícitamente.
Los paquetes omiten `pcCatalogOwner`, conforme al contrato existente sin IA automática.

## Reproducibilidad y procedencia

`python3 bulk_stress.py --work <carpeta-nueva> --transfer` desde tools/calibre-migrator.
Python 3.12, Pillow 13. Análisis iniciado con c66b538; trabajador de copia con reserva
atómica del lote incluida posteriormente en f87eddd; reanudación con f87eddd.
El validador EPUB y los bytes transferidos no cambiaron entre fases. No atribuir el
ensayo entero a un único HEAD posterior. Fixtures locales retenidos en el entorno;
solo se publican informes sintéticos, sin libros del propietario.

Resultados crudos: [niveles y copia](evidence/windows-bulk-193/results.json),
[paquetes y miniaturas](evidence/windows-bulk-193/handoff-verification.json),
[capacidad v2](evidence/windows-bulk-193/legacy-capacity.json).

`measure_legacy_catalogue.py` calcula bytes exactos del estado v2 mínimo sin
materializarlo completo. Contrastado con una serialización independiente de un
libro (599 bytes). 160k requieren al menos **78.210.409 bytes**, 200k **97.790.761**,
sin notas ni organización; el límite Android actual es 16.777.216 bytes y 10.000
recibos. Esta medición acredita la necesidad de cambiar el protocolo; no demuestra
que el nuevo protocolo exista ni que aumentar constantes sea seguro.

## Controles y alcance pendiente

f87eddd: Android quality 47636668846, startup 47636668937 y anotaciones
47636668902 correctos. General 47636668888: 193/194, fallo del modal de nota al
tocar texto desplazado; XML inspeccionado, causa pendiente. Windows 47636668867:
fixture SQLite dejó conexión abierta al limpiar en Windows; corregido mediante
`closing`, 16 pruebas focales correctas localmente, nueva ejecución Windows pendiente.

No fusionar WIP #195 ni presentar este candidato como importador final. Faltan
catálogo Android escalable, coordinación de escritores, confirmación remota,
recuperación integrada, gates finales, publicación y aceptación física.
