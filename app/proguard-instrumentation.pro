# Solo para la variante de pruebas con R8 (-PBIBLIOTECA_R8=true); no se aplica
# a la APK publicada. Aquí van únicamente los miembros de bibliotecas que las
# pruebas instrumentadas usan y la app no.
-dontobfuscate
-dontwarn **

# El ejecutor de pruebas (androidx.test) y las propias pruebas comparten con la
# app estas bibliotecas; en la APK publicada R8 sí las reduce.
-keep class kotlin.** { *; }
-keep class kotlinx.coroutines.** { *; }
-keep class androidx.room.** { *; }
-keep class androidx.sqlite.** { *; }
-keep class androidx.core.** { *; }
-keep class androidx.recyclerview.widget.** { *; }
-keep class androidx.lifecycle.** { *; }
-keep class androidx.work.** { *; }
-keep class androidx.fragment.app.** { *; }
-keep class androidx.appcompat.app.** { *; }
-keep class androidx.tracing.** { *; }
-keep class androidx.concurrent.futures.** { *; }
-keep class androidx.annotation.** { *; }
-keep class com.google.common.util.concurrent.** { *; }
-keep class com.google.android.material.chip.** { *; }
-keep class com.google.android.material.progressindicator.** { *; }
-keep class org.readium.r2.navigator.** { *; }
-keep class org.readium.r2.shared.** { *; }
