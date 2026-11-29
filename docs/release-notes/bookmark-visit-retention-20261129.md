# Marcadores: visitas sin perder la posición y retención de estados técnicos

- **Ir al texto** de un marcador o anotación ya no sobrescribe tu posición de lectura: consultar una marca es una visita, y el libro vuelve a abrirse exactamente donde lo dejaste, aunque cierres la app justo después.
- La visita lleva directamente a la línea exacta del marcador (ancla nativa verificada), sin recorrer marcaciones anteriores.
- **Corregida la acumulación de archivos técnicos `bia-state`** en la carpeta compartida: ahora la biblioteca compacta sus estados antiguos en cada publicación (antes solo lo hacía cuando el resto de la sincronización estaba impecable, y cualquier error transitorio dejaba archivos sin limpiar). Se conservan las mismas 3 generaciones de seguridad por dispositivo y nunca se tocan los archivos de otros dispositivos ni los históricos.
