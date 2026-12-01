# Importador Windows #182 — protocolo de incorporación

Estado: WIP; no distribuir hasta superar CI y verificar Drive real. No es el migrador Calibre manual.

## Flujo y garantías
- Windows selecciona uno o varios EPUB/MOBI o carpetas; usa el catálogo local de Google Drive para ordenadores ya sincronizado. Rechaza una carpeta sin estados BibliotecaAI v2 verificables. No configura cuentas ni servicios.
- Reutiliza extracción de metadatos/portadas, SHA-256, límites y serialización v2 de tools/calibre-migrator. Solo importa nuevos originales legibles a la raíz; identifica duplicados por contenido y conserva colisiones de nombre.
- Escribe un original parcial exclusivo, verifica bytes y renombra sin sobrescribir. Si se interrumpe antes del catálogo, el siguiente intento adopta el original existente. No borra originales ni modifica snapshots bia-state, notas, posiciones o bajas.
- En _Sincronizacion se deposita temporalmente bia-pc-import-v1-<sha256>.zip, máximo 32 MiB/32 libros (productor agrupa ocho). Contiene biblioteca.json del codec v2 con missingOriginals explícito y portadas; no contiene originales, notas, posiciones, clasificaciones ni datos de lectura.
- SharedPcImportWorker verifica SHA-256 del envío, valida el contrato, reconcilia estados y bajas, verifica cada original remoto y reutiliza migrateZipStore. No sube originales desde Android en esta ruta. Publica el catálogo existente, no genera un catálogo alternativo. Retira solamente el documento de envío exacto una vez aceptado. La catalogación automática llama a AutoCatalogQueue cuando la opción de nuevas altas está habilitada; el dispositivo que retira el envío intenta encolarla. No trasladar claves IA al PC.
- El PC acredita bytes locales, no la llegada al servidor ni la aceptación Android. Se requiere al menos un Android actualizado vinculado y conectado para terminar la publicación; no es necesario seleccionar manualmente un ZIP. Los demás dispositivos usan la sincronización normal.

## Riesgos y aceptación
Drive para ordenadores y SAF no constituyen una transacción distribuida. La visibilidad puede llegar en distinto orden y un envío puede quedar pendiente; verificar reintentos y concurrencia real antes de certificar. No hay reserva global entre dos escritores de originales PC/Android. Verificar que la catalogación no duplica llamadas y que no se pierde ante fallo justo al retirar el envío. El ejecutable no se firma con un certificado inexistente; SmartScreen puede advertir. Pruebas: test_pc_importer y SharedLibraryJourneyTest.windowsHandoffPublishesOnlyVerifiedNativeOriginalsAndConverges; falta evidencia cruzada exacta EXE/Drive/Android, aceptación física PC y dos Android. No publicar Windows como latest Android. 
