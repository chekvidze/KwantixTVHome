# R8 / resource shrinking для release.
# Цель: меньше APK и меньше распакованный dex, без потери функций.

# Читаемые имена файлов и строки в стектрейсах (mapping.txt всё равно создаётся).
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Метаданные Kotlin нужны tooling'у и некоторым библиотекам.
-keep class kotlin.Metadata { *; }

# Media3 использует рефлексию только для опциональных декодеров;
# их потребительские правила уже приходят из AAR.
-dontwarn androidx.media3.decoder.**

# ZXing QR-энкодер вызывается напрямую, рефлексии нет — можно свободно
# обфусцировать и вырезать неиспользуемые классы.
