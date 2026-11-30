# Idioma y época en análisis de lectura

Son datos opcionales declarados por el propietario. No se infieren del autor, título, ruta ni formato. La época es una clasificación libre de la obra; no equivale a una fecha histórica verificada.

`ReadingBibliographicProfile` usa `book-profile:<SHA-256>` y `ReadingAnalyticsEdit.kind=BOOK_PROFILE`; payload JSON contiene `bookHash`, `language` (hasta 80 caracteres), `era` (hasta 120) y `deleted`. Se rechazan controles y espacios de borde. Los campos vacíos son desconocidos. Vaciar ambos produce tombstone; una edición posterior válida puede restaurarlos.

Reutiliza orden total de revisión/escritor, rechazo de edición obsoleta, transacción Room y reconciliación/copia existentes. No añade columnas ni cambia versión de Room. La proyección `CatalogSearchDocument.readingProfile` consulta la misma tabla por identidad, sin guardar una segunda copia ni modificar BookEntity.

Filtros exactos y combinables, vistas guardadas compatibles con documentos anteriores sin estos campos, cartografía e informes usan el mismo perfil. Los datos ausentes se presentan sin clasificar; no se fabrican tiempos ni relaciones intelectuales.

Los clientes anteriores sin soporte de BOOK_PROFILE no son compatibles con la nueva edición; actualizar todos a la entrega integral antes de aceptar sincronización física A/B. Las pruebas con proveedor simulado verifican transporte/reconciliación del registro y del tombstone, no acceso físico a Drive.
