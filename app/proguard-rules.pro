# R8 rules for the release and fixture builds.
# OkHttp, Coil, kotlinx.serialization, Compose and the Markdown renderer ship their own
# consumer rules; add a rule here only for a failure seen in a fixture run.

# Readable stack traces from a shrunk build without exposing source file names.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# ML Kit finds its Firebase component registrars by the class names its merged manifest declares
# and instantiates them through no-argument constructors, by reflection. The AARs ship no rules
# for that (language-id keeps only native method names), so without these R8 strips the
# constructors and every detection reads as "cannot tell". The names are ML Kit's own.
-keep class com.google.mlkit.nl.languageid.bundled.internal.ThickLanguageIdRegistrar { *; }
-keep class com.google.mlkit.nl.languageid.internal.LanguageIdRegistrar { *; }
-keep class com.google.mlkit.common.internal.CommonComponentRegistrar { *; }
