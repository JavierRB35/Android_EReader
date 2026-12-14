# Mejoras de usabilidad acordadas — 14/12/2026

**Estado:** lista acordada con el propietario el 14/12/2026. **Implementada el mismo día** (Implementado y verificado en emulador; prueba física pendiente):
- 1 y 9: PR #232. 1b: PR #233. 2–8, 10 y 11: rama `feature/mejoras-usabilidad`.
- Versión prudente de algunas: la 5 muestra los filtros activos con ✕ bajo el recuento (el diálogo «Filtros» se mantiene); la 7 junta «Leer» y «Descargar» al pie de la ficha sin reordenar el resto (la PR #231 edita esa pantalla); la 10 aclara el lector EPUB (rótulo fuera, «Texto adaptable / Diseño original») sin pantalla completa ni menú ⋮, que siguen pendientes.
**Base revisada:** `main` c20dcfa (versión publicada 0.1.353). Revisión hecha leyendo el código de las pantallas (biblioteca, búsqueda, ficha, primer arranque, Ajustes, lectores EPUB/MOBI), sin emulador ni teléfono.
**Punto de vista:** una persona que abre la app por primera vez (p. ej. Mar o Julián, con quienes se compartirá la biblioteca).
**Marco:** Kotlin + vistas XML, sin cuentas ni OAuth, cada dispositivo independiente (ADR-010). Cada mejora se desarrolla en su propia rama, con su prueba y su nota de versión.

Tamaños orientativos: **pequeño** (≈ una tarde), **mediano** (uno o dos días), **grande** (varios días).

| # | Mejora | Prioridad | Tamaño |
|---|---|---|---|
| 1 | «Continuar leyendo» incluye libros leídos sin descargar | 1 | Pequeño |
| 1b | Pantalla principal limpia: opciones de configuración a Ajustes | 1 | Pequeño-mediano |
| 2 | Botón «Descargar» visible | 1 | Pequeño-mediano |
| 3 | Buscador compacto al buscar | 1 | Pequeño-mediano |
| 4 | Textos que aún prometen sincronizar | 1 | Pequeño |
| 5 | Búsqueda y filtros en un solo sitio | 2 | Mediano |
| 6 | Pestañas «En mi móvil» / «Toda la biblioteca» | 2 | Pequeño-mediano |
| 7 | Ficha del libro reordenada | 2 | Mediano |
| 8 | Primer arranque en lenguaje llano | 3 | Mediano |
| 9 | Letra mínima en «Continuar leyendo» | 3 | Pequeño |
| 10 | Lector a pantalla completa | 2 | Mediano |
| 11 | Ajustes reorganizados con «Avanzado» plegado | 3 | Pequeño |

---

## 1. «Continuar leyendo» incluye libros leídos sin descargar

**Qué ve el usuario:** abre un libro desde «Biblioteca completa» sin descargarlo, vuelve a la biblioteca y no aparece en «Continuar leyendo». El botón «Leer» de la barra inferior dice que no hay lectura reciente.

**Causa (código):** `MainActivity.recentLocalBook()` exige que exista el archivo local (`File(localPath).isFile`), y `PremiumBottomBar` (botón Leer) filtra por `CentralCatalogue.local(...)`. Además, el botón Leer carga `booksAll()` (todo el catálogo) para elegir un libro.

**Propuesta:** ambos muestran el último libro abierto, esté descargado o no. Si no lo está, debajo del título: «Se abrirá desde Drive». Abrir usa la lectura bajo demanda que ya existe (`ReaderRouter`). El botón Leer debe usar una consulta limitada, como la tarjeta (sin leer todo el catálogo).

```
┌──────────────────────────────────────┐
│ ▣  CONTINUAR LEYENDO                 │
│    El nombre del viento          ›   │
│    42 % · Se abrirá desde Drive      │
└──────────────────────────────────────┘
```

**Cuidado:** no romper la regla actual de ocultar el libro si se está quitando del dispositivo; no volver a cargar el catálogo completo al arrancar (ver #228).

## 1b. Pantalla principal limpia (añadida el 14/12/2026)

**Qué ve el usuario:** encima de los libros aparecen opciones de configuración: «Configurar copia y sincronización», «Catalogación automática», «Recuperar archivos ausentes» y los iconos de «Análisis de lectura» y «Organizar» (que el propietario apenas usa).

**Propuesta acordada:** la cabecera queda con el título y ⚙. Análisis de lectura y Organizar pasan a Ajustes («Lectura y organización»); «Catalogar toda la biblioteca» a Ajustes › Inteligencia artificial; «Recuperar archivos ausentes» a Ajustes › Biblioteca (ambas siguen mostrando su progreso en la biblioteca). Mientras falte conectar la carpeta, un único aviso «Conecta tu biblioteca de Drive».

## 2. Botón «Descargar» visible

**Qué ve el usuario:** en la lista solo hay un texto pequeño «No descargado». Para descargar hay que entrar en la ficha, donde el botón tiene el mismo aspecto que «Vincular archivo original…» o «Eliminar del dispositivo», o seleccionar con pulsación larga (poco descubrible).

**Propuesta:**
- En la lista y la cuadrícula, icono de nube con flecha (48 dp táctil, nombre accesible «Descargar ‹título›») en cada libro no descargado; al tocarlo descarga ese libro y muestra el progreso en la propia ficha. Descargado: el icono desaparece (o un ✓ discreto).
- En la ficha, «Descargar» junto a «Leer», arriba (ver mejora 7).

```
[portada] El nombre del viento            ⬇
          Patrick Rothfuss
          2007 · ★★★★ · No descargado
```

## 3. Buscador compacto al buscar

**Qué ve el usuario:** al escribir en «Buscar libros» siguen visibles «Continuar leyendo», los botones «Biblioteca completa» / «Catalogación automática», la fila de 7 estados y el contador. Con el teclado abierto casi no se ven resultados. Hoy los controles solo se recogen al deslizar la lista o con la flecha.

**Propuesta:** al entrar en el buscador se recoge todo lo de arriba y queda una sola línea; al vaciar la búsqueda (✕) vuelve el estado normal.

```
[🔍 tolkien                 ✕]
23 libros · Filtros (1)        ☰/▦
──────────────────────────────────
(resultados)
```

**Interpretación acordada:** «minimizarse al buscar» = recogerse mientras se escribe y se consultan resultados.

## 4. Textos que aún prometen sincronizar

**Qué ve el usuario:** mensajes que contradicen ADR-010 (cada dispositivo es independiente):
- Botón de la biblioteca «Configurar copia y sincronización».
- Aviso de «Biblioteca compartida» (`MainActivity.openCentral`): «Configura Drive para compartir libros y posiciones entre dispositivos…».

**Propuesta:** revisar todos los textos visibles que digan «sincronizar», «posiciones entre dispositivos» o «dispositivos vinculados». Ejemplos: «Configurar biblioteca», «Conecta la carpeta de Drive para ver todos los libros. Tus notas y posiciones se quedan en este móvil.»

**Coordinación:** el aviso «Eliminar de la biblioteca» → «Quitar de mi biblioteca» ya se corrige en la rama `fix/avisos-eliminar-libro`; no duplicarlo.

## 5. Búsqueda y filtros en un solo sitio

**Qué ve el usuario:** dos sistemas que no se relacionan: una fila de 7 botones de estado (Todos, Favoritos, «En Biblioteca» —nombre que no se entiende—, Quiero leer, En lectura, Leído, Abandonados) y un botón «Filtros» que abre una ventana con 8 desplegables (género, etiqueta, colección, formato, época, disponibilidad, orden, solo favoritos). «Favoritos» aparece en los dos. Un filtro aplicado no se ve en la pantalla.

**Propuesta:**
- Un selector de estado y un botón de filtros con el número de filtros activos.
- Debajo, solo si hay filtros, una fila con cada filtro activo y su ✕, más «Quitar todo».
- El panel de filtros sube desde abajo (hoja inferior) con opciones tocables en lugar de desplegables; el orden («Ordenar por») queda separado del filtrado.
- Renombrar o eliminar «En Biblioteca» según lo que signifique hoy.

```
[Estado: Todos ▾]  [Filtros · 2]  [Orden: Título ▾]
(EPUB ✕) (Años 90 ✕)                  Quitar todo
```

## 6. Pestañas «En mi móvil» / «Toda la biblioteca»

**Qué ve el usuario:** el botón dice dónde *no* estás: en la vista del móvil pone «Biblioteca completa» y en la completa «Volver a los libros del dispositivo»; el título de arriba cambia a la vez. A su lado, «Catalogación automática» (uso muy ocasional) ocupa medio ancho.

**Propuesta:** dos pestañas fijas, la activa resaltada; «Catalogación automática» pasa al menú ⋮ de la cabecera o a Ajustes.

```
Biblioteca                       📊  ⚙
( En mi móvil  |  Toda la biblioteca )
```

Si la carpeta de Drive no está configurada, «Toda la biblioteca» lleva a configurarla (mejora 8).

## 7. Ficha del libro reordenada

**Qué ve el usuario:** orden actual: título y datos → Estado / Mi lectura → favorito → nombre de archivo → Descargar / Vincular / Eliminar del dispositivo → Organización (con «Clasificar con IA») → Argumento (4 botones) → al final «Abrir lector», «Consultar IA», «Editar datos» y ⋮ (Enviar a Kindle, Eliminar). Lo principal (leer) queda abajo y lo técnico en medio.

**Propuesta:** agrupar por intención, lo principal arriba:

```
[portada]  El nombre del viento
           Patrick Rothfuss · 2007 · EPUB      ☆
[ ▶ Leer ]            [ ⬇ Descargar ]
── Mi lectura ─────────────────────────────
Estado: En lectura · 42 %  ·  ★★★★        ›
── De qué va ──────────────────────────────
Kvothe cuenta su historia… (2 líneas)  Ver más
── Organizar ──────────────────────────────
Géneros · Etiquetas · Colecciones          ›
                                     ⋮ Más
  Consultar IA · Editar datos · Clasificar con IA
  Enviar a Kindle · Vincular archivo original
  Quitar de mi biblioteca
```

**Cuidado:** hoy existe una prueba que exige que la ficha quepa sin desplazamiento (`BookDetailOrganizationDeviceTest`); con este orden puede requerir desplazamiento en móviles pequeños. Hay que decidir si se mantiene esa regla (lo importante arriba sí cabría siempre) y adaptar la prueba en consecuencia. Mantener todas las acciones existentes y sus confirmaciones.

## 8. Primer arranque en lenguaje llano

**Qué ve el usuario:** el asistente habla de «la carpeta BibliotecaAI donde publica el importador de Windows», «lectura y escritura» y un truco «Buscar Drive» si Drive no aparece. Para alguien nuevo es técnico y no sabe qué carpeta elegir.

**Propuesta:** tres pasos:
1. «Javi te ha compartido una carpeta de Google Drive llamada BibliotecaAI. Ábrela una vez en la app de Drive para que aparezca.»
2. «Elige esa carpeta» (selector del sistema, como hoy). Si Drive no aparece, el truco «Buscar Drive» con una frase de ayuda clara.
3. «Listo: ya ves todos los libros. Descarga los que quieras leer sin conexión.»

**Tema aparte (fuera de la app):** para que Mar y Julián puedan *añadir* libros desde su móvil necesitan permiso de edición en la carpeta de Drive; en una carpeta normal de Drive ese permiso también les permite borrar o mover archivos. Se revisará con el propietario cómo configurarlo en Drive. La app no borra originales en Drive.

## 9. Letra mínima en «Continuar leyendo»

**Qué ve el usuario:** la tarjeta usa 8 sp (portada sin imagen), 9 sp («CONTINUAR LEYENDO») y 10 sp (porcentaje), por debajo del mínimo de 11 sp acordado el 28/11 (`refinamiento-aprobado-20261128.md`). Revisar también el resto de textos por debajo de 11 sp.

## 10. Lector a pantalla completa

**Qué ve el usuario (EPUB):** tres franjas fijas: cabecera de dos líneas («BIBLIOTECAAI / LECTURA» + título), una fila de 7 botones de texto que no cabe (Índice, Buscar, Ajustes, Concentración, Notas, Escuchar, Selección precisa/Maquetación; los últimos quedan ocultos y hay que deslizar de lado) y un pie con porcentaje y «Marcador». Nombres poco claros: «Concentración», «Selección precisa / Maquetación». El lector MOBI tiene otro aspecto (botón «Volver» en texto).

**Propuesta:** el libro ocupa la pantalla; un toque en el centro muestra u oculta los controles (sin cambiar los gestos laterales de pasar página).

```
← El nombre del viento                    ⋮
                (texto)
━━━━━━━━●━━━━━━━━━━  42 % · Capítulo 7
[ Índice ]  [ Aa Letra ]  [ Notas ]  [ 🔖 ]
⋮ Más: Buscar · Escuchar · Modo de texto
```

Renombrar «Selección precisa / Maquetación» → «Texto adaptable / Diseño original». Mismo aspecto en MOBI.

**Aviso de decisión:** el refinamiento aprobado el 28/11 excluía cambiar el orden de controles y el modo inmersivo del lector. Esta mejora sustituye esa exclusión solo si el propietario lo confirma al empezarla. Preservar posición, marcas, notas, selección y temas.

## 11. Ajustes reorganizados con «Avanzado» plegado

**Qué ve el usuario:** en «Biblioteca» aparecen juntos «Configurar biblioteca», «Comprobar acceso a carpeta compartida», «Actualizar catálogo de la biblioteca», «Ver tiempos medidos» y «Recuperar una copia»; en «Inteligencia artificial», «Importar catalogación excepcional (JSON)». La mitad no le sirve a quien no administra la biblioteca.

**Propuesta:**

```
Mi biblioteca      Carpeta de Drive · Actualizar catálogo
Copia de seguridad Crear copia · Recuperar una copia
Inteligencia artificial
Kindle
Actualizaciones
▸ Avanzado         Comprobar acceso · Tiempos medidos ·
                   Catalogación JSON
```

Sin quitar ninguna función ni cambiar rutas de almacenamiento.

---

## Cómo desarrollar

- Una rama por mejora (o por grupo pequeño: 1+9, 3+5+6), en el orden de la tabla.
- Antes de tocar cada pantalla, consultar `docs/qa/REGRESSION_REGISTER.md` y las pruebas de interfaz existentes (`CompactLibraryHomeDeviceTest`, `LibraryHomeUxDeviceTest`, `BookDetailOrganizationDeviceTest`, etc.).
- Comprobar en emulador con letra normal y grande, TalkBack y pantalla estrecha; prueba física en el teléfono del propietario después.
- Cada PR con su nota de versión en `docs/release-notes/`.
