# PR 216 — medir en el teléfono la relectura del catálogo y la reconstrucción del índice

Objetivo: medir, con los 152.604 libros reales, cuánto tardan en el teléfono
(1) la actualización del índice de búsqueda v2 (conserva el texto ya indexado y
añade en su sitio las claves de año y serie; en el emulador, ~1 min con 160.000 libros) y (2) la relectura única del
catálogo de Windows (esquema 3: año, serie y géneros), y comprobar que la app
sigue usable durante y después.

## Por qué con la app QA

Lo que compila AndroidIDE va firmado con la clave de depuración del teléfono y
con `versionCode` 1, así que **no puede instalarse encima de la app oficial**
(v0.1.316, firma de publicación). Para medir sin tocar tu app ni tus datos se usa
la variante QA aislada (`com.javierrb35.bibliotecaia.qa`, «BibliotecaAI QA»),
que se instala al lado de la oficial y tiene su propia base de datos. Solo lee
la carpeta de Drive (ADR-010), así que no cambia nada de la biblioteca.

Para reproducir la actualización real (v10 → v11) hacen falta dos compilaciones
QA: primero `main` (estado actual) y después la rama de la PR encima.

## Dónde ver los tiempos

La PR 216 añade en Ajustes el botón **«Ver tiempos medidos»**, con
botón «Copiar». Se registran (solo recuentos y duraciones, nada del contenido):

- `Catálogo: relectura única programada (índice local 2 → 3)` — marca el inicio.
- `Índice de búsqueda v2 reconstruido (partes): N libros; reconstrucción X s, total Y s`,
  donde «partes» dice qué se rehízo (`claves de año y serie añadidas`, `series`, `orden`, `texto`).
  Si aparece `Índice de búsqueda v2: reconstrucción del texto iniciada`, el texto se
  rehízo entero (no debería ocurrir en la actualización).
- Una línea por paquete: `Paquete abcd1234: 4000 libros, 0 nuevos, 3120 completados en X s`.
- Al final: `Catálogo leído: P paquetes, L libros, A nuevos, C completados en X s (descarga de Drive D s)`.
- En cada arranque posterior: `Índice de búsqueda v2 comprobado sin reconstruir: N libros en X s`
  (coste fijo de comprobar el índice al abrir la app).

También salen en logcat con la etiqueta `BiaTiempos`, si tienes adb a mano.

## Pasos

Antes de empezar: teléfono cargando, Wi-Fi, y en Ajustes de Android desactiva
el ahorro de batería para «BibliotecaAI QA» si te lo permite. Deja la pantalla
encendida y la app en primer plano durante las mediciones.

### 1. Estado de partida: QA desde `main`

1. En la terminal de AndroidIDE, dentro del proyecto:
   ```sh
   git fetch origin
   git checkout main && git pull
   sh ./gradlew assembleDebug -PBIBLIOTECA_QA=true --no-daemon --max-workers=1 \
     -Pandroid.aapt2FromMavenOverride=$HOME/.androidide/aapt2
   cp app/build/outputs/apk/debug/app-debug.apk /storage/emulated/0/Download/BibliotecaIA-QA.apk
   ```
   (Si AndroidIDE se queda sin memoria, antes de `sh ./gradlew` ejecuta
   `export JAVA_OPTS="-Xmx768m -XX:MaxMetaspaceSize=256m -Dfile.encoding=UTF-8"`,
   como hace `build-on-phone.sh`. No añadir `-Xmx2048m`.)
2. Instala `Download/BibliotecaIA-QA.apk`. Aparece como «BibliotecaAI QA».
3. Ábrela y conecta la misma carpeta de Drive `BibliotecaAI` (Ajustes →
   configuración de la biblioteca).
4. Espera a que Ajustes muestre `Biblioteca: 152604 libros.` Anota a mano cuánto
   tarda (esta versión aún no registra tiempos): es la carga inicial completa.
5. Comprueba que la biblioteca se ve y que buscar funciona. Cierra la app.

### 2. Actualizar la QA a la versión de la PR

1. En AndroidIDE:
   ```sh
   git fetch origin feature/ano-generos-series
   git checkout -B feature/ano-generos-series FETCH_HEAD
   sh ./build-on-phone.sh qa
   ```
   Genera `Download/BibliotecaIA-QA.apk`.
2. Instálala **encima** de la QA anterior (misma firma de AndroidIDE: se
   conservan los 152.604 libros).

### 3. Medir

1. Abre «BibliotecaAI QA». Al mostrar la biblioteca se reconstruye el índice de
   búsqueda (152.604 libros). Mientras dura, la lista puede tardar en aparecer.
   Anota si la app se bloquea o aparece «La aplicación no responde».
2. Ve a Ajustes → **«Actualizar catálogo de la biblioteca»**. Esto lanza la relectura
   única (si han pasado más de 10 minutos desde la última lectura, puede haber
   empezado sola al abrir la app; no pasa nada por pulsar igualmente).
3. Mientras avanza, Ajustes muestra `Actualizando catálogo: i/N paquetes…`.
   Prueba a desplazarte por la biblioteca y buscar algo: anota si va fluido.
4. Cuando Ajustes vuelva a mostrar `Biblioteca: 152604 libros.`, pulsa
   **«Ver tiempos medidos» → «Copiar»** y pega el texto en el hilo.
5. Cierra la app del todo (Ajustes de Android → Forzar detención), ábrela de
   nuevo y vuelve a copiar los tiempos: la última línea dice cuánto cuesta
   comprobar el índice en cada arranque.

### 4. Comprobaciones funcionales

En «Filtros» de la biblioteca:
- Ordenar por año (más recientes y más antiguos primero): los libros sin año van al final.
- Ordenar por serie: cada saga en su orden.
- Filtro «Época»: solo aparecen décadas con libros.
- «Género o categoría»: aparecen los ~60 géneros (Novela, Policial, Ciencia ficción…).
- Buscar el nombre de una serie que conozcas (por ejemplo «Star Wars»).
- La tarjeta de un libro de serie muestra «Serie nº N».

### 5. Al terminar

Puedes desinstalar «BibliotecaAI QA»; la app oficial no se ha tocado.

## Qué devolver

El texto copiado de «Ver tiempos medidos» (los dos momentos), si hubo bloqueos
o «no responde», cómo fue el desplazamiento durante la relectura, y cualquier
fallo de las comprobaciones funcionales.
