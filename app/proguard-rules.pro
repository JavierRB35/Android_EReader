# Reglas R8 de la APK publicada.
#
# Objetivo: reducir y optimizar las bibliotecas (Readium, Material, Kotlin,
# jsoup...) sin tocar el código propio. Las clases de la app se conservan
# enteras y sin renombrar: WorkManager, Room y los manifiestos las cargan por
# nombre, y las trazas de error siguen siendo legibles sin fichero de mapeo.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod
-keep class com.javierrb35.bibliotecaia.** { *; }
